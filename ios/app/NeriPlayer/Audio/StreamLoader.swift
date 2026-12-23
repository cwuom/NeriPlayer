import AVFoundation
import NeriCore
import os
import UniformTypeIdentifiers

/// 给 AVPlayer 供数据：先读本机缓存，缺的部分按区间向平台要，边下边放边存。
///
/// 一个实例对应一首歌，状态都在 `cache.queue` 上
nonisolated final class StreamLoader: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    private static let scheme = "neri-stream"

    private let source: StreamSource
    private let cache: StreamCache
    private let network: StreamNetwork
    private var entry: CacheEntry?
    private var jobs: [ObjectIdentifier: Job] = [:]

    /// 文件头统一先取一次：长度、类型和开头的数据一趟拿齐，也好在播放器看到之前修正
    private var head = Head()
    private var hasMadeRoom = false
    private let networkFailure = OSAllocatedUnfairLock(initialState: false)
    /// 播放器没要、人声分离要用的那一段
    private var filler: URLSessionDataTask?
    private var fillFailures = 0

    /// 从网上收的和从缓存里给播放器的字节数，两者之差就是省下来的流量
    private var servedFromDisk: Int64 = 0
    private var headBytes: Int64 = 0

    /// 最后是因为网络才放不下去的。播放器报出来的错误里不一定带着原因
    var failedOnNetwork: Bool { networkFailure.withLock { $0 } }

    private struct Head {
        static let bytes: Int64 = 64 << 10
        var task: URLSessionDataTask?
        var offset: Int64 = 0
        var attempts = 0
        /// 服务器不支持区间，这次传输会把整个文件从头发完
        var isWholeFile = false
        /// 服务器一边转码一边发，多长要等收完才知道
        var isLengthUnknown = false
        var waiting: [Job] = []
        /// 分享给房间的，只等文件头
        var openings: [CheckedContinuation<Void, any Error>] = []
    }

    init(source: StreamSource, cache: StreamCache, network: StreamNetwork) {
        self.source = source
        self.cache = cache
        self.network = network
    }

    deinit {
        // 播放条目释放时一起收尾，此时已经没有别的引用，可以把剩余状态交给队列
        let cache = cache
        let tasks = jobs.values.compactMap(\.task) + [head.task, filler].compactMap(\.self)
        nonisolated(unsafe) let entry = entry
        let saved = source.isFromRoom ? 0 : servedFromDisk - headBytes
        cache.queue.async {
            tasks.forEach { $0.cancel() }
            if let entry { cache.release(entry) }
            TrafficMeter.shared.addSaved(saved)
        }
    }

    func makeAsset() -> AVURLAsset {
        var components = URLComponents()
        components.scheme = Self.scheme
        components.host = "track"
        components.path = "/\(UUID().uuidString).\(source.fileExtension)"
        let asset = AVURLAsset(url: components.url!)
        asset.resourceLoader.setDelegate(self, queue: cache.queue)
        return asset
    }

    // MARK: 人声分离

    var key: String { source.key }
    var fileExtension: String { source.fileExtension }

    /// 文件有多长。还没开始下载时不知道
    var availableLength: Int64? { cache.queue.sync { entry?.info.isHeadReady == true ? entry?.info.contentLength : nil } }

    /// 读已经下载的部分，不齐就返回空。`asks` 为真时顺手把缺的那段要过来
    func read(at offset: Int64, count: Int, asks: Bool) -> Data? {
        cache.queue.sync {
            guard let entry, entry.info.isHeadReady, let length = entry.info.contentLength else { return nil }
            let end = min(length, offset + Int64(count))
            if entry.info.ranges.covers(offset..<end) { return try? entry.read(at: offset, count: Int(end - offset)) }
            guard asks, filler == nil, !head.isWholeFile else { return nil }
            let from = entry.info.ranges.contiguousEnd(from: offset)
            fill(entry, from: from, to: min(length, max(end, from + 256 << 10)))
            return nil
        }
    }

    private func fill(_ entry: CacheEntry, from: Int64, to: Int64) {
        filler = network.start(request(from: from, to: min(to, entry.info.ranges.nextStart(after: from) ?? to)), handler: Filler(loader: self, offset: from))
    }

    private final class Filler: StreamTransferHandler {
        private weak var loader: StreamLoader?
        private var offset: Int64
        init(loader: StreamLoader, offset: Int64) { (self.loader, self.offset) = (loader, offset) }

        func received(_ response: HTTPURLResponse) -> Bool {
            response.statusCode == 206 && StreamLoader.problem(with: response) == nil
                && StreamLoader.totalLength(response) == loader?.entry?.info.contentLength
        }

        func received(_ data: Data) {
            guard let loader, let entry = loader.entry else { return }
            loader.fillFailures = 0
            try? loader.write(data, to: entry, at: offset)
            offset += Int64(data.count)
        }

        func finished(_ error: (any Error)?) {
            guard let loader else { return }
            loader.fillFailures += error == nil ? 0 : 1
            // 失败了歇一会儿再让人来要，不连着敲服务器
            loader.cache.queue.asyncAfter(deadline: .now() + (error == nil ? 0 : 2)) { [weak loader] in loader?.filler = nil }
        }
    }

    // MARK: 分享给房间

    /// 等文件头到齐，返回缓存文件在哪、总长和开头的一小段
    func open() async throws -> (file: URL, start: Data, length: Int64) {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            cache.queue.async { [self] in
                guard !openEntry().info.isHeadReady else { return continuation.resume() }
                head.openings.append(continuation)
                if head.task == nil { startHead() }
            }
        }
        return try cache.queue.sync {
            guard let entry, let length = entry.info.contentLength, let start = try entry.read(at: 0, count: 64) else { throw StreamError.replaced }
            return (entry.fileURL, start, length)
        }
    }

    /// 从 `offset` 起连着有多少字节，缺的顺手去要；内容换过或者要不到时为 -1。会从别的线程来问
    func available(from offset: Int64, of length: Int64) -> Int64 {
        cache.queue.sync {
            guard let entry, entry.info.contentLength == length else { return -1 }
            let ready = entry.info.ranges.contiguousEnd(from: offset) - offset
            guard ready <= 0 else { return ready }
            if fillFailures >= 5 { return -1 }
            // 自己的播放器正在往这里下，等它就好
            guard filler == nil, !head.isWholeFile, !jobs.values.contains(where: { $0.task != nil && ($0.writeOffset == offset || $0.position == offset) }) else { return 0 }
            fill(entry, from: offset, to: min(length, offset + 512 << 10))
            return 0
        }
    }

    // MARK: AVAssetResourceLoaderDelegate

    func resourceLoader(
        _ resourceLoader: AVAssetResourceLoader,
        shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest
    ) -> Bool {
        let job = Job(request)
        jobs[ObjectIdentifier(request)] = job
        advance(job)
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest) {
        guard let job = jobs.removeValue(forKey: ObjectIdentifier(request)) else { return }
        job.task?.cancel()
        head.waiting.removeAll { $0 === job }
        entry?.save()
    }

    // MARK: -

    /// 只在 `cache.queue` 上读写
    fileprivate final class Job: @unchecked Sendable {
        let request: AVAssetResourceLoadingRequest
        var position: Int64
        var task: URLSessionDataTask?
        var writeOffset: Int64 = 0
        var attempts = 0

        init(_ request: AVAssetResourceLoadingRequest) {
            self.request = request
            position = request.dataRequest?.requestedOffset ?? 0
        }

        func end(length: Int64) -> Int64 {
            guard let data = request.dataRequest else { return position }
            if data.requestsAllDataToEndOfResource { return length }
            return min(length, data.requestedOffset + Int64(data.requestedLength))
        }
    }

    private func openEntry() -> CacheEntry {
        if let entry { return entry }
        let opened = cache.acquire(source)
        entry = opened
        return opened
    }

    private func advance(_ job: Job) {
        guard jobs[ObjectIdentifier(job.request)] === job, !job.request.isCancelled else { return }
        let entry = openEntry()
        guard entry.info.isHeadReady, let length = entry.info.contentLength else { return waitForHead(job) }
        describe(job, length: length)
        let jobEnd = job.end(length: length)
        if job.position >= jobEnd { return finish(job, error: nil) }
        let cachedEnd = entry.info.ranges.contiguousEnd(from: job.position)
        guard cachedEnd > job.position else {
            // 整个文件正在从头发过来，再开一个请求也只会重头来
            if head.isWholeFile { head.waiting.append(job) } else { fetch(job, entry, end: jobEnd) }
            return
        }
        let end = min(cachedEnd, jobEnd)
        let count = Int(min(end - job.position, 256 << 10))
        guard let data = try? entry.read(at: job.position, count: count), !data.isEmpty else {
            return finish(job, error: URLError(.cannotOpenFile))
        }
        job.request.dataRequest?.respond(with: data)
        job.position += Int64(data.count)
        servedFromDisk += Int64(data.count)
        // 每次只喂一小块再排队，播放器随时能取消，内存里也不会堆整首歌
        cache.queue.async { [weak self] in self?.advance(job) }
    }

    private func describe(_ job: Job, length: Int64) {
        guard let information = job.request.contentInformationRequest, information.contentLength != length else { return }
        information.contentType = Self.contentType(
            mimeType: source.mimeType ?? entry?.info.mimeType, fileExtension: seenExtension ?? source.fileExtension
        )
        information.contentLength = length
        information.isByteRangeAccessSupported = true
    }

    /// 模组给的地址常常没有后缀，类型也不一定对，以文件开头写的为准
    private var seenExtension: String? {
        guard ModMediaProtocol.handles(source.url), let entry, let length = entry.info.contentLength else { return nil }
        return (try? entry.read(at: 0, count: Int(min(length, 16)))).flatMap(audioExtension(startingWith:))
    }

    private func request(from start: Int64, to end: Int64) -> URLRequest {
        var request = URLRequest(url: source.url)
        for (name, value) in source.headers { request.setValue(value, forHTTPHeaderField: name) }
        request.setValue("bytes=\(start)-\(end - 1)", forHTTPHeaderField: "Range")
        // 压缩过的响应长度对不上原始字节，音频本来也压不动
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        return request
    }

    private func fetch(_ job: Job, _ entry: CacheEntry, end: Int64) {
        let stop = min(end, entry.info.ranges.nextStart(after: job.position) ?? end)
        job.task = network.start(request(from: job.position, to: stop), handler: Transfer(loader: self, job: job))
    }

    // MARK: 文件头

    private func waitForHead(_ job: Job) {
        head.waiting.append(job)
        if head.task == nil { startHead() }
    }

    private func startHead() {
        head.offset = 0
        head.isWholeFile = false
        head.isLengthUnknown = false
        head.task = network.start(request(from: 0, to: Head.bytes), handler: HeadTransfer(loader: self))
    }

    private func releaseWaiting() {
        let waiting = head.waiting
        head.waiting = []
        waiting.forEach(advance)
        guard !head.openings.isEmpty else { return }
        guard openEntry().info.isHeadReady else { return head.task == nil ? startHead() : () }
        head.openings.forEach { $0.resume() }
        head.openings = []
    }

    private func failWaiting(_ error: any Error) {
        head.task?.cancel()
        head.task = nil
        head.isWholeFile = false
        let waiting = head.waiting
        head.waiting = []
        waiting.forEach { finish($0, error: error) }
        head.openings.forEach { $0.resume(throwing: error) }
        head.openings = []
    }

    private final class HeadTransfer: StreamTransferHandler {
        private weak var loader: StreamLoader?
        init(loader: StreamLoader) { self.loader = loader }
        func received(_ response: HTTPURLResponse) -> Bool { loader?.acceptHead(response) ?? false }
        func received(_ data: Data) { loader?.storeHead(data) }
        func finished(_ error: (any Error)?) { loader?.headEnded(error) }
    }

    private func acceptHead(_ response: HTTPURLResponse) -> Bool {
        if isBusy(response), head.attempts < 8 {
            head.attempts += 1
            cache.queue.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                guard let self, self.head.task == nil else { return }
                self.releaseWaiting()
            }
            return false
        }
        if let problem = Self.problem(with: response) {
            failWaiting(problem)
            return false
        }
        let entry = openEntry()
        if response.statusCode == 206 {
            entry.describe(length: Self.totalLength(response), mimeType: response.mimeType)
        } else {
            head.isWholeFile = true
            if response.expectedContentLength <= 0 {
                head.isLengthUnknown = true
                entry.reset()
                entry.describe(length: nil, mimeType: response.mimeType)
                return true
            }
            entry.describe(length: response.expectedContentLength, mimeType: response.mimeType)
        }
        guard entry.info.contentLength != nil else {
            failWaiting(URLError(.badServerResponse))
            return false
        }
        return true
    }

    private func storeHead(_ data: Data) {
        let entry = openEntry()
        do {
            try write(data, to: entry, at: head.offset)
            head.offset += Int64(data.count)
            headBytes += Int64(data.count)
            guard !head.isLengthUnknown else { return }
            let needed = min(Head.bytes, entry.info.contentLength ?? 0)
            guard entry.info.ranges.covers(0..<needed) else { return }
            try entry.prepareHead(length: Int(needed))
        } catch {
            return failWaiting(error)
        }
        head.attempts = 0
        releaseWaiting()
    }

    private func headEnded(_ error: (any Error)?) {
        head.task = nil
        head.isWholeFile = false
        if (error as? URLError)?.code == .cancelled { return }
        if head.isLengthUnknown, head.offset > 0, error == nil {
            let entry = openEntry()
            entry.describe(length: head.offset, mimeType: nil)
            do { try entry.prepareHead(length: Int(min(Head.bytes, head.offset))) } catch { return failWaiting(error) }
            entry.save()
            return releaseWaiting()
        }
        if openEntry().info.isHeadReady, error == nil { return releaseWaiting() }
        head.attempts += 1
        guard head.attempts <= 5 else { return failWaiting(error ?? URLError(.zeroByteResource)) }
        cache.queue.asyncAfter(deadline: .now() + Self.retryDelay(head.attempts)) { [weak self] in
            guard let self, self.head.task == nil else { return }
            self.releaseWaiting()
        }
    }

    private static func retryDelay(_ attempt: Int) -> Double { 0.4 * pow(2, Double(attempt - 1)) }

    private static func totalLength(_ response: HTTPURLResponse) -> Int64? {
        response.value(forHTTPHeaderField: "Content-Range")?.split(separator: "/").last.flatMap { Int64($0) }
    }

    // MARK: 数据请求

    /// 磁盘满时先把别的歌的缓存让出来，再写一次
    private func write(_ data: Data, to entry: CacheEntry, at offset: Int64) throws {
        do { try entry.write(data, at: offset) } catch {
            guard !hasMadeRoom else { throw error }
            hasMadeRoom = true
            cache.makeRoom()
            try entry.write(data, at: offset)
        }
    }

    private func finish(_ job: Job, error: Error?) {
        if let error { networkFailure.withLock { $0 = isNetworkTrouble(error) } }
        jobs[ObjectIdentifier(job.request)] = nil
        job.task?.cancel()
        entry?.save()
        guard !job.request.isCancelled, !job.request.isFinished else { return }
        if let error { job.request.finishLoading(with: error) } else { job.request.finishLoading() }
    }

    private final class Transfer: StreamTransferHandler {
        private weak var loader: StreamLoader?
        private let job: Job

        init(loader: StreamLoader, job: Job) {
            self.loader = loader
            self.job = job
        }

        func received(_ response: HTTPURLResponse) -> Bool { loader?.accept(response, job) ?? false }
        func received(_ data: Data) { loader?.store(data, job) }
        func finished(_ error: Error?) { loader?.transferEnded(error, job) }
    }

    private func isBusy(_ response: HTTPURLResponse) -> Bool { source.isFromRoom && response.statusCode == 503 }

    private func accept(_ response: HTTPURLResponse, _ job: Job) -> Bool {
        if isBusy(response) {
            job.task = nil
            job.attempts += 1
            guard job.attempts <= 8 else { return refuseBusy(job) }
            cache.queue.asyncAfter(deadline: .now() + 0.5) { [weak self] in self?.advance(job) }
            return false
        }
        if let problem = Self.problem(with: response) {
            finish(job, error: problem)
            return false
        }
        let entry = openEntry()
        let isPart = response.statusCode == 206
        let length = isPart ? Self.totalLength(response) : response.expectedContentLength > 0 ? response.expectedContentLength : entry.info.contentLength
        guard length == entry.info.contentLength else { return refuse(job, entry) }
        job.writeOffset = isPart ? job.position : 0
        return true
    }

    private func refuseBusy(_ job: Job) -> Bool {
        finish(job, error: URLError(.networkConnectionLost))
        return false
    }

    private static func problem(with response: HTTPURLResponse) -> StreamError? {
        guard response.statusCode == 200 || response.statusCode == 206 else { return .status(response.statusCode) }
        return isMedia(mimeType: response.mimeType) ? nil : .notMedia
    }

    /// 总长度和之前的对不上，说明地址背后换了文件，接着拼会放出杂音。
    /// 旧内容整个作废，播放器重新加载时从头下载新的
    private func refuse(_ job: Job, _ entry: CacheEntry) -> Bool {
        entry.reset()
        finish(job, error: StreamError.replaced)
        return false
    }

    private func store(_ data: Data, _ job: Job) {
        guard jobs[ObjectIdentifier(job.request)] === job, !data.isEmpty else { return }
        job.attempts = 0
        let entry = openEntry()
        let offset = job.writeOffset
        // 实在写不下时不缓存，也要能接着听
        try? write(data, to: entry, at: offset)
        job.writeOffset += Int64(data.count)
        guard job.position >= offset, job.position < job.writeOffset else { return }
        let end = job.end(length: entry.info.contentLength ?? .max)
        let from = data.startIndex + Int(job.position - offset)
        let count = Int(min(job.writeOffset, end) - job.position)
        if count > 0 {
            job.request.dataRequest?.respond(with: data[from..<(from + count)])
            job.position += Int64(count)
        }
        if job.position >= end { finish(job, error: nil) }
    }

    private func transferEnded(_ error: Error?, _ job: Job) {
        guard jobs[ObjectIdentifier(job.request)] === job else { return }
        job.task = nil
        if (error as? URLError)?.code == .cancelled { return }
        // 收到过数据时 attempts 是 0；一个字节都没来的“成功”也算失败，否则会原地打转
        job.attempts += 1
        guard job.attempts <= 5 else { return finish(job, error: error ?? URLError(.zeroByteResource)) }
        guard error != nil || job.attempts > 1 else { return advance(job) }
        cache.queue.asyncAfter(deadline: .now() + Self.retryDelay(job.attempts)) { [weak self] in self?.advance(job) }
    }

    private static func contentType(mimeType: String?, fileExtension: String) -> String {
        let fromExtension = UTType(filenameExtension: fileExtension, conformingTo: .audio)
        switch fileExtension.lowercased() {
        case "m4a", "m4s", "mp4": return UTType.mpeg4Audio.identifier
        case "flac": return "org.xiph.flac"
        case "mp3": return UTType.mp3.identifier
        default:
            let fromMime = mimeType.flatMap { UTType(mimeType: $0, conformingTo: .audio) }
            return (fromMime ?? fromExtension ?? .audio).identifier
        }
    }
}

nonisolated enum StreamError: Error, CustomStringConvertible {
    case status(Int)
    /// 返回的是网页或报错内容
    case notMedia
    case replaced

    var description: String {
        switch self {
        case .status(let code): "HTTP \(code)"
        case .notMedia: "not media"
        case .replaced: "file was replaced"
        }
    }
}

/// 网络断了、太慢或连不上。和“这首歌本身有问题”要分开对待
nonisolated func isNetworkTrouble(_ error: any Error) -> Bool {
    let codes: Set<URLError.Code> = [
        .timedOut, .cannotFindHost, .cannotConnectToHost, .networkConnectionLost, .dnsLookupFailed, .notConnectedToInternet,
        .internationalRoamingOff, .callIsActive, .dataNotAllowed, .secureConnectionFailed
    ]
    var next: NSError? = error as NSError
    for _ in 0..<5 {
        guard let current = next else { return false }
        if current.domain == NSURLErrorDomain, codes.contains(URLError.Code(rawValue: current.code)) { return true }
        next = current.userInfo[NSUnderlyingErrorKey] as? NSError
    }
    return false
}

nonisolated protocol StreamTransferHandler: AnyObject {
    /// 返回 false 时放弃这次传输
    func received(_ response: HTTPURLResponse) -> Bool
    func received(_ data: Data)
    func finished(_ error: Error?)
}

/// 所有歌共用一个会话，切歌时能复用到同一个 CDN 的连接
nonisolated final class StreamNetwork: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let queue: DispatchQueue
    private let isLocal: Bool
    private var handlers: [ObjectIdentifier: any StreamTransferHandler] = [:]
    private var session: SyncRoutedSession!

    private func makeSession() -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        NetworkRoute.prepare(configuration)
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.timeoutIntervalForRequest = 20
        // 连不上时要尽快知道，由上面的重试决定等多久；交给系统等的话会无限转圈
        configuration.waitsForConnectivity = false
        configuration.networkServiceType = .avStreaming
        if isLocal { configuration.connectionProxyDictionary = [:] } else { ModMediaProtocol.prepare(configuration) }
        let callbacks = OperationQueue()
        callbacks.underlyingQueue = queue
        callbacks.maxConcurrentOperationCount = 1
        return URLSession(configuration: configuration, delegate: self, delegateQueue: callbacks)
    }

    /// `isLocal` 为真时只在局域网里直连，不走代理，也不算流量
    init(queue: DispatchQueue, isLocal: Bool = false) {
        (self.queue, self.isLocal) = (queue, isLocal)
        super.init()
        session = NetworkRoutes.shared.session { [unowned self] in makeSession() }
    }

    func start(_ request: URLRequest, handler: any StreamTransferHandler) -> URLSessionDataTask {
        dispatchPrecondition(condition: .onQueue(queue))
        let task = session.current().dataTask(with: request)
        handlers[ObjectIdentifier(task)] = handler
        task.resume()
        return task
    }

    func urlSession(
        _ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        let accepted = (response as? HTTPURLResponse).map { handlers[ObjectIdentifier(dataTask)]?.received($0) ?? false } ?? false
        completionHandler(accepted ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        if !isLocal { TrafficMeter.shared.add(Int64(data.count), .playback) }
        handlers[ObjectIdentifier(dataTask)]?.received(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        handlers.removeValue(forKey: ObjectIdentifier(task))?.finished(error)
    }
}
