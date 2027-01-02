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
    /// 播放器没要、听整首歌的那几处要用的一段
    private var filler: Filler?
    /// 哪里要不来，按缺的那一段从哪里开始分别记。别处通了不算这里也通了，这里真的来了数据就不再缺，自然不算数
    private var setbacks: [Int64: Setback] = [:]
    /// 最近一次就没要来的那一处，在那以后还什么都没通过。多半整个地址都不行，换个地方要也先歇着
    private var lastSetback: Int64?
    /// 刚才要中间的一段，服务器却从头发起了整个文件
    private var refusesParts = false
    /// 播放器正好也要这一段，跟着一起收，不重复下载
    private var joined: [Job] = []

    /// 分段的 MP4 和 FLAC 怎么说给播放器听。文件头到齐后决定一次，之后不变
    private var guise = Guise.undecided
    /// 最近用到的几段里每一帧在哪里。当前在放的和正要跳去的可能各看一段
    private var opened: [(index: Int, fragment: Mp4Fragment)] = []
    /// 磁盘写不下时正在放的一小段留在内存里
    private var spill = (start: Int64(0), data: Data())

    private enum Guise {
        case undecided
        case original
        case indexed(FragmentedAudio)
        case unpacked(FlacAudio)
    }

    private struct Setback {
        /// 连着几次了
        var count = 0
        var failedAt = ContinuousClock.now
        /// 到什么时候再要
        var until = ContinuousClock.now
    }

    /// 存着的读不出来，几次了
    private var repairs = 0
    /// 重新下过几次还是读不出来，不再试了
    private var isDamaged = false

    /// 从网上收的和从缓存里给播放器的字节数，两者之差就是省下来的流量
    private var servedFromDisk: Int64 = 0
    private var headBytes: Int64 = 0

    /// 从网上收到的、播放器在等的字节，只增不减，用来看还有没有动静。别处要的不算，不然会盖住播放器自己卡住了
    private var received: Int64 = 0
    /// 播放器要的数据最后没给成，停在它眼里的哪个位置
    private var failure: (position: Int64, error: any Error)?

    /// 最后是因为网络才放不下去的。播放器报出来的错误里不一定带着原因
    var failedOnNetwork: Bool { networkFailure.withLock { $0 } }

    private struct Head {
        static let bytes = CacheEntry.headBytes
        var task: URLSessionDataTask?
        weak var transfer: HeadTransfer?
        var heardAt = ContinuousClock.now
        var offset: Int64 = 0
        var attempts = 0
        /// 服务器不支持区间，这次传输会把整个文件从头发完
        var isWholeFile = false
        /// 服务器一边转码一边发，多长要等收完才知道
        var isLengthUnknown = false
        var waiting: [Job] = []
        /// 分享给房间的和预处理的，只等文件头
        var openings: [UUID: CheckedContinuation<Void, any Error>] = [:]
        /// 还没排上就说不等了的
        var abandoned: Set<UUID> = []
    }

    init(source: StreamSource, cache: StreamCache, network: StreamNetwork) {
        self.source = source
        self.cache = cache
        self.network = network
    }

    deinit {
        // 播放条目释放时一起收尾，此时已经没有别的引用，可以把剩余状态交给队列
        let cache = cache
        let tasks = jobs.values.compactMap(\.task) + [head.task, filler?.task].compactMap(\.self)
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

    // MARK: 给听整首歌的用

    var key: String { source.key }
    var fileExtension: String { source.fileExtension }

    /// 文件有多长。还没开始下载时不知道
    var availableLength: Int64? { cache.queue.sync { entry?.info.isHeadReady == true ? entry?.info.contentLength : nil } }

    /// 读已经下载的部分，不齐就返回空。`asks` 为真时顺手把缺的那段要过来；播放器正在往这里下就等它。
    ///
    /// 播放器缓冲够了会停下不下，剩下的全靠这里要，一次要少了整首歌会拖很久
    func read(at offset: Int64, count: Int, asks: Bool) -> Data? {
        if case .ready(let data) = answer(at: offset, count: count, isUnpacked: false, asks: asks) { data } else { nil }
    }

    /// 要的那一段现在怎么样
    enum Answer {
        case ready(Data)
        case coming
        /// 连着几次都要不来，多半是断网或者地址过期了
        case unreachable
        /// 存着的读不出来，重新下也没用
        case damaged
    }

    /// `isUnpacked` 说的是拆开以后的位置，和播放器拿到的是同一份
    func answer(at offset: Int64, count: Int, isUnpacked: Bool, asks: Bool) -> Answer {
        cache.queue.sync {
            guard !isDamaged else { return .damaged }
            guard let entry, entry.info.isHeadReady, let length = entry.info.contentLength else { return .coming }
            if isUnpacked { return unpacked(entry, at: offset, count: count, length: length, asks: asks) }
            let end = min(length, offset + Int64(count))
            if entry.info.ranges.covers(offset..<end), let data = bytes(entry, at: offset, count: Int(end - offset)) { return .ready(data) }
            let from = entry.info.ranges.contiguousEnd(from: offset)
            return missing(entry, from: from, to: min(length, max(end, from + 2 << 20)), asks: asks)
        }
    }

    /// 没有人在放时也从头往后一直要，返回从头起连着下好了多少字节
    func keepFilling() -> Int64 {
        cache.queue.sync {
            guard let entry else { return 0 }
            let from = entry.info.ranges.contiguousEnd(from: 0)
            if entry.info.isHeadReady, let length = entry.info.contentLength, from < length { ask(entry, from: from, to: min(length, from + 2 << 20)) }
            return from
        }
    }

    private func missing(_ entry: CacheEntry, from: Int64, to: Int64, asks: Bool) -> Answer {
        guard !isDamaged else { return .damaged }
        if asks { ask(entry, from: from, to: to) }
        return isStuck(from) ? .unreachable : .coming
    }

    /// 这里和整个地址，哪个更不行算哪个
    private func failures(_ from: Int64) -> Int { max(setbacks[from]?.count ?? 0, lastSetback.flatMap { setbacks[$0]?.count } ?? 0) }

    private func isStuck(_ from: Int64) -> Bool { failures(from) >= 5 && !isOnTheWay(from) }

    /// 正从头收整个文件，已经有新的来了，后面这些早晚会收到。中途断了的话，照以前要不来的次数算
    private func isOnTheWay(_ from: Int64) -> Bool { head.isWholeFile && head.task != nil && lastSetback == nil && from >= head.offset }

    /// 要不来的几处，已经从别的路来了的、正在路上的不算
    private var stuck: [Int64] { setbacks.filter { $1.count >= 5 }.keys.filter { entry?.info.ranges.contiguousEnd(from: $0) == $0 && !isOnTheWay($0) } }

    /// 存着的读不出来，再等也没有
    var isUnreadable: Bool { cache.queue.sync { isDamaged } }

    /// 有一处连着几次都要不来
    var isOutOfReach: Bool { cache.queue.sync { !stuck.isEmpty } }

    /// 一直要不来以后，再试着要一段，通了 `isOutOfReach` 就变回来。还在歇着的时候叫它不会多要
    func askAgain() {
        cache.queue.sync {
            guard let entry, entry.info.isHeadReady, let length = entry.info.contentLength, let from = stuck.min() else { return }
            ask(entry, from: from, to: min(length, from + 2 << 20))
        }
    }

    /// 说给播放器听时拆开了的 FLAC，拆开以后有多长。别的文件是空的
    var unpackedLength: Int64? { cache.queue.sync { if case .unpacked(let audio) = guise { audio.length } else { nil } } }

    private func unpacked(_ entry: CacheEntry, at offset: Int64, count: Int, length: Int64, asks: Bool) -> Answer {
        guard case .unpacked(let audio) = guise else { return .coming }
        var result = Data(capacity: count)
        if offset < audio.header.count { result = Data(audio.header.dropFirst(Int(offset)).prefix(count)) }
        while result.count < count {
            switch piece(of: audio, entry, from: offset + Int64(result.count), count: count - result.count) {
            case .ready(let sound, _): result += sound
            case .needs(let range, let isGuess):
                return missing(entry, from: range.lowerBound, to: isGuess ? range.upperBound : min(length, max(range.upperBound, range.lowerBound + 2 << 20)), asks: asks)
            case .damaged: return .damaged
            }
        }
        return .ready(result)
    }

    /// 拆开以前的文件是什么格式。播放器看到的是拆开以后的，不能拿去给人看
    var details: AudioDetails? {
        cache.queue.sync { if case .unpacked(let audio) = guise { AudioDetails(codec: "FLAC", sampleRate: Double(audio.sampleRate), bits: audio.bits, channels: audio.channels) } else { nil } }
    }

    /// 系统会不会照文件写的长度去裁开头那段空白，看不出来时为空
    var honorsDelay: Bool? {
        // 自己编的目录里没有 `sbgp`，系统不认
        if case .indexed = cache.queue.sync(execute: { guise }) { return false }
        return Mp4Header.honorsDelay { offset, count in
            var result = Data()
            // 队列是大家共用的，每次只占着读一小块
            while result.count < count {
                let at = offset + Int64(result.count), next = min(256 << 10, count - result.count)
                guard let part = cache.queue.sync(execute: { entry.flatMap { bytes($0, at: at, count: next) } }) else { return nil }
                result.append(part)
            }
            return result
        }
    }

    private func isPlayerFetching(_ offset: Int64) -> Bool { jobs.values.contains { $0.reaches(offset) } }

    private func isResting(_ from: Int64) -> Bool { [from, lastSetback].contains { $0.flatMap { setbacks[$0] }.map { $0.until > .now } ?? false } }

    /// 从 `from` 起缺一段，没有人正往这里下，也没在歇着的话就去要
    private func ask(_ entry: CacheEntry, from: Int64, to: Int64) {
        guard filler == nil, !head.isWholeFile, !isPlayerFetching(from) else { return }
        if refusesParts {
            // 播放器正在收的也是从头来的整个文件，等它就好，不收两遍
            if !jobs.values.contains(where: { $0.task != nil }) { startsWholeFile() }
        } else if !isResting(from) {
            fill(entry, from: from, to: to)
        }
    }

    /// 从 `from` 起的一段没要来。歇一会儿再让人来要，不连着敲服务器。一直要不来的越歇越久，最多一分钟
    private func failed(_ from: Int64) {
        setbacks = setbacks.filter { entry?.info.ranges.contiguousEnd(from: $0.key) == $0.key }
        let count = failures(from) + 1, rest = Duration.seconds(2 << min(5, max(0, count - 4)))
        setbacks[from] = Setback(count: count, until: .now + rest)
        lastSetback = from
        cache.queue.asyncAfter(deadline: .now() + rest / .seconds(1)) { [weak self] in self?.releaseJoined() }
    }

    /// 播放器这边通了。它是在那之后才去要的话，说明网络好了，没要来的几处不用歇满，各再试一次
    private func playerGotThrough(_ job: Job) {
        lastSetback = nil
        for (from, setback) in setbacks where setback.failedAt < job.startedAt { setbacks[from] = Setback(count: min(setback.count, 4), failedAt: setback.failedAt) }
    }

    /// 存着的读不出来，那一段不算数了，重新去要。开头要修正过才能用，等不了；一直读不出来的也不再试
    private func mend(_ entry: CacheEntry, _ range: Range<Int64>) {
        repairs += 1
        entry.forget(range)
        entry.save()
        if repairs > 3 || !entry.info.isHeadReady { isDamaged = true }
    }

    private func fill(_ entry: CacheEntry, from: Int64, to: Int64) {
        let next = Filler(loader: self, offset: from)
        next.task = network.start(request(from: from, to: min(to, entry.info.ranges.nextStart(after: from) ?? to)), handler: next)
        filler = next
    }

    private func releaseJoined() {
        let waiting = joined
        joined = []
        waiting.forEach(advance)
    }

    private final class Filler: StreamTransferHandler {
        private weak var loader: StreamLoader?
        private(set) var offset: Int64
        private let start: Int64
        private(set) var heardAt = ContinuousClock.now
        var task: URLSessionDataTask?
        init(loader: StreamLoader, offset: Int64) { (self.loader, self.offset, start) = (loader, offset, offset) }

        func received(_ response: HTTPURLResponse) -> Bool {
            loader?.refusesParts = response.statusCode == 200 && StreamLoader.problem(with: response) == nil
                && response.expectedContentLength == loader?.entry?.info.contentLength
            return response.statusCode == 206 && StreamLoader.problem(with: response) == nil && StreamLoader.part(response)?.lowerBound == offset
                && StreamLoader.totalLength(response) == loader?.entry?.info.contentLength
        }

        func received(_ data: Data) {
            heardAt = .now
            guard let loader, let entry = loader.entry else { return }
            do {
                try loader.write(data, to: entry, at: offset)
                if !loader.joined.isEmpty { loader.received += Int64(data.count) }
                loader.lastSetback = nil
                offset += Int64(data.count)
            } catch {
                // 磁盘写不进去，再要一遍还是存不下
                loader.setbacks[offset] = Setback(count: max(loader.setbacks[offset]?.count ?? 0, 3))
                task?.cancel()
            }
            loader.releaseJoined()
        }

        func finished(_ error: (any Error)?) {
            guard let loader else { return }
            loader.filler = nil
            // 说成功了却什么都没给的，再要一遍多半还是这样
            if error != nil || offset == start { loader.failed(offset) }
            loader.releaseJoined()
        }
    }

    // MARK: 给看门狗用的

    /// `isAbandoned` 为真时，要数据失败过，播放器又没有再来要，等多久都不会有了
    var supply: (received: Int64, isAbandoned: Bool) { cache.queue.sync { (received, failure != nil && jobs.isEmpty) } }

    /// 跳到别处了
    func forgetFailure() { cache.queue.async { [weak self] in self?.failure = nil } }

    /// 最后一次为什么没给成。地址里可能带凭据，这里只有编号
    var failureReason: String? {
        cache.queue.sync { failure.map { ($0.error as? StreamError)?.description ?? errorTrail($0.error) } }
    }

    /// 应用被挂起以后连接多半已经断了，系统不一定会说。太久没送来东西的都断开重新要
    func revive(silentFor limit: Duration) {
        cache.queue.async { [weak self] in
            guard let self else { return }
            let now = ContinuousClock.now
            func isDead(_ heardAt: ContinuousClock.Instant) -> Bool { heardAt.duration(to: now) > limit }
            let dead = jobs.values.filter { $0.task != nil && isDead($0.heardAt) }
            guard !dead.isEmpty || head.task != nil && isDead(head.heardAt) || filler.map({ $0.task != nil && isDead($0.heardAt) }) == true else { return }
            // 原来的连接会接着拿来用，断了的也一样，所以换一批新的
            network.renew()
            if let filler, let task = filler.task, isDead(filler.heardAt) { task.cancel() }
            if head.task != nil, isDead(head.heardAt) {
                stopHead()
                releaseWaiting()
            }
            for job in dead {
                stopTransfer(job)
                advance(job)
            }
        }
    }

    // MARK: 分享给房间

    /// 等文件头到齐，返回缓存文件在哪、总长和开头的一小段。
    ///
    /// 有的服务器一边转码一边发，要整首发完才知道多长，所以取消时马上断开，不等它
    func open() async throws -> (file: URL, start: Data, length: Int64) {
        let id = UUID()
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                cache.queue.async { [self] in
                    guard head.abandoned.remove(id) == nil else { return continuation.resume(throwing: CancellationError()) }
                    guard !openEntry().info.isHeadReady else { return continuation.resume() }
                    head.openings[id] = continuation
                    if head.task == nil { startHead() }
                }
            }
        } onCancel: {
            cache.queue.async { [self] in abandon(id) }
        }
        return try cache.queue.sync {
            guard let entry, let length = entry.info.contentLength, let start = bytes(entry, at: 0, count: Int(min(64, length))) else { throw StreamError.replaced }
            return (entry.fileURL, start, length)
        }
    }

    private func abandon(_ id: UUID) {
        guard let opening = head.openings.removeValue(forKey: id) else {
            head.abandoned.insert(id)
            return
        }
        opening.resume(throwing: CancellationError())
        // 播放器也在用的照常下
        if head.openings.isEmpty, jobs.isEmpty { stopHead() }
    }

    /// 从 `offset` 起连着有多少字节，缺的顺手去要；内容换过或者要不到时为 -1。会从别的线程来问
    func available(from offset: Int64, of length: Int64) -> Int64 {
        cache.queue.sync {
            guard let entry, entry.info.contentLength == length else { return -1 }
            let ready = entry.info.ranges.contiguousEnd(from: offset) - offset
            guard ready <= 0 else { return ready }
            if isStuck(offset) { return -1 }
            ask(entry, from: offset, to: min(length, offset + 512 << 10))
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
        // 又来要没给成的那一段了
        if let failure, let data = request.dataRequest, data.requestedOffset <= failure.position,
           data.requestsAllDataToEndOfResource || failure.position < data.requestedOffset + Int64(data.requestedLength) { self.failure = nil }
        advance(job)
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest) {
        guard let job = jobs.removeValue(forKey: ObjectIdentifier(request)) else { return }
        job.task?.cancel()
        head.waiting.removeAll { $0 === job }
        joined.removeAll { $0 === job }
        entry?.save()
    }

    // MARK: -

    /// 只在 `cache.queue` 上读写
    fileprivate final class Job: @unchecked Sendable {
        let request: AVAssetResourceLoadingRequest
        /// 播放器要到哪里了。翻译过的文件里，这不是原文件的位置
        var position: Int64
        var task: URLSessionDataTask?
        weak var transfer: Transfer?
        var heardAt = ContinuousClock.now
        var startedAt = ContinuousClock.now
        /// 正在下载的这一趟从原文件哪里开始，接下来写到哪里
        var start: Int64 = 0
        var writeOffset: Int64 = 0
        /// 服务器不管从哪里要都从前面发起，要等它一路发到想要的地方
        var isCatchingUp = false
        var attempts = 0
        /// 已经排好队接着喂，不用再排一次
        var isQueued = false

        init(_ request: AVAssetResourceLoadingRequest) {
            self.request = request
            position = request.dataRequest?.requestedOffset ?? 0
        }

        /// 正在下的这一趟接着就是 `offset`，等着就行
        func reaches(_ offset: Int64) -> Bool { task != nil && (writeOffset == offset || isCatchingUp && writeOffset < offset) }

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
        switch guise {
        case .undecided: return decideGuise(for: job, entry, length: length)
        case .indexed(let audio): return advance(job, in: audio, entry)
        case .unpacked(let audio): return advance(job, in: audio, entry)
        case .original: break
        }
        describe(job, length: length)
        let jobEnd = job.end(length: length)
        if job.position >= jobEnd { return finish(job, error: nil) }
        let cachedEnd = entry.info.ranges.contiguousEnd(from: job.position)
        guard cachedEnd > job.position else {
            return obtain(job, entry, from: job.position, to: jobEnd)
        }
        let end = min(cachedEnd, jobEnd)
        let count = Int(min(end - job.position, 256 << 10))
        guard let data = bytes(entry, at: job.position, count: count) else { return recover(job) }
        job.request.dataRequest?.respond(with: data)
        job.position += Int64(data.count)
        servedFromDisk += Int64(data.count)
        // 每次只喂一小块再排队，播放器随时能取消，内存里也不会堆整首歌
        cache.queue.async { [weak self] in self?.advance(job) }
    }

    /// 存着的读不出来。那一段已经不算数了，重新要来接着给；几次都这样才算放不了
    private func recover(_ job: Job) { if isDamaged { finish(job, error: URLError(.cannotOpenFile)) } else { advance(job) } }

    private func obtain(_ job: Job, _ entry: CacheEntry, from: Int64, to end: Int64) {
        // 整个文件正在从头发过来，再开一个请求也只会重头来
        if head.isWholeFile {
            head.waiting.append(job)
        } else if let filler, filler.task != nil, filler.offset == from {
            joined.append(job)
        } else {
            fetch(job, entry, from: from, end: end)
        }
    }

    // MARK: 换个说法的文件

    /// 分段的 MP4 系统要把每一段的开头都读一遍才肯播，等于先下完，见 `FragmentedAudio`；FLAC 会跳错地方，见 `FlacAudio`
    private func decideGuise(for job: Job, _ entry: CacheEntry, length: Int64) {
        let ready = entry.info.ranges.contiguousEnd(from: 0)
        var wanted = Head.bytes
        while case .undecided = guise {
            guard let start = bytes(entry, at: 0, count: Int(min(ready, wanted))) else { return recover(job) }
            let (seen, needed) = Self.look(at: start, length: length)
            guise = seen
            guard let needed else { break }
            if needed <= wanted || needed > 8 << 20 || setbacks[ready]?.count ?? 0 >= 3 {
                guise = .original
            } else if needed <= ready {
                wanted = needed
            } else if head.isWholeFile || startsWholeFile() {
                // 整个文件正在从头发过来，另外去要也只会又从头发，等它发到这里就好
                head.waiting.append(job)
                return
            } else {
                joined.append(job)
                ask(entry, from: ready, to: min(length, needed + 32 << 10))
                return
            }
        }
        advance(job)
    }

    /// 上次只缓存了开头，这次才知道服务器总是从头发整个文件，那就从头收一遍。一次只试一趟，中途断了的照样算在 `setbacks` 里
    @discardableResult
    private func startsWholeFile() -> Bool {
        guard refusesParts, head.task == nil else { return false }
        refusesParts = false
        startHead()
        head.isWholeFile = true
        return true
    }

    /// 开头还不够看时一起返回至少要到哪里
    private static func look(at start: Data, length: Int64) -> (Guise, needed: Int64?) {
        switch FlacAudio.read(start, fileLength: length) {
        case .ready(let audio): return (.unpacked(audio), nil)
        case .needs(let end): return (.undecided, end)
        case .unsupported: break
        }
        switch FragmentedAudio.read(start, fileLength: length) {
        case .ready(let audio): return (.indexed(audio), nil)
        case .needs(let end): return (.undecided, end)
        case .unsupported: return (.original, nil)
        }
    }

    private enum Piece {
        /// `raw` 是用掉了原文件里的多少字节
        case ready(Data, raw: Int)
        case needs(Range<Int64>, isGuess: Bool)
        case damaged
    }

    /// 拆开以后从 `offset` 起的一段，已经下到的有多少给多少，最多 `count` 字节
    private func piece(of audio: FlacAudio, _ entry: CacheEntry, from offset: Int64, count: Int) -> Piece {
        var sound = Data(), raw = 0
        while sound.count < count, offset + Int64(sound.count) < audio.length {
            let (block, skipped) = Int(offset - Int64(audio.header.count) + Int64(sound.count)).quotientAndRemainder(dividingBy: audio.blockBytes)
            var missing: (range: Range<Int64>, isGuess: Bool)?
            let before = repairs, place = audio.place(of: block, ready: { readyEnd(entry, from: $0) }, read: { bytes(entry, at: $0, count: $1) })
            // 找的时候才发现有的读不出来，照还剩下的重新找
            guard repairs == before else { if isDamaged { return .damaged } else { continue } }
            switch place {
            case .needs(let range, let isGuess): missing = (range, isGuess)
            case .found(let range):
                let ready = readyEnd(entry, from: range.lowerBound)
                if ready < range.upperBound {
                    missing = (ready..<range.upperBound, false)
                } else {
                    guard let packed = bytes(entry, at: range.lowerBound, count: range.count) else { if isDamaged { return .damaged } else { continue } }
                    guard let whole = audio.sound(of: block, packed) else { continue }
                    let part = whole.dropFirst(skipped).prefix(count - sound.count)
                    sound += part
                    // 一帧常常分两次才给完，每次只算自己那一份，加起来正好是一帧
                    raw += range.count * (skipped + part.count) / whole.count - range.count * skipped / whole.count
                }
            }
            guard let missing else { continue }
            if !sound.isEmpty { break }
            // 说缺的其实有，只能是缓存文件读不出来了
            return readyEnd(entry, from: missing.range.lowerBound) > missing.range.lowerBound ? .damaged : .needs(missing.range, isGuess: missing.isGuess)
        }
        return .ready(sound, raw: raw)
    }

    private func advance(_ job: Job, in audio: FlacAudio, _ entry: CacheEntry) {
        describe(job, length: audio.length)
        let end = job.end(length: audio.length), first = Int64(audio.header.count)
        guard job.position < end else { return finish(job, error: nil) }
        if job.position < first { return hand(job, audio.header[Int(job.position)..<Int(min(first, end))]) }
        // 一次只喂一小块，随时能取消，内存里也不会堆整首歌
        switch piece(of: audio, entry, from: job.position, count: Int(min(end - job.position, 256 << 10))) {
        case .ready(let sound, let raw):
            servedFromDisk += Int64(raw)
            hand(job, sound)
        case .needs(let range, let isGuess):
            // 正在往这里下，来一点喂一点
            guard !job.reaches(range.lowerBound) else { return }
            stopTransfer(job)
            obtain(job, entry, from: range.lowerBound, to: isGuess ? range.upperBound : max(range.upperBound, audio.fileEnd(for: end)))
        case .damaged: finish(job, error: URLError(.cannotOpenFile))
        }
    }

    private func advance(_ job: Job, in audio: FragmentedAudio, _ entry: CacheEntry) {
        describe(job, length: audio.length)
        let end = job.end(length: audio.length), first = Int64(audio.index.count)
        guard job.position < end else { return finish(job, error: nil) }
        if job.position < first { return hand(job, audio.index[Int(job.position)..<Int(min(first, end))]) }
        let (number, skipped) = Int(job.position - first).quotientAndRemainder(dividingBy: audio.frameBytes)
        let index = audio.fragment(holding: number), fragment = audio.fragments[index], before = repairs
        let ready = readyEnd(entry, from: fragment.offset), known = frames(of: index, in: audio, entry, upTo: Int(min(ready, fragment.end) - fragment.offset))
        guard repairs == before else { return recover(job) }
        let row = number - fragment.firstFrame, available = Int(ready - fragment.offset)
        var last = row
        // 一次只喂一小块，随时能取消，内存里也不会堆整首歌
        while last < known.frames.count, last - row < 128, known.frames[last].upperBound <= available { last += 1 }
        if last > row {
            let from = known.frames[row].lowerBound, to = known.frames[last - 1].upperBound
            servedFromDisk += Int64(to - from)
            guard let data = bytes(entry, at: fragment.offset + Int64(from), count: to - from) else { return recover(job) }
            var filled = Data(capacity: (last - row) * audio.frameBytes)
            for frame in known.frames[row..<last] {
                let size = min(frame.count, audio.frameBytes), start = data.startIndex + frame.lowerBound - from
                filled.append(data[start..<start + size])
                filled.append(Data(count: audio.frameBytes - size))
            }
            return hand(job, filled.dropFirst(skipped).prefix(Int(min(Int64(filled.count), end - job.position))))
        }
        if ready >= fragment.end {
            // 目录说有、段里却没有的帧，拿前一帧补上，时间才对得上。前一帧要是伸到了这一段外面，再读多少次都读不出来
            guard let previous = known.frames.last, previous.upperBound <= available, previous.count <= audio.frameBytes else { return finish(job, error: StreamError.damaged) }
            guard let data = bytes(entry, at: fragment.offset + Int64(previous.lowerBound), count: previous.count) else { return recover(job) }
            return hand(job, (data + Data(count: audio.frameBytes - data.count)).dropFirst(skipped).prefix(Int(min(Int64(audio.frameBytes), end - job.position))))
        }
        // 正在往这里下，来一点喂一点
        guard !job.reaches(ready) else { return }
        stopTransfer(job)
        obtain(job, entry, from: ready, to: audio.fileEnd(for: end))
    }

    private func hand(_ job: Job, _ data: Data) {
        job.request.dataRequest?.respond(with: data)
        job.position += Int64(data.count)
        guard !job.isQueued else { return }
        job.isQueued = true
        cache.queue.async { [weak self] in
            job.isQueued = false
            self?.advance(job)
        }
    }

    private func frames(of index: Int, in audio: FragmentedAudio, _ entry: CacheEntry, upTo available: Int) -> Mp4Fragment {
        let place = opened.firstIndex { $0.index == index }
        var fragment = place.map { opened.remove(at: $0).fragment } ?? Mp4Fragment()
        let offset = audio.fragments[index].offset
        fragment.scan(upTo: available, offset: offset) { bytes(entry, at: offset + Int64($0), count: $1) }
        opened.append((index, fragment))
        if opened.count > 4 { opened.removeFirst() }
        return fragment
    }

    /// 从 `offset` 起连着有多少，写不进磁盘的那一小段也算
    private func readyEnd(_ entry: CacheEntry, from offset: Int64) -> Int64 {
        let end = entry.info.ranges.contiguousEnd(from: offset), kept = spill.start + Int64(spill.data.count)
        return spill.start <= end && end < kept ? entry.info.ranges.contiguousEnd(from: kept) : end
    }

    private func bytes(_ entry: CacheEntry, at offset: Int64, count: Int) -> Data? {
        let end = offset + Int64(count)
        var result = Data(capacity: count), at = offset
        while at < end {
            let stored = min(end, entry.info.ranges.contiguousEnd(from: at)), start = at - spill.start
            let part = stored > at ? try? entry.read(at: at, count: Int(stored - at))
                : start >= 0 ? Data(spill.data.dropFirst(Int(start)).prefix(Int(end - at))) : nil
            guard let part, !part.isEmpty else {
                if stored > at { mend(entry, at..<stored) }
                return nil
            }
            result.append(part)
            at += Int64(part.count)
        }
        return result
    }

    /// `playing` 是正在放的那一帧在原文件哪里
    private func keep(_ data: Data, at offset: Int64, playing: Int64) {
        if spill.start + Int64(spill.data.count) != offset { spill = (offset, Data()) }
        spill.data.append(data)
        // 放过去的就不留了
        let passed = Int(min(Int64(spill.data.count), max(0, playing - spill.start)))
        if passed > 0 { spill = (spill.start + Int64(passed), Data(spill.data.dropFirst(passed))) }
    }

    private func describe(_ job: Job, length: Int64) {
        guard let information = job.request.contentInformationRequest, information.contentLength != length else { return }
        information.contentType = if case .unpacked = guise { "com.apple.coreaudio-format" } else {
            Self.contentType(mimeType: source.mimeType ?? entry?.info.mimeType, fileExtension: seenExtension ?? source.fileExtension)
        }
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

    private func fetch(_ job: Job, _ entry: CacheEntry, from: Int64, end: Int64) {
        let stop = min(end, entry.info.ranges.nextStart(after: from) ?? end)
        (job.start, job.writeOffset, job.isCatchingUp) = (from, from, false)
        let transfer = Transfer(loader: self, job: job)
        (job.transfer, job.heardAt, job.startedAt) = (transfer, .now, .now)
        job.task = network.start(request(from: from, to: stop), handler: transfer)
    }

    /// 自己不要这一趟了，之后它说什么都不算。不是从这里断开的都当成断线，要重新来
    private func stopTransfer(_ job: Job) {
        let task = job.task
        (job.transfer, job.task) = (nil, nil)
        task?.cancel()
    }

    private func stopHead() {
        let task = head.task
        (head.transfer, head.task, head.isWholeFile) = (nil, nil, false)
        task?.cancel()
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
        let transfer = HeadTransfer(loader: self)
        (head.transfer, head.heardAt) = (transfer, .now)
        head.task = network.start(request(from: 0, to: Head.bytes), handler: transfer)
    }

    private func releaseWaiting() {
        let waiting = head.waiting
        head.waiting = []
        waiting.forEach(advance)
        guard !head.openings.isEmpty else { return }
        guard openEntry().info.isHeadReady else { return head.task == nil ? startHead() : () }
        head.openings.values.forEach { $0.resume() }
        head.openings = [:]
    }

    private func failWaiting(_ error: any Error) {
        stopHead()
        let waiting = head.waiting
        head.waiting = []
        waiting.forEach { finish($0, error: error) }
        head.openings.values.forEach { $0.resume(throwing: error) }
        head.openings = [:]
    }

    private final class HeadTransfer: StreamTransferHandler {
        private weak var loader: StreamLoader?
        init(loader: StreamLoader) { self.loader = loader }
        /// 已经不要了的那一趟，不能动到新的
        private var current: StreamLoader? { loader?.head.transfer === self ? loader : nil }
        func received(_ response: HTTPURLResponse) -> Bool { current?.acceptHead(response) ?? false }
        func received(_ data: Data) { current?.storeHead(data) }
        func finished(_ error: (any Error)?) { current?.headEnded(error) }
    }

    private func acceptHead(_ response: HTTPURLResponse) -> Bool {
        head.heardAt = .now
        if isBusy(response), head.attempts < 8 {
            head.attempts += 1
            stopHead()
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
            head.isWholeFile = false
            guard Self.part(response)?.lowerBound == 0 else {
                failWaiting(URLError(.badServerResponse))
                return false
            }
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
        head.heardAt = .now
        received += Int64(data.count)
        do {
            // 从头再收一遍时，已经有的不重写：开头那段修正过
            let kept = entry.info.isHeadReady ? entry.info.ranges.contiguousEnd(from: head.offset) - head.offset : 0
            let fresh = data.dropFirst(Int(clamping: kept))
            if !fresh.isEmpty {
                try write(fresh, to: entry, at: head.offset + Int64(data.count - fresh.count))
                // 有新的来了就是通了，别处还没收到的不能再算成要不来
                lastSetback = nil
            }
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
        if head.isLengthUnknown, head.offset > 0, error == nil {
            let entry = openEntry()
            entry.describe(length: head.offset, mimeType: nil)
            do { try entry.prepareHead(length: Int(min(Head.bytes, head.offset))) } catch { return failWaiting(error) }
            entry.save()
            return releaseWaiting()
        }
        if openEntry().info.isHeadReady, error == nil { return releaseWaiting() }
        head.attempts += 1
        guard head.attempts <= 5 else { return failWaiting(Self.reason(error)) }
        cache.queue.asyncAfter(deadline: .now() + Self.retryDelay(head.attempts)) { [weak self] in
            guard let self, self.head.task == nil else { return }
            self.releaseWaiting()
        }
    }

    /// 没有人要它断却断了，和掉线一样
    private static func reason(_ error: (any Error)?) -> any Error {
        guard let error else { return URLError(.zeroByteResource) }
        return (error as? URLError)?.code == .cancelled ? URLError(.networkConnectionLost) : error
    }

    private static func retryDelay(_ attempt: Int) -> Double { 0.4 * pow(2, Double(attempt - 1)) }

    private static func totalLength(_ response: HTTPURLResponse) -> Int64? {
        response.value(forHTTPHeaderField: "Content-Range")?.split(separator: "/").last.flatMap { Int64($0) }
    }

    /// 发来的是哪一段。中间的代理可能不管要的是哪一段，照旧发开头
    private static func part(_ response: HTTPURLResponse) -> Range<Int64>? {
        guard let range = response.value(forHTTPHeaderField: "Content-Range")?.lowercased(), let mark = range.range(of: "bytes") else { return nil }
        let ends = range[mark.upperBound...].prefix { $0 != "/" }.split(separator: "-").map { Int64($0.trimmingCharacters(in: .whitespaces)) }
        guard ends.count == 2, let first = ends[0], let last = ends[1], first <= last, last < .max else { return nil }
        return first..<last + 1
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
        if let error {
            networkFailure.withLock { $0 = isNetworkTrouble(error) }
            if !job.request.isCancelled, job.request.dataRequest != nil { failure = (job.position, error) }
        } else if let failure, let data = job.request.dataRequest, data.requestedOffset <= failure.position, failure.position < job.position {
            // 另一个请求把那一段给成了
            self.failure = nil
        }
        jobs[ObjectIdentifier(job.request)] = nil
        stopTransfer(job)
        entry?.save()
        guard !job.request.isCancelled, !job.request.isFinished else { return }
        if let error { job.request.finishLoading(with: error) } else { job.request.finishLoading() }
    }

    fileprivate final class Transfer: StreamTransferHandler {
        private weak var loader: StreamLoader?
        private let job: Job

        init(loader: StreamLoader, job: Job) {
            self.loader = loader
            self.job = job
        }

        /// 中途换了一趟的，旧的那趟说什么都不算
        private var isCurrent: Bool { job.transfer === self }

        func received(_ response: HTTPURLResponse) -> Bool { isCurrent && loader?.accept(response, job) == true }
        func received(_ data: Data) { if isCurrent { loader?.store(data, job) } }
        func finished(_ error: Error?) { if isCurrent { loader?.transferEnded(error, job) } }
    }

    private func isBusy(_ response: HTTPURLResponse) -> Bool { source.isFromRoom && response.statusCode == 503 }

    private func accept(_ response: HTTPURLResponse, _ job: Job) -> Bool {
        job.heardAt = .now
        if isBusy(response) {
            stopTransfer(job)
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
        // 整个文件已经在从头收了，不再收一遍
        if !isPart, head.isWholeFile {
            stopTransfer(job)
            head.waiting.append(job)
            return false
        }
        let length = isPart ? Self.totalLength(response) : response.expectedContentLength > 0 ? response.expectedContentLength : entry.info.contentLength
        guard length == entry.info.contentLength else { return refuse(job, entry) }
        // 从前面发起的照样能用，只是要等；从后面发起的中间缺一块，接不上
        // 没到要的地方就结束了的，收下来也是白收
        guard let part = isPart ? Self.part(response) : 0..<Int64.max, part.contains(job.start) else {
            finish(job, error: URLError(.badServerResponse))
            return false
        }
        (job.writeOffset, job.isCatchingUp) = (part.lowerBound, !isPart || part.lowerBound < job.start)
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
        let entry = openEntry()
        job.heardAt = .now
        received += Int64(data.count)
        let offset = job.writeOffset
        // 送来了要的那一段才算通了。总发开头的服务器，再要多少遍都一样
        if offset + Int64(data.count) > job.start {
            job.attempts = 0
            playerGotThrough(job)
        }
        // 实在写不下时不缓存，也要能接着听
        var isStored = true
        do { try write(data, to: entry, at: offset) } catch { isStored = false }
        job.writeOffset += Int64(data.count)
        let playing: Int64? = switch guise {
        case .indexed(let audio): audio.fragments[audio.fragment(holding: max(0, Int(job.position - Int64(audio.index.count))) / audio.frameBytes)].offset
        case .unpacked(let audio): audio.fileStart(for: job.position)
        case .original, .undecided: nil
        }
        if let playing {
            // 刚下载的也经过缓存再给出去，不能算成省下来的
            servedFromDisk -= Int64(data.count)
            if !isStored { keep(data, at: offset, playing: playing) }
            return advance(job)
        }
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
        // 收到过要的数据时 attempts 是 0；一个字节都没来的“成功”也算失败，否则会原地打转
        job.attempts += 1
        guard job.attempts <= 5 else { return finish(job, error: Self.reason(error)) }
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
    case damaged

    var description: String {
        switch self {
        case .status(let code): "HTTP \(code)"
        case .notMedia: "not media"
        case .replaced: "file was replaced"
        case .damaged: "file is damaged"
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
    private let isWifiOnly: Bool
    private var handlers: [ObjectIdentifier: any StreamTransferHandler] = [:]
    private var session: SyncRoutedSession!

    private func makeSession() -> URLSession {
        let callbacks = OperationQueue()
        callbacks.underlyingQueue = queue
        callbacks.maxConcurrentOperationCount = 1
        return URLSession(configuration: makeConfiguration(), delegate: self, delegateQueue: callbacks)
    }

    func makeConfiguration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        NetworkRoute.prepare(configuration)
        configuration.urlCache = nil
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.timeoutIntervalForRequest = 20
        // 连不上时要尽快知道，由上面的重试决定等多久；交给系统等的话会无限转圈
        configuration.waitsForConnectivity = false
        configuration.networkServiceType = .avStreaming
        // 半路断开 Wi-Fi 时由系统拦住，自己看网络总会晚一步
        configuration.allowsCellularAccess = !isWifiOnly
        configuration.allowsExpensiveNetworkAccess = !isWifiOnly
        if isLocal { configuration.connectionProxyDictionary = [:] } else { ModMediaProtocol.prepare(configuration) }
        return configuration
    }

    /// `isLocal` 为真时只在局域网里直连，不走代理，也不算流量。`isWifiOnly` 为真时不用移动网络和个人热点
    init(queue: DispatchQueue, isLocal: Bool = false, isWifiOnly: Bool = false) {
        (self.queue, self.isLocal, self.isWifiOnly) = (queue, isLocal, isWifiOnly)
        super.init()
        session = NetworkRoutes.shared.session { [unowned self] in makeSession() }
    }

    /// 之后的请求都用新的连接，正在传的照样传完
    func renew() {
        dispatchPrecondition(condition: .onQueue(queue))
        let old = session.current()
        session = NetworkRoutes.shared.session { [unowned self] in makeSession() }
        old.finishTasksAndInvalidate()
    }

    func start(_ request: URLRequest, handler: any StreamTransferHandler) -> URLSessionDataTask {
        dispatchPrecondition(condition: .onQueue(queue))
        let task = session.current().dataTask(with: request)
        handlers[ObjectIdentifier(task)] = handler
        task.resume()
        return task
    }

    /// 像系统那样，不打招呼就把正在传的都掐断
    func cutForTesting() {
        queue.sync { session.current().getAllTasks { $0.forEach { $0.cancel() } } }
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
