import NeriCore
import Observation
import UIKit
import os

/// 提前替歌曲做好几件事：情绪和高潮、逐字歌词、空间音频。只留下结论，听过的声音用完即删
@Observable
final class SongPreparer {
    /// 暂时做不了，条件好了自己接着做
    enum Hold: Equatable { case heat, power, karaoke, network, foreground }

    struct Progress: Equatable {
        var total = 0
        var finished = 0
        var failed = 0
        var isRunning = false
        var title: String?
        var hold: Hold?

        var isEmpty: Bool { total == 0 }
        var isDone: Bool { total > 0 && finished == total }
    }

    private struct Paused: Error { var reason: Hold }

    /// 每天自动做这么多首：不会一晚上取走太多流量，也不会让平台觉得异常
    private static let dailyLimit = 100
    private static let automaticLimit = 8_000
    nonisolated private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "prepare")
    private static let folder = URL.applicationSupportDirectory.appending(path: "song-prepare", directoryHint: .isDirectory)

    private(set) var progress = Progress()
    /// 自动算好了多少首
    private(set) var automaticCount = 0
    /// 用户排的歌里，刚做完的那首各花了多久
    private(set) var lastTimes: PrepareTimes?

    @ObservationIgnored private unowned let app: AppModel
    @ObservationIgnored private let network: StreamNetwork
    @ObservationIgnored private var queue: PrepareQueue
    @ObservationIgnored private var log: PrepareLog
    @ObservationIgnored private var task: Task<Void, Never>?
    /// 暂停以后上一首还在收尾时又点了继续
    @ObservationIgnored private var resumesLater = false
    @ObservationIgnored private var analyst: SpatialAnalystRoom
    /// 算着这一首时，先去取的下一首
    @ObservationIgnored private var ahead: (key: String, audio: SongAudio)?

    init(app: AppModel) {
        self.app = app
        network = StreamNetwork(queue: app.cache.queue, isWifiOnly: true)
        queue = PrepareQueue(folder: Self.folder)
        log = PrepareLog(file: Self.folder.appending(path: "automatic.json"))
        analyst = SpatialAnalystRoom()
        automaticCount = log.prepared
        publish()
    }

    // MARK: 能做什么

    /// 模型还没下载的先不能选
    func isAvailable(_ item: PrepareItem) -> Bool {
        switch item {
        case .mood: true
        case .lyrics: app.aligner.installer.isInstalled
        case .spatial: app.spatial.installer.isInstalled
        }
    }

    // MARK: 用户自己排的

    /// 返回排上了多少，还有多少因为名单满了没排上
    @discardableResult
    func start(_ songs: [Song], items: Set<PrepareItem>) -> (added: Int, refused: Int) {
        let items = PrepareItem.allCases.filter { items.contains($0) && isAvailable($0) }
        var seen: Set<String> = []
        let wanted = songs.filter { !$0.isStation && seen.insert($0.key).inserted }
        guard !items.isEmpty, !wanted.isEmpty else { return (0, 0) }
        let added = queue.add(wanted.prefix(PrepareQueue.limit).map { .init(song: app.core.encodeSong(song: $0), key: $0.key, items: items) })
        resume()
        return (added, wanted.count - added)
    }

    func resume() {
        guard !queue.isDone, task == nil else {
            resumesLater = task?.isCancelled == true && !queue.isDone
            return publish()
        }
        resumesLater = false
        task = Task {
            await run()
            task = nil
            if resumesLater { resume() } else { publish() }
        }
    }

    /// 停下来，没做的还留着
    func pause() {
        resumesLater = false
        task?.cancel()
        publish()
    }

    /// 不做了，已经算好的不受影响
    func clear() {
        resumesLater = false
        task?.cancel()
        queue.clear()
        lastTimes = nil
        publish()
    }

    private func run() async {
        defer { dropAhead() }
        while !Task.isCancelled {
            if canDownload { queue.retryDeferred() }
            guard let next = queue.next else {
                guard queue.waiting > 0 else { break }
                publish(hold: .network)
                guard await nap() else { return }
                continue
            }
            if let hold = hold(for: Set(next.items)) {
                publish(hold: hold)
                guard await nap() else { return }
                continue
            }
            guard let song = app.core.decodeSong(text: next.song) else {
                queue.finish(.failed)
                continue
            }
            publish(title: song.title)
            let audio = takeAhead(next.key) ?? sound(of: song)
            defer { audio.close() }
            fetchAhead()
            guard let (outcome, times) = await prepare(song, items: Set(next.items), audio, isUrgent: true) else { continue }
            guard !Task.isCancelled, queue.next == next else { continue }
            // 以前都算过的一下子就完了，没什么好说的
            if !times.items.isEmpty { lastTimes = times }
            queue.finish(outcome)
        }
        if queue.isDone { analyst.rest() }
    }

    /// 网络和芯片各忙各的：这一首在算，下一首已经在下载
    private func fetchAhead() {
        guard ahead == nil, canDownload, let next = queue.following, let song = app.core.decodeSong(text: next.song) else { return }
        let audio = sound(of: song), items = Set(next.items)
        ahead = (next.key, audio)
        Task { if await needsSound(song, items, audio) { _ = try? await audio.get() } }
    }

    private func takeAhead(_ key: String) -> SongAudio? {
        guard ahead?.key == key else {
            dropAhead()
            return nil
        }
        defer { ahead = nil }
        return ahead?.audio
    }

    private func dropAhead() {
        ahead?.audio.close()
        ahead = nil
    }

    /// 都算过的歌不用下载。只差歌词的要先看歌词才知道，留到轮到它时再说
    private func needsSound(_ song: Song, _ items: Set<PrepareItem>, _ audio: SongAudio) async -> Bool {
        if items.contains(.spatial), let recording = await audio.recording(), !app.spatial.store.contains(recording) { return true }
        guard items.contains(.mood) else { return false }
        return (try? await app.core.insights.needsAnalysis(song: song, durationMs: song.durationMs))?.boolValue ?? true
    }

    private func nap() async -> Bool { (try? await Task.sleep(for: .seconds(5))) != nil }

    private func publish(title: String? = nil, hold: Hold? = nil) {
        progress = Progress(
            total: queue.total, finished: queue.finished, failed: queue.failed, isRunning: resumesLater || task?.isCancelled == false, title: title, hold: hold
        )
    }

    // MARK: 条件

    private var canDownload: Bool { app.wifi != nil }

    private func hold(for items: Set<PrepareItem>) -> Hold? {
        let process = ProcessInfo.processInfo
        if process.thermalState.rawValue >= ProcessInfo.ThermalState.serious.rawValue { return .heat }
        if process.isLowPowerModeEnabled { return .power }
        guard items.contains(.spatial), let chip = app.spatial.installer.model?.files.chip else { return nil }
        // 两边抢同一块芯片时，正在唱的那首要先保证
        if app.vocals.isOn, app.vocals.installer.model?.files.chip == chip { return .karaoke }
        // 用显卡算的设备，系统不让在后台算
        return chip == .graphics && UIApplication.shared.applicationState == .background ? .foreground : nil
    }

    // MARK: 一首歌

    private func sound(of song: Song) -> SongAudio {
        SongAudio(song: song, core: app.core, cache: app.cache, network: network, downloads: app.downloads) { [weak self] in self?.canDownload == true } wifi: { [app] in app.wifi }
    }

    /// 几项一起做：歌词和情绪用处理器，人声分离用另外的芯片。中途条件变了返回空，这首下次重来
    private func prepare(_ song: Song, items: Set<PrepareItem>, _ audio: SongAudio, isUrgent: Bool) async -> (PrepareOutcome, PrepareTimes)? {
        let whole = Stopwatch()
        guard let recording = await audio.recording() else { return (.failed, PrepareTimes()) }
        guard hold(for: items) == nil, !Task.isCancelled else { return nil }
        return await withTaskGroup { group in
            for item in PrepareItem.allCases where items.contains(item) {
                group.addTask { await self.prepare(item, song, recording, audio, isUrgent: isUrgent) }
            }
            var outcome = PrepareOutcome.ready, times = PrepareTimes()
            for await part in group {
                guard let part else {
                    group.cancelAll()
                    return nil
                }
                // 没有 Wi-Fi 的要重来，比做不了的先算
                if part.outcome == .needsNetwork || outcome == .ready { outcome = part.outcome }
                times.items[part.item] = part.time
            }
            (times.total, times.download) = (whole.elapsed, audio.downloadTime)
            return (outcome, times)
        }
    }

    private struct Part: Sendable {
        var item: PrepareItem
        var outcome: PrepareOutcome
        /// 不用算的是空的
        var time: Duration?
    }

    private func prepare(_ item: PrepareItem, _ song: Song, _ recording: String, _ audio: SongAudio, isUrgent: Bool) async -> Part? {
        let watch = Stopwatch()
        var hasListened = false
        let listen = {
            hasListened = true
            return try await watch.waiting { try await audio.get() }
        }
        var outcome = PrepareOutcome.ready
        do {
            switch item {
            case .mood: try await findMood(song, listen)
            case .lyrics: try await timeLyrics(song, recording, listen)
            case .spatial: try await spread(recording, isUrgent: isUrgent, listen)
            }
        } catch is Paused { return nil } catch SongAudio.Trouble.metered { outcome = .needsNetwork } catch {
            if error.isCancellation || Task.isCancelled { return nil }
            Self.log.error("\(item.rawValue, privacy: .public) failed: \(errorTrail(error), privacy: .public)")
            outcome = .failed
        }
        return Part(item: item, outcome: outcome, time: hasListened && outcome == .ready ? watch.elapsed : nil)
    }

    private typealias Listen = () async throws -> (source: SongSource, seconds: Double)

    private func findMood(_ song: Song, _ listen: Listen) async throws {
        // 平台给的时长可能差一点，拿到声音以后再按实际的核对一次
        guard try await app.core.insights.needsAnalysis(song: song, durationMs: song.durationMs).boolValue || song.durationMs == 0 else { return }
        let (source, seconds) = try await listen(), durationMs = Int64(seconds * 1000)
        guard case .file(let file, _) = source, try await app.core.insights.needsAnalysis(song: song, durationMs: durationMs).boolValue else { return }
        let analysis = try await InsightRunner.listen(to: file)
        _ = try await app.core.insights.finish(song: song, durationMs: durationMs, analysis: analysis, embeddedLyrics: await app.local.lyrics(for: song))
    }

    private func timeLyrics(_ song: Song, _ recording: String, _ listen: Listen) async throws {
        let core = app.core
        // 和播放时显示的是同一份歌词，不然算出来的用不上
        let lyrics = try await SongAudio.reading(over: { [app] in app.wifi }) {
            let found = try await app.local.withLyrics(of: song) { $0.lines.isEmpty && !$0.isEdited } load: { try await core.lyrics.load(song: song, embedded: $0) }
            // 当时没读到的，以后还要再试，不能当成没有歌词
            if found.lines.isEmpty, try await core.lyrics.isUnanswered(song: song).boolValue { throw SongAudio.Trouble.unreachable }
            return found
        }
        try await app.aligner.prepare(song, lyrics: lyrics, recording: recording, audio: listen)
    }

    private func spread(_ recording: String, isUrgent: Bool, _ listen: Listen) async throws {
        let store = app.spatial.store
        guard !store.contains(recording), let model = app.spatial.installer.model else { return }
        let (source, seconds) = try await listen()
        // 半小时以上的不是歌，也放不进一份摆法里
        guard seconds < 30 * 60 else { return }
        let gate = PauseGate { [weak self] in self?.hold(for: [.spatial]) }
        defer { gate.close() }
        do {
            guard let result = try await analyst.analyze(source, seconds: seconds, model: model, isUrgent: isUrgent, gate: gate) else { return }
            try store.write(recording, result)
            app.spatial.placed(recording)
        } catch PauseGate.Closed.closed {
            // 等的时候不占着模型的内存，开卡拉 OK 时尤其要让出来
            analyst.rest()
            throw Paused(reason: hold(for: [.spatial]) ?? .heat)
        }
    }

    // MARK: 自动

    /// 充电并连着 Wi-Fi 时从最可能听到的歌开始，一次做一点。全部看完返回真
    func runAutomatically() async -> Bool {
        guard app.settings.preparing.isAutomatic else { return true }
        let wanted = await automaticItems()
        guard !wanted.isEmpty else { return true }
        let today = PrepareLog.today()
        var seen: Set<String> = []
        for song in await candidates() where !song.isStation && seen.insert(song.key).inserted {
            guard seen.count <= Self.automaticLimit, log.handled(on: today) < Self.dailyLimit else { return true }
            let missing = log.missing(song.key, wanted: wanted, today: today)
            if missing.isEmpty { continue }
            // 用户自己排的先做
            guard !Task.isCancelled, task == nil, canDownload, hold(for: missing) == nil else { return false }
            let audio = sound(of: song)
            defer { audio.close() }
            guard let (outcome, _) = await prepare(song, items: missing, audio, isUrgent: false), outcome != .needsNetwork else { return false }
            log.remember(song.key, items: wanted.filter { missing.contains($0.key) }, today: today, failed: outcome == .failed)
            automaticCount = log.prepared
        }
        analyst.rest()
        return true
    }

    /// 这一项的结果都删掉了，以后要重新做
    func forget(_ item: PrepareItem) { log.forget(item) }

    /// 用户开着的功能才算，否则算了也看不到
    private func automaticItems() async -> [PrepareItem: String] {
        var items: [PrepareItem: String] = [:]
        if app.settings.insight.isOn { items[.mood] = "1" }
        // 存满了再做，会把听过的挤掉
        if app.settings.lyrics.alignsWords, let model = app.aligner.installer.model, (try? await app.core.wordTimings.hasRoom())?.boolValue ?? true { items[.lyrics] = model.revision }
        // 开着卡拉 OK，或者模型只能亮着屏幕算时，先做别的几项，这一项留到以后
        if app.settings.preparing.spreadsSound, isAvailable(.spatial), app.spatial.store.hasRoom, hold(for: [.spatial]).map({ $0 == .heat || $0 == .power }) ?? true { items[.spatial] = SpatialStore.version }
        return items
    }

    /// 最近听过的、收藏的，然后是别的歌单
    private func candidates() async -> [Song] {
        var songs = ((try? await app.core.recentlyPlayed(limit: 500)) ?? []).map(\.song)
        songs += (try? await app.core.playlistSongs(id: LocalPlaylist.favoritesId)) ?? []
        for playlist in app.playlists where playlist.id != LocalPlaylist.favoritesId && songs.count < Self.automaticLimit {
            songs += (try? await app.core.playlistSongs(id: playlist.id)) ?? []
        }
        return songs
    }
}

/// 后台算的时候隔一会儿看一眼还能不能接着算
nonisolated final class PauseGate: Sendable {
    enum Closed: Error { case closed }

    private let isOpen = OSAllocatedUnfairLock(initialState: true)
    private let watch = OSAllocatedUnfairLock<Task<Void, Never>?>(initialState: nil)

    init(_ hold: @escaping @MainActor @Sendable () -> SongPreparer.Hold?) {
        let isOpen = isOpen
        let task = Task { @MainActor in
            while !Task.isCancelled {
                if hold() != nil { return isOpen.withLock { $0 = false } }
                try? await Task.sleep(for: .seconds(1))
            }
        }
        watch.withLock { $0 = task }
    }

    func check() throws { if !isOpen.withLock({ $0 }) { throw Closed.closed } }
    func close() { watch.withLock { $0?.cancel() } }
}

/// 分离用的模型几十兆，一批歌共用一份，做完就放掉
nonisolated final class SpatialAnalystRoom: @unchecked Sendable {
    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.spatial.analysis", qos: .utility)
    // 只在 queue 上用
    private var known: (revision: String, analyst: SpatialAnalyst)?

    /// `isUrgent` 是用户自己点的，正等着用。自动做的不急，省着电慢慢来
    func analyze(_ source: SongSource, seconds: Double, model: VoiceFinder.Model, isUrgent: Bool, gate: PauseGate) async throws -> SpatialStore.Result? {
        let isCancelled = OSAllocatedUnfairLock(initialState: false)
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                queue.async(qos: isUrgent ? .userInitiated : .utility, flags: .enforceQoS) { [self] in
                    continuation.resume(with: Result {
                        let analyst = if let known, known.revision == model.files.revision { known.analyst } else { try SpatialAnalyst(model: model) }
                        known = (model.files.revision, analyst)
                        return try analyst.analyze(source, seconds: seconds) {
                            if isCancelled.withLock({ $0 }) { throw CancellationError() }
                            try gate.check()
                        }
                    })
                }
            }
        } onCancel: { isCancelled.withLock { $0 = true } }
    }

    func rest() { queue.async { self.known = nil } }
}
