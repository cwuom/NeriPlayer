import Foundation
import NeriCore
import Observation
import OSLog
import UIKit

/// 下载：交给系统后台会话，应用被挂起也会继续；地址会过期，所以轮到谁才去解析谁
@Observable
final class DownloadManager {
    enum State: Equatable {
        case waiting
        case running(Double)
        case failed(ErrorKind)
    }

    struct Entry: Identifiable {
        let song: Song
        let encodedSong: String
        var state: State
        /// 自动下载的收藏，用户没点过，不能花流量
        var wifiOnly = false
        /// 应用自己加进来的，空间不宽裕时先不下
        var sparesRoom = false
        /// 排着队时用户点过“用移动网络继续下载”。只管这一首，下完就没了，设置里的偏好不变
        var overCellular = false
        var id: String { song.key }
    }

    /// 从开始排队到全部有结果算一轮，用来显示总进度
    struct Round: Equatable {
        var total = 0
        var done = 0
    }

    /// 还没完成的任务，按加入顺序
    private(set) var pending: [Entry] = [] {
        didSet {
            // 下载页只关心队列有没有内容，进度变化留给等待区
            let busy = !pending.isEmpty
            if hasPending != busy { hasPending = busy }
        }
    }
    private(set) var hasPending = false
    private(set) var round = Round()
    @ObservationIgnored private var failures: [(song: Song, kind: ErrorKind)] = []
    private(set) var downloadedKeys: Set<String> = []
    /// 下载好的 B 站视频，键是视频的编号
    @ObservationIgnored private var videos: [String: [Song]] = [:]

    @ObservationIgnored private let core: MusicCore
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private let cache: StreamCache
    @ObservationIgnored let local: LocalLibrary
    @ObservationIgnored private let transfer: any DownloadTransport
    @ObservationIgnored private let pendingFile: URL
    @ObservationIgnored private let encode: (Song) -> String
    @ObservationIgnored private let resolve: @MainActor (Song, AudioQuality) async throws -> ResolvedStream
    /// 有模组管下载时，每次先问它让下哪几首
    @ObservationIgnored private let asks: () -> Bool
    @ObservationIgnored private let approve: @MainActor ([Song]) async throws -> [Song]

    private struct Attempt {
        let id: UUID?
        /// 只有已经提交给系统的请求才需要撤回，解析中和收尾时都是 nil
        var overCellular: Bool?
    }
    @ObservationIgnored private var active: [String: Attempt] = [:]
    /// 地址过期后已经换过一次的歌
    @ObservationIgnored private var renewed: Set<String> = []
    @ObservationIgnored private var work: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var backgroundTask = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private var hasDrained = false
    /// 每全部取消一次加一
    @ObservationIgnored private var clearances = 0
    /// 系统可能在界面出现之前就在后台送来结果，这时排队清单还没读进来，不能往回写
    @ObservationIgnored private(set) var isRestored = false
    /// 已经分给谁的文件名。落盘之前别的歌不能再用
    @ObservationIgnored private var names: [String: String] = [:]
    /// 下好了，但标签和封面还没写进文件的歌
    @ObservationIgnored private var untagged: Set<String> { didSet { UserDefaults.standard.set(untagged.sorted(), forKey: Self.untaggedKey) } }
    /// 写进标签和封面以后文件会变大。每变一次加一，显示占用的地方跟着重新算
    private(set) var resizes = 0
    /// 一轮里没下成的歌，全部有结果后一起说
    @ObservationIgnored var onFailures: (([(song: Song, kind: ErrorKind)]) -> Void)?

    /// 排着队但现在不能下的原因
    enum Hold { case offline, wifiOnly, space }
    private var isOnline = true
    private var isOnCellular = false
    var hold: Hold? { !isOnline ? .offline : isOnCellular && !settings.download.overCellular ? .wifiOnly : nil }
    func hold(for entry: Entry) -> Hold? {
        guard isOnline else { return .offline }
        return isOnCellular && !allowsCellular(entry) ? .wifiOnly : entry.sparesRoom && !hasRoom ? .space : nil
    }
    /// 自动下载还能不能接着下，每次要开始下一首时看一眼
    private var hasRoom = true
    @ObservationIgnored private let checkRoom: () -> Bool
    /// 这几首里有在等的就给出原因。单独放行过的已经在下了，不能再说要等 Wi‑Fi。模组还没点头、没排进来的按设置里的算
    func hold(for songs: [Song]) -> Hold? {
        let keys = Set(songs.map(\.key)), entries = pending.filter { keys.contains($0.id) }
        return entries.lazy.compactMap { self.hold(for: $0) }.first ?? (entries.count < keys.count ? hold : nil)
    }
    /// 有歌只等着 Wi-Fi。收藏时自动下的那些有自己的限制，设置里放开了流量也不走
    var isWaitingForWifi: Bool { isOnline && pending.contains { !$0.state.isFailed && hold(for: $0) == .wifiOnly } }
    private func allowsCellular(_ entry: Entry) -> Bool { entry.overCellular || settings.download.overCellular && !entry.wifiOnly }

    /// 在“文件”应用里看得到，方便拷出去
    nonisolated static let folderName = "Downloads"
    nonisolated static let folder = URL.documentsDirectory.appending(path: folderName, directoryHint: .isDirectory)
    private static let untaggedKey = "download.untagged"
    nonisolated private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "downloads")

    init(
        core: MusicCore, settings: AppSettings, cache: StreamCache, local: LocalLibrary,
        transfer: any DownloadTransport = DownloadTransfer(),
        pendingFile: URL = URL.applicationSupportDirectory.appending(path: "pending-downloads.json"),
        checkRoom: @escaping () -> Bool = { DownloadSettings.hasSpareRoom },
        encode: ((Song) -> String)? = nil, resolve: (@MainActor (Song, AudioQuality) async throws -> ResolvedStream)? = nil,
        approve: (@MainActor ([Song]) async throws -> [Song])? = nil
    ) {
        self.core = core
        self.settings = settings
        self.cache = cache
        self.local = local
        self.transfer = transfer
        self.pendingFile = pendingFile
        self.checkRoom = checkRoom
        self.encode = encode ?? { core.encodeSong(song: $0) }
        self.resolve = resolve ?? { try await core.resolveForDownload(song: $0, quality: $1) }
        asks = { approve != nil || core.mods.downloads.asks }
        self.approve = approve ?? { try await core.mods.downloads.allowed(wanted: $0) }
        untagged = Set(UserDefaults.standard.stringArray(forKey: Self.untaggedKey) ?? [])
        try? FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
        // 能重新下载的内容不占用户的 iCloud 备份
        var folder = Self.folder
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        transfer.onEvent = { [weak self] event in self?.handle(event) }
    }

    func state(of song: Song) -> State? { pending.first { $0.id == song.key }?.state }
    func isDownloaded(_ song: Song) -> Bool { downloadedKey(of: song) != nil }

    /// 下载记录里它的键。单 P 视频有带分 P 和不带的两种编号，认法和播放时找文件的一样
    private func downloadedKey(of song: Song) -> String? {
        if downloadedKeys.contains(song.key) { return song.key }
        guard song.platform == .bilibili, let same = videos[song.id]?.filter({ core.isSameVideo(one: $0, other: song) }), same.count == 1 else { return nil }
        return same[0].key
    }

    private func setDownloaded(_ songs: [Song]) {
        videos = Dictionary(grouping: songs.filter { $0.platform == .bilibili }, by: \.id)
        downloadedKeys = Set(songs.map(\.key))
    }

    /// 启动时调用：接回系统里还在跑的任务，再继续排队的
    func restore() async {
        await refresh()
        let jobs = await transfer.reconnect()
        let running = Set(jobs.map { $0.job.key })
        let saved = (try? Data(contentsOf: pendingFile)).flatMap { try? JSONDecoder().decode([SavedEntry].self, from: $0) } ?? []
        let added = Set(pending.map(\.id))
        pending = saved.compactMap { item -> Entry? in
            guard let song = core.decodeSong(text: item.song), !isDownloaded(song), !added.contains(song.key) else { return nil }
            // 要会员、没版权这类原因重启也不会变，留在列表里等用户自己重试
            let failure = item.failure.flatMap { name in ErrorKind.entries.first { $0.name == name } }
            let state: State = running.contains(song.key) ? .running(0) : failure.map { .failed($0) } ?? .waiting
            return Entry(song: song, encodedSong: item.song, state: state, wifiOnly: item.wifiOnly, sparesRoom: item.sparesRoom ?? false, overCellular: item.overCellular ?? false)
        } + pending
        let known = Set(pending.map(\.id))
        for (job, overCellular) in jobs where known.contains(job.key) {
            // 旧请求可能只限制了蜂窝网络，个人热点仍然能传
            guard let overCellular else {
                transfer.cancel(job.key, preservingProgress: false)
                update(job.key, .waiting)
                continue
            }
            active[job.key] = Attempt(id: job.attempt, overCellular: overCellular)
            // 名字已经定了，文件还没落地，别让后来的同名歌曲占了去
            names[job.key] = job.fileName
        }
        round = Round(total: pending.count(where: { !$0.state.isFailed }))
        isRestored = true
        save()
        cellularAllowanceChanged()
        tagLeftovers()
    }

    /// 存进文件的一条，只在重启后还有用的内容
    private struct SavedEntry: Codable {
        var song: String
        var wifiOnly: Bool
        /// 旧版本存的没有这两项
        var sparesRoom: Bool?
        var overCellular: Bool?
        var failure: String?
    }

    func refresh() async {
        guard let records = try? await core.downloads() else { return }
        // 下载不进备份，换手机恢复后只剩记录；清掉它们，歌就会照常在线播放
        guard let files = try? FileManager.default.contentsOfDirectory(atPath: Self.folder.path) else {
            return setDownloaded(records.map(\.song))
        }
        let present = Set(files)
        // 先更新再清记录：清的时候可能又下好了一首
        setDownloaded(records.filter { present.contains($0.fileName) }.map(\.song))
        for record in records where !present.contains(record.fileName) { try? await core.removeDownload(key: record.song.key) }
    }

    /// 应用自己决定下的收藏：不花流量，空间不宽裕时先等着
    func addAutomatically(_ songs: [Song]) {
        guard checkRoom() else { return }
        add(songs, wifiOnly: true, sparesRoom: true)
    }

    func add(_ songs: [Song], wifiOnly: Bool = false, sparesRoom: Bool = false) {
        var seen = Set(pending.map(\.id))
        let fresh = core.originals(songs: songs.filter { $0.canDownload && !isDownloaded($0) && seen.insert($0.key).inserted })
        if asks(), !fresh.isEmpty { Task { await ask(about: fresh, wifiOnly: wifiOnly, sparesRoom: sparesRoom) } } else { enqueue(fresh, wifiOnly: wifiOnly, sparesRoom: sparesRoom) }
        release(Set(songs.map(\.key)), wifiOnly: wifiOnly, sparesRoom: sparesRoom)
        save()
        startNext()
    }

    /// 已经排着的照这一次的要求放宽：用户自己要的，空间不宽裕也下。返回重新排队的有几首
    @discardableResult
    private func release(_ keys: Set<String>, wifiOnly: Bool, sparesRoom: Bool) -> Int {
        if !sparesRoom { for index in pending.indices where keys.contains(pending[index].id) { pending[index].sparesRoom = false } }
        return wifiOnly ? 0 : wake(keys)
    }

    /// 再点一次下载等于重试，返回重新排队的有几首
    @discardableResult
    private func wake(_ keys: Set<String>) -> Int {
        var count = 0
        for index in pending.indices where keys.contains(pending[index].id) {
            if pending[index].wifiOnly {
                pending[index].wifiOnly = false
                checkAllowance(pending[index], woken: true)
            }
            guard pending[index].state.isFailed else { continue }
            pending[index].state = .waiting
            renewed.remove(pending[index].id)
            count += 1
        }
        round.total += count
        return count
    }

    private func enqueue(_ songs: [Song], wifiOnly: Bool, sparesRoom: Bool) {
        pending += songs.map { Entry(song: $0, encodedSong: encode($0), state: .waiting, wifiOnly: wifiOnly, sparesRoom: sparesRoom) }
        round.total += songs.count
    }

    /// 有模组管下载时先问它，让下的才排进来，返回排进来几首。重试和接着下的不再问
    @discardableResult
    private func ask(about songs: [Song], wifiOnly: Bool, sparesRoom: Bool) async -> Int {
        let turn = clearances
        let allowed = (try? await approve(songs)) ?? songs
        // 等回答的工夫，用户可能已经全部取消，或者又点了一次
        guard turn == clearances else { return 0 }
        let known = Set(pending.map(\.id))
        let fresh = allowed.filter { !known.contains($0.key) && !isDownloaded($0) }
        // 自动下的那次可能先得到回答，已经排着了
        let woken = release(known.intersection(allowed.map(\.key)), wifiOnly: wifiOnly, sparesRoom: sparesRoom)
        enqueue(fresh, wifiOnly: wifiOnly, sparesRoom: sparesRoom)
        save()
        startNext()
        return fresh.count + woken
    }

    /// 模组请求、用户同意的下载，和用户自己点的一样，返回真的开始下几首
    func start(_ songs: [Song]) async -> Int {
        let wanted = core.originals(songs: songs.filter(\.canDownload))
        let failed = release(Set(wanted.map(\.key)), wifiOnly: false, sparesRoom: false)
        return await failed + ask(about: wanted, wifiOnly: false, sparesRoom: false)
    }

    /// 返回删掉几首。中间有一首删不掉时接着删后面的
    func delete(_ songs: [Song]) async -> Int {
        var count = 0
        for song in songs where isDownloaded(song) {
            if (try? await delete(song)) != nil { count += 1 }
        }
        return count
    }

    func cancel(_ keys: Set<String>) {
        for key in keys {
            transfer.cancel(key, preservingProgress: false)
            active[key] = nil
            names[key] = nil
        }
        round.total -= pending.count(where: { keys.contains($0.id) && !$0.state.isFailed })
        pending.removeAll { keys.contains($0.id) }
        save()
        startNext()
    }

    func clearFailed() { cancel(Set(pending.filter(\.state.isFailed).map(\.id))) }
    func cancelAll() {
        clearances += 1
        cancel(Set(pending.map(\.id)))
    }
    func retryFailed() { add(pending.filter(\.state.isFailed).map(\.song)) }

    /// 这一轮下到哪了，正在传的按比例算
    var progress: Double {
        guard round.total > 0 else { return 0 }
        let partial = pending.reduce(0.0) { if case .running(let fraction) = $1.state { $0 + fraction } else { $0 } }
        return min(1, (Double(round.done) + partial) / Double(round.total))
    }

    /// 本机上的音频文件：导入的本地歌曲或者已经下载好的
    func file(of song: Song) async -> URL? {
        let url: URL
        if !song.isRemote {
            guard let registered = try? await local.registeredFile(for: song) else { return nil }
            url = registered
        } else {
            guard let record = try? await core.downloadOf(song: song) else { return nil }
            url = Self.folder.appending(path: record.fileName)
        }
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    /// 一次查一批，没有文件的不在里面
    func files(of songs: [Song]) async -> [String: SongFileWriter.Target] {
        let records = ((try? await core.downloadsOf(songs: songs)) ?? [:]).mapValues(\.fileName)
        let paths = ((try? await local.registeredFiles(for: songs)) ?? [:]).mapValues(\.path)
        let root = local.root
        // 几千首逐个问文件系统，不能占着界面
        return await Task.detached(priority: .userInitiated) {
            var found: [String: SongFileWriter.Target] = [:]
            for song in songs {
                let url: URL
                if !song.isRemote {
                    guard let path = paths[song.key], !path.isEmpty else { continue }
                    url = root.appending(path: path)
                } else if let name = records[song.key] { url = Self.folder.appending(path: name) } else { continue }
                if FileManager.default.fileExists(atPath: url.path) { found[song.key] = .init(url: url, isDownload: song.isRemote) }
            }
            return found
        }.value
    }

    func delete(_ song: Song) async throws {
        let key = downloadedKey(of: song) ?? song.key
        let record = try await core.downloads().first { $0.song.key == key }
        if let record {
            try LocalScanner.remove(Self.folder.appending(path: record.fileName))
        }
        try await core.removeDownload(key: key)
        videos[song.id]?.removeAll { $0.key == key }
        downloadedKeys.remove(key)
        untagged.remove(key)
        if let cover = song.coverUrl, let left = try? await core.downloads(), !left.contains(where: { $0.song.coverUrl == cover }) { OfflineCovers.remove(cover) }
        // 腾出了空间，在等空间的可以接着下
        startNext()
    }

    // MARK: 网络

    func networkChanged(online: Bool, cellular: Bool) {
        isOnline = online
        isOnCellular = cellular
        // 因为断网失败的，网络回来了自己接着下
        if online {
            for index in pending.indices where pending[index].state == .failed(.offline) {
                pending[index].state = .waiting
                round.total += 1
            }
            tagLeftovers()
        }
        cellularAllowanceChanged()
    }

    /// 用户看着列表点了“用移动网络继续下载”，列表里排着的都放行。以后再加的还照设置里的来
    func continueOverCellular() {
        for index in pending.indices where !pending[index].overCellular && !pending[index].state.isFailed {
            pending[index].overCellular = true
            checkAllowance(pending[index], woken: true)
        }
        save()
        cellularAllowanceChanged()
    }

    /// 改了“允许用移动网络下载”。已经交给系统的任务改不了条件，只能收回来重新提交
    func cellularAllowanceChanged() {
        for key in active.keys {
            if let entry = pending.first(where: { $0.id == key }) { checkAllowance(entry) }
        }
        startNext()
    }

    private func checkAllowance(_ entry: Entry, woken: Bool = false) {
        let key = entry.id
        guard let submitted = active[key]?.overCellular else { return }
        let allowed = allowsCellular(entry)
        // 只是在设置里放开流量，先让 Wi-Fi 上的继续传。用户点过的要按手动下载重新提交
        let withdraw = allowed ? !submitted && (isOnCellular || woken) : submitted || isOnCellular
        guard withdraw else { return }
        transfer.cancel(key, preservingProgress: !allowed && !submitted)
        active[key] = nil
        names[key] = nil
        update(key, .waiting)
    }

    // MARK: 后台

    /// 应用被系统在后台唤起时调用：等结果都收好、后面的歌也提交出去，才能告诉系统处理完了
    func finishBackgroundEvents() async {
        hasDrained = false
        // 系统只给三十秒左右，等不到也要按时交代
        for _ in 0..<150 where !(isRestored && hasDrained) { try? await Task.sleep(for: .milliseconds(100)) }
        while let task = work.values.first { await task.value }
    }

    /// 收尾和换下一首都在这里跑，中途切到后台也能做完
    private func run(_ operation: @escaping () async -> Void) {
        if work.isEmpty {
            backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "downloads") { [weak self] in
                MainActor.assumeIsolated { self?.endBackgroundTask() }
            }
        }
        let id = UUID()
        work[id] = Task {
            await operation()
            work[id] = nil
            if work.isEmpty { endBackgroundTask() }
        }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }

    // MARK: -

    /// 改了同时下载的首数、允许了移动网络，或者可能腾出了空间
    func startNext() {
        endRoundIfDone()
        // 不能下的时候留在队里：地址几分钟到几小时就过期，先解析好也没有用
        guard isRestored, isOnline else { return }
        if pending.contains(where: \.sparesRoom) { hasRoom = checkRoom() }
        while active.count < settings.download.parallel, let entry = pending.first(where: { $0.state == .waiting && active[$0.id] == nil && hold(for: $0) == nil }) {
            let turn = UUID()
            active[entry.id] = Attempt(id: turn)
            update(entry.id, .running(0))
            run { await self.start(entry.song, turn) }
        }
    }

    private func endRoundIfDone() {
        guard !pending.contains(where: { !$0.state.isFailed }) else { return }
        round = Round()
        if !failures.isEmpty { onFailures?(failures) }
        failures = []
    }

    private func start(_ song: Song, _ turn: UUID) async {
        do {
            let quality = settings.download.followsPlayback ? settings.playback.wifi : settings.download.quality
            let stream = try await resolve(song, quality[song.platform])
            guard active[song.key]?.id == turn, let entry = pending.first(where: { $0.id == song.key }) else { return }
            guard let url = URL(string: stream.url) else { return fail(song.key, .badResponse) }
            let job = DownloadJob(
                key: song.key, song: entry.encodedSong,
                fileName: fileName(song, extension: stream.fileExtension),
                mimeType: stream.mimeType, quality: stream.quality?.name, isFromMod: ModMediaProtocol.handles(url), isReplaced: stream.replacement != nil, attempt: turn
            )
            // 听过一遍的歌已经完整在缓存里，直接拷贝，不再花流量
            if let cached = cache.completeFile(key: stream.cacheKey) {
                var job = job
                let isTaken = { name in self.names.contains { $0.key != song.key && $0.value == name } }
                let target = try Self.put(at: Self.folder.appending(path: job.fileName), isTaken: isTaken) { try FileManager.default.copyItem(at: cached, to: $0) }
                job.fileName = target.lastPathComponent
                await finished(job, bytes: Self.size(of: target))
                return
            }
            // 解析期间可能换了网络或改了设置，提交前按现在的条件决定
            if isOnCellular && !allowsCellular(entry) {
                names[song.key] = nil
                return requeue(song.key)
            }
            var request = URLRequest(url: url)
            for (name, value) in stream.headers { request.setValue(value, forHTTPHeaderField: name) }
            request.allowsCellularAccess = allowsCellular(entry)
            request.allowsExpensiveNetworkAccess = request.allowsCellularAccess
            active[song.key]?.overCellular = request.allowsCellularAccess
            transfer.start(request, job: job)
        } catch {
            guard active[song.key]?.id == turn else { return }
            fail(song.key, error.kind)
        }
    }

    /// 按用户定的写法起名，重名的在后面加序号
    private func fileName(_ song: Song, extension suffix: String) -> String {
        let clean = suffix.lowercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        let wanted = core.files.fileName(song: song, template: settings.download.nameTemplate, extension: clean.isEmpty ? "mp3" : clean)
        return reserve(wanted, for: song.key)
    }

    private func reserve(_ wanted: String, for key: String) -> String {
        names[key] = nil
        let taken = Set(names.values)
        var name = wanted, count = 1
        while taken.contains(name) || FileManager.default.fileExists(atPath: Self.folder.appending(path: name).path) {
            name = Self.numbered(wanted, count)
            count += 1
        }
        names[key] = name
        return name
    }

    nonisolated private static func numbered(_ name: String, _ count: Int) -> String {
        "\((name as NSString).deletingPathExtension) (\(count)).\((name as NSString).pathExtension)"
    }

    /// 起名以后用户可能从“文件”应用放进来一个同名的，那是他的文件，不能盖掉，自己往后排。
    /// 往后排时也不占别的下载定好的名字，不然取消时分不清那个文件是谁的，会留在那里。返回最后放在哪里
    nonisolated static func put(at wanted: URL, isTaken: (String) -> Bool, by place: (URL) throws -> Void) throws -> URL {
        var target = wanted, count = 1
        while true {
            do {
                try place(target)
                return target
            } catch CocoaError.fileWriteFileExists {
                repeat {
                    target = wanted.deletingLastPathComponent().appending(path: numbered(wanted.lastPathComponent, count))
                    count += 1
                } while isTaken(target.lastPathComponent)
            }
        }
    }

    /// 模组给的地址不一定写着是什么文件，收完以后按内容改正后缀，不然播放器和别的应用打不开
    private func corrected(_ job: DownloadJob) -> DownloadJob {
        let file = Self.folder.appending(path: job.fileName)
        guard job.isFromMod == true, let handle = try? FileHandle(forReadingFrom: file) else { return job }
        defer { try? handle.close() }
        guard let ending = (try? handle.read(upToCount: 16)).flatMap(audioExtension(startingWith:)), ending != file.pathExtension else { return job }
        var job = job
        job.fileName = reserve(file.deletingPathExtension().appendingPathExtension(ending).lastPathComponent, for: job.key)
        do { try FileManager.default.moveItem(at: file, to: Self.folder.appending(path: job.fileName)) } catch { job.fileName = file.lastPathComponent }
        return job
    }

    private static func size(of url: URL) -> Int64 {
        Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
    }

    func handle(_ event: DownloadTransfer.Event) {
        guard let job = event.job else { return hasDrained = true }
        guard isCurrent(job) else {
            if case .finished = event { run { await self.discard(job) } }
            return
        }
        switch event {
        case .progress(_, let fraction): update(job.key, .running(fraction))
        case .finished(_, let bytes):
            // 清单还没读进来时先占住，免得读完以后又去下一遍
            active[job.key] = Attempt(id: job.attempt)
            run { await self.finished(job, bytes: bytes) }
        case .failed(_, let kind): fail(job.key, kind)
        case .refused:
            guard renewed.insert(job.key).inserted else { return fail(job.key, .unavailable) }
            // 等 Wi‑Fi 等得太久，地址过期了，换一个再来
            requeue(job.key)
        case .interrupted: requeue(job.key)
        case .drained: break
        }
    }

    private func requeue(_ key: String) {
        active[key] = nil
        update(key, .waiting)
        startNext()
    }

    /// 消息从系统线程送过来要一会儿，这期间用户可能已经取消，甚至又重新下载了。
    /// 清单读进来之前到的是上次启动留下的，都算数。没有编号的旧任务不能认领重新提交的下载
    private func isCurrent(_ job: DownloadJob) -> Bool {
        guard isRestored else { return true }
        guard let turn = active[job.key] else { return false }
        return job.attempt == turn.id
    }

    /// 取消得晚了一步，文件已经放好，把它收拾掉。名字可能已经分给了别的下载，那就不能碰
    private func discard(_ job: DownloadJob) async {
        let record = try? await core.downloads().first { $0.song.key == job.key }
        if names.values.contains(job.fileName) { return }
        // 记录里就是这个文件，但这次下载已经不算数了
        if record?.fileName == job.fileName {
            guard !downloadedKeys.contains(job.key) else { return }
            try? await core.removeDownload(key: job.key)
        }
        try? FileManager.default.removeItem(at: Self.folder.appending(path: job.fileName))
    }

    private func finished(_ given: DownloadJob, bytes: Int64) async {
        guard isCurrent(given) else { return await discard(given) }
        let job = corrected(given)
        /// 没有记录的文件列表里看不到，留着就再也删不掉了
        func discardFile() { try? FileManager.default.removeItem(at: Self.folder.appending(path: job.fileName)) }
        if job.isReplaced == true { RecordingID.markReplaced(Self.folder.appending(path: job.fileName)) }
        guard let song = core.decodeSong(text: job.song), bytes > 0 else {
            discardFile()
            return fail(job.key, .badResponse)
        }
        do {
            try await core.saveDownload(record: DownloadRecord(
                song: song, fileName: job.fileName, sizeBytes: bytes, mimeType: job.mimeType, quality: job.quality
            ))
        } catch {
            guard isCurrent(job) else { return await discard(job) }
            discardFile()
            return fail(job.key, error.kind)
        }
        // 存记录的工夫也可能取消
        guard isCurrent(job) else { return await discard(job) }
        active[job.key] = nil
        names[job.key] = nil
        renewed.remove(job.key)
        Self.log.notice("saved \(bytes) bytes, \(job.quality ?? "-", privacy: .public)")
        if song.platform == .bilibili { videos[song.id] = (videos[song.id] ?? []).filter { $0.key != song.key } + [song] }
        downloadedKeys.insert(job.key)
        untagged.insert(job.key)
        core.mods.downloads.finished(song: song)
        if pending.contains(where: { $0.id == job.key }) { round.done += 1 }
        pending.removeAll { $0.id == job.key }
        save()
        run { await self.finishTouches(song, fileName: job.fileName) }
        startNext()
    }

    // MARK: 标签和封面

    /// 已经能播了，再把歌名、歌词和封面写进文件；断网或者被系统打断的，下次接着写
    private func finishTouches(_ song: Song, fileName: String) async {
        guard isOnline else { return }
        let cover = await OfflineCovers.store(song.coverUrl)
        if settings.download.writesTags {
            // 模组可以修正写进文件里的歌名和歌手
            let written = (try? await core.mods.downloads.tagged(song: song)) ?? song
            guard let tags = try? await core.files.tags(song: written), downloadedKeys.contains(song.key) else { return }
            let fields = tags.map { AudioTags.Field(name: $0.name, value: $0.value) }
            let url = Self.folder.appending(path: fileName)
            do {
                if let bytes = try await Self.tag(url, fields, cover) {
                    try? await core.setDownloadSize(song: song, bytes: bytes)
                    resizes += 1
                }
            } catch AudioTags.Problem.damaged {
                Self.log.error("could not write tags: the file is not readable")
            } catch {
                // 多半是空间不够，下次再写
                return Self.log.error("could not write tags: \(String(describing: error), privacy: .public)")
            }
        }
        untagged.remove(song.key)
    }

    /// 返回写完后的大小，这种文件装不下标签时为空
    @concurrent
    nonisolated private static func tag(_ url: URL, _ fields: [AudioTags.Field], _ cover: Data?) async throws -> Int64? {
        guard try AudioTags.write(fields, cover: cover, to: url) else { return nil }
        return Int64(try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
    }

    private func tagLeftovers() {
        guard isRestored, isOnline, !untagged.isEmpty else { return }
        run {
            guard let records = try? await self.core.downloads() else { return }
            self.untagged.formIntersection(records.map(\.song.key))
            for record in records where self.untagged.contains(record.song.key) { await self.finishTouches(record.song, fileName: record.fileName) }
        }
    }

    private func fail(_ key: String, _ kind: ErrorKind) {
        Self.log.error("download failed: \(kind.name, privacy: .public)")
        active[key] = nil
        names[key] = nil
        if let song = pending.first(where: { $0.id == key })?.song {
            failures.append((song, kind))
            round.total -= 1
        }
        update(key, .failed(kind))
        save()
        startNext()
    }

    private func update(_ key: String, _ state: State) {
        guard let index = pending.firstIndex(where: { $0.id == key }), pending[index].state != state else { return }
        pending[index].state = state
    }

    private func save() {
        guard isRestored else { return }
        let entries = pending.map { entry in
            var failure: String?
            if case .failed(let kind) = entry.state, ![.offline, .timeout, .rateLimited, .unknown].contains(kind) { failure = kind.name }
            return SavedEntry(song: entry.encodedSong, wifiOnly: entry.wifiOnly, sparesRoom: entry.sparesRoom ? true : nil, overCellular: entry.overCellular, failure: failure)
        }
        try? JSONEncoder().encode(entries).write(to: pendingFile, options: .atomic)
    }
}

extension DownloadManager.State {
    var isFailed: Bool { if case .failed = self { true } else { false } }
}

/// 随任务一起交给系统保存，应用重启后靠它认领结果
nonisolated struct DownloadJob: Codable, Sendable {
    var key: String
    var song: String
    var fileName: String
    var mimeType: String?
    var quality: String?
    var isFromMod: Bool?
    /// 换了来源，不是这首歌自己的录音
    var isReplaced: Bool?
    /// 哪一次下载，同一首歌取消了再下就是另一次。旧版本交给系统的没有
    var attempt: UUID?
}

@MainActor
protocol DownloadTransport: AnyObject {
    var onEvent: ((DownloadTransfer.Event) -> Void)? { get set }
    func start(_ request: URLRequest, job: DownloadJob)
    func cancel(_ key: String, preservingProgress: Bool)
    /// 旧请求的两种流量权限不一致时返回 nil，需要重新提交
    func reconnect() async -> [(job: DownloadJob, overCellular: Bool?)]
}

/// 后台会话的回调在系统线程上，搬完文件再回主线程通知
nonisolated final class DownloadTransfer: NSObject, URLSessionDownloadDelegate, DownloadTransport, @unchecked Sendable {
    enum Event: Sendable {
        case progress(DownloadJob, Double)
        case finished(DownloadJob, Int64)
        case failed(DownloadJob, ErrorKind)
        /// 服务器不认这个地址了
        case refused(DownloadJob)
        /// 应用被挂起，自己收的那种断在了半路
        case interrupted(DownloadJob)
        /// 应用不在时攒下的结果都已经送完
        case drained

        var job: DownloadJob? {
            switch self {
            case .progress(let job, _), .finished(let job, _), .failed(let job, _), .refused(let job), .interrupted(let job): job
            case .drained: nil
            }
        }
    }

    static let identifier = "moe.ouom.neriplayer.downloads"

    @MainActor var onEvent: ((Event) -> Void)?
    private var session: URLSession!
    /// 模组给的地址要由应用自己核对，交不出去，只在应用醒着时收
    private var own: URLSession!
    private let lock = NSLock()
    private var lastFraction: [ObjectIdentifier: Double] = [:]
    private(set) var tasks: [String: URLSessionTask] = [:]
    private var suspended: Set<ObjectIdentifier> = []
    /// 取消了，但系统还没说结束的。已经收完的那种也不能再放进下载文件夹
    private var withdrawn: Set<ObjectIdentifier> = []
    private var partials: [String: Partial] = [:]

    nonisolated struct Partial: Sendable {
        let id = UUID()
        let request: URLRequest
        var data: Data?

        // 断点带着原请求，换了地址、请求头或流量权限就不能再用
        func data(for next: URLRequest) -> Data? {
            guard request.url == next.url, (request.allHTTPHeaderFields ?? [:]) == (next.allHTTPHeaderFields ?? [:]),
                  request.allowsCellularAccess == next.allowsCellularAccess,
                  request.allowsExpensiveNetworkAccess == next.allowsExpensiveNetworkAccess else { return nil }
            return data
        }
    }

    init(configuration: URLSessionConfiguration = .background(withIdentifier: DownloadTransfer.identifier), delegateQueue: OperationQueue? = nil) {
        super.init()
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.proxyConfigurations = NetworkRoute.proxies
        NetworkRoute.prepare(configuration)
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.httpMaximumConnectionsPerHost = DownloadSettings.parallelLimit
        session = URLSession(configuration: configuration, delegate: self, delegateQueue: delegateQueue)
        let awake = URLSessionConfiguration.ephemeral
        awake.httpShouldSetCookies = false
        awake.httpCookieStorage = nil
        ModMediaProtocol.prepare(awake)
        own = URLSession(configuration: awake, delegate: self, delegateQueue: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(wentToBackground), name: UIApplication.didEnterBackgroundNotification, object: nil)
    }

    @objc private func wentToBackground() {
        own.getAllTasks { tasks in self.lock.withLock { self.suspended.formUnion(tasks.map { ObjectIdentifier($0) }) } }
    }

    func start(_ request: URLRequest, job: DownloadJob) {
        let partial = lock.withLock { partials.removeValue(forKey: job.key) }
        let task: URLSessionDownloadTask
        if job.isFromMod == true { task = own.downloadTask(with: request) }
        else if let data = partial?.data(for: request) { task = session.downloadTask(withResumeData: data) }
        else { task = session.downloadTask(with: request) }
        task.taskDescription = (try? JSONEncoder().encode(job)).map { String(decoding: $0, as: UTF8.self) }
        lock.withLock { tasks[job.key] = task }
        task.resume()
    }

    func cancel(_ key: String, preservingProgress: Bool) {
        let task = lock.withLock {
            partials[key] = nil
            let task = tasks.removeValue(forKey: key)
            if let task { withdrawn.insert(ObjectIdentifier(task)) }
            return task
        }
        guard preservingProgress, let download = task as? URLSessionDownloadTask, Self.job(download)?.isFromMod != true,
              let request = download.originalRequest else {
            task?.cancel()
            return
        }
        let partial = Partial(request: request)
        lock.withLock { partials[key] = partial }
        download.cancel { data in
            self.lock.withLock {
                // 取消或重新提交后才回来的断点不能留给下一次
                guard self.partials[key]?.id == partial.id else { return }
                if let data { self.partials[key]?.data = data } else { self.partials[key] = nil }
            }
        }
    }

    /// 系统里还在跑的任务
    func reconnect() async -> [(job: DownloadJob, overCellular: Bool?)] {
        let running = await session.allTasks.compactMap { task in Self.job(task).map { ($0, task) } }
        lock.withLock { for (job, task) in running where tasks[job.key] == nil { tasks[job.key] = task } }
        return running.map { job, task in
            guard let request = task.originalRequest, request.allowsCellularAccess == request.allowsExpensiveNetworkAccess else { return (job, nil) }
            return (job, request.allowsCellularAccess)
        }
    }

    private static func job(_ task: URLSessionTask) -> DownloadJob? {
        task.taskDescription.flatMap { try? JSONDecoder().decode(DownloadJob.self, from: Data($0.utf8)) }
    }

    private func send(_ event: Event) {
        DispatchQueue.main.async { self.onEvent?(event) }
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard var job = Self.job(downloadTask), !lock.withLock({ withdrawn.contains(ObjectIdentifier(downloadTask)) }) else { return }
        let status = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            return send([401, 403, 404, 410].contains(status) ? .refused(job) : .failed(job, .badResponse))
        }
        // 公共 Wi‑Fi 的登录页也会返回 200，别把网页存成歌
        guard isMedia(mimeType: downloadTask.response?.mimeType) else { return send(.failed(job, .badResponse)) }
        guard isWhole(location, downloadTask.response) else { return send(.failed(job, .badResponse)) }
        // 临时文件在这个回调返回后就会被删，必须当场搬走
        let folder = DownloadManager.folder
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            guard let target = try place(location, at: folder.appending(path: job.fileName), for: ObjectIdentifier(downloadTask)) else { return }
            job.fileName = target.lastPathComponent
            Mp4Header.repair(target)
            let bytes = Int64((try target.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
            send(.finished(job, bytes))
        } catch { send(.failed(job, .storage)) }
    }

    /// 只发来一段时，断点续传会自己拼好；拼完还是没有写明的那么长，就是缺了。没写明有多长的说不准，也不能当成整首
    private func isWhole(_ file: URL, _ response: URLResponse?) -> Bool {
        guard let response = response as? HTTPURLResponse, response.statusCode == 206 else { return true }
        guard let total = response.value(forHTTPHeaderField: "Content-Range")?.split(separator: "/").last.flatMap({ Int($0) }) else { return false }
        return (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) == total
    }

    /// 核对有没有撤回和搬文件必须在同一把锁里：撤回一完成，这个名字就可能分给别的歌，晚到的结果不能再碰它。
    /// 同一个磁盘上只是改名，不会让主线程的取消等很久。返回最后放在哪里，为空表示已经撤回
    func place(_ file: URL, at target: URL, for task: ObjectIdentifier) throws -> URL? {
        try lock.withLock {
            guard !withdrawn.contains(task) else { return nil }
            let isTaken = { name in self.tasks.values.contains { ObjectIdentifier($0) != task && Self.job($0)?.fileName == name } }
            return try DownloadManager.put(at: target, isTaken: isTaken) { try FileManager.default.moveItem(at: file, to: $0) }
        }
    }

    func urlSession(
        _ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData written: Int64,
        totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64
    ) {
        TrafficMeter.shared.add(written, .download)
        guard totalBytesExpectedToWrite > 0, let job = Self.job(downloadTask) else { return }
        let fraction = Double(totalBytesWritten) / Double(totalBytesExpectedToWrite)
        let shouldSend = lock.withLock {
            // 界面上看不出 2% 以内的差别
            guard fraction - (lastFraction[ObjectIdentifier(downloadTask)] ?? -1) >= 0.02 else { return false }
            lastFraction[ObjectIdentifier(downloadTask)] = fraction
            return true
        }
        if shouldSend { send(.progress(job, fraction)) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        let job = Self.job(task)
        let wasSuspended = lock.withLock {
            lastFraction[ObjectIdentifier(task)] = nil
            withdrawn.remove(ObjectIdentifier(task))
            if let key = job?.key, tasks[key] === task { tasks[key] = nil }
            return suspended.remove(ObjectIdentifier(task)) != nil
        }
        guard let error, let job else { return }
        let code = (error as? URLError)?.code
        guard code != .cancelled else { return }
        send(wasSuspended ? .interrupted(job) : .failed(job, code == .timedOut ? .timeout : .offline))
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        send(.drained)
    }
}
