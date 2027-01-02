import NeriCore
import Observation
import UIKit
import os

/// 提前替歌曲做好几件事：情绪和高潮、逐字歌词、空间音频。只留下结论，听过的声音用完即删
@Observable
final class SongPreparer {
    /// 暂时做不了，条件好了自己接着做
    enum Hold: Equatable { case heat, power, network, model }
    private struct ModelMissing: Error {}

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

    nonisolated private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "prepare")
    private static let previewed = 3
    private static let folder = URL.applicationSupportDirectory.appending(path: "song-prepare", directoryHint: .isDirectory)

    private(set) var progress = Progress()
    /// 接下来几首的歌名
    private(set) var upcoming: [String] = []
    /// 充电时自己在做的那首
    private(set) var automaticTitle: String?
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
    /// 算着这一首时，先去取的下一首
    @ObservationIgnored private var ahead: (key: String, audio: SongAudio)?
    @ObservationIgnored private let errand: ModelErrand
    /// 还在用的，按歌记。边放边算和预处理同时要一首歌时用同一份，不取两遍
    @ObservationIgnored private let sounds = NSMapTable<NSString, SongAudio>.strongToWeakObjects()
    /// 只差空间音频的模型的那几首
    @ObservationIgnored private var lacking: Set<String> = []

    init(app: AppModel) {
        self.app = app
        // 没开空间音频的，只是替预处理下载，不用移动网络
        errand = ModelErrand(app.spatial.installer, wakeup: app.wakeup) { [unowned app] in app.wifi != nil || app.settings.preparing.spreadsSound }
        network = StreamNetwork(queue: app.cache.queue, isWifiOnly: true)
        queue = PrepareQueue(folder: Self.folder)
        log = PrepareLog(file: Self.folder.appending(path: "automatic.json")) { SpatialStore().holds($0) }
        automaticCount = log.prepared
        publish()
    }

    // MARK: 能做什么

    /// 模型还没下载的先不能选
    func isAvailable(_ item: PrepareItem) -> Bool {
        switch item {
        case .mood, .spatial: true
        case .lyrics: app.aligner.installer.isInstalled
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
            await retry()
            guard let next = queue.next else {
                guard queue.waiting > 0 else { break }
                publish(hold: canDownload ? .model : .network)
                guard await nap() else { return }
                continue
            }
            if let hold {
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
            guard let (outcome, times) = await prepare(song, items: Set(next.items), audio) else { continue }
            guard !Task.isCancelled, queue.next == next else { continue }
            // 以前都算过的一下子就完了，没什么好说的
            if !times.items.isEmpty { lastTimes = times }
            if outcome == .needsModel { lacking.insert(next.key) }
            queue.finish(outcome)
        }
    }

    /// 跳过去的再试一次。只差模型的等有了模型再排，不然每一首都白跑一遍；模型有了，没有 Wi-Fi 也能做
    private func retry() async {
        guard queue.waiting > 0 else { return }
        if queue.deferred.allSatisfy(lacking.contains) || !canDownload {
            guard !lacking.isEmpty, await errand.run() else { return }
        }
        queue.retryDeferred(only: canDownload ? nil : lacking)
        lacking = []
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
        if items.contains(.spatial), app.spatial.installer.isInstalled, let recording = await audio.recording(), !app.spatial.store.contains(recording) { return true }
        guard items.contains(.mood) else { return false }
        return (try? await app.core.insights.needsAnalysis(song: song, durationMs: song.durationMs))?.boolValue ?? true
    }

    private func nap() async -> Bool { (try? await Task.sleep(for: .seconds(5))) != nil }

    private func publish(title: String? = nil, hold: Hold? = nil) {
        progress = Progress(
            total: queue.total, finished: queue.finished, failed: queue.failed, isRunning: resumesLater || task?.isCancelled == false, title: title, hold: hold
        )
        upcoming = queue.upcoming(Self.previewed).compactMap { app.core.decodeSong(text: $0.song)?.title }
    }

    // MARK: 条件

    private var canDownload: Bool { app.wifi != nil }

    private var hold: Hold? {
        let process = ProcessInfo.processInfo
        if process.thermalState.rawValue >= ProcessInfo.ThermalState.serious.rawValue { return .heat }
        return process.isLowPowerModeEnabled ? .power : nil
    }

    // MARK: 一首歌

    /// 用完要 `close`
    func sound(of song: Song) -> SongAudio {
        if let shared = sounds.object(forKey: song.key as NSString), shared.join() { return shared }
        let audio = SongAudio(song: song, core: app.core, cache: app.cache, network: network) { [app] in
            await app.downloads.file(of: song)
        } canDownload: { [weak self] in
            self?.canDownload == true
        } wifi: { [app] in
            app.wifi
        }
        sounds.setObject(audio, forKey: song.key as NSString)
        return audio
    }

    /// 几项一起做。中途停下来的返回空，这首下次重来
    private func prepare(_ song: Song, items: Set<PrepareItem>, _ audio: SongAudio) async -> (PrepareOutcome, PrepareTimes)? {
        let whole = Stopwatch()
        guard let recording = await audio.recording() else { return (.failed, PrepareTimes()) }
        guard hold == nil, !Task.isCancelled else { return nil }
        return await withTaskGroup { group in
            for item in PrepareItem.allCases where items.contains(item) {
                group.addTask { await self.prepare(item, song, recording, audio) }
            }
            var outcome = PrepareOutcome.ready, times = PrepareTimes()
            for await part in group {
                guard let part else {
                    group.cancelAll()
                    return nil
                }
                if part.outcome.rawValue > outcome.rawValue { outcome = part.outcome }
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

    private func prepare(_ item: PrepareItem, _ song: Song, _ recording: String, _ audio: SongAudio) async -> Part? {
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
            case .spatial: try await spread(recording, listen)
            }
        } catch SongAudio.Trouble.metered { outcome = .needsNetwork } catch is ModelMissing { outcome = .needsModel } catch {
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

    private func spread(_ recording: String, _ listen: Listen) async throws {
        let spatial = app.spatial
        // 放着的正好是这首，边放边算的马上就好
        try await spatial.maker.settle(recording)
        guard !spatial.store.contains(recording) else { return }
        // 没有模型就先不取声音
        guard try await hasSpatialNetwork(), let network = spatial.installer.model else { throw ModelMissing() }
        let (source, seconds) = try await listen()
        _ = try await spatial.maker.make(recording, from: source, seconds: seconds, network: network, isUrgent: false)
        spatial.placed(recording)
    }

    /// 不在移动网络上替预处理下载模型
    private func hasSpatialNetwork() async throws -> Bool {
        guard app.spatial.installer.isInstalled || canDownload else { throw SongAudio.Trouble.metered }
        return await errand.run()
    }

    // MARK: 自动

    /// 充电并连着 Wi-Fi 时从最可能听到的歌开始，一次做一点。全部看完返回真
    func runAutomatically() async -> Bool {
        let today = PrepareLog.today()
        var placement: String?
        let round = AutomaticRound(today: today) { self.log } remember: { song, items, failed in
            self.log.remember(song, items: items, placement: placement, today: today, failed: failed)
            self.automaticCount = self.log.prepared
        } wanted: {
            await self.automaticItems()
        } mayStart: {
            // 用户自己排的先做
            !Task.isCancelled && self.task == nil && self.canDownload && self.hold == nil
        } prepare: { song, items in
            let audio = self.sound(of: song)
            self.automaticTitle = song.title
            defer {
                audio.close()
                self.automaticTitle = nil
            }
            let outcome = await self.prepare(song, items: items, audio)?.0
            placement = items.contains(.spatial) ? await audio.recording().flatMap(self.app.spatial.store.name) : nil
            return outcome
        }
        return await round.run(candidates)
    }

    /// 这一项的结果都删掉了，以后要重新做
    func forget(_ item: PrepareItem) { log.forget(item) }

    /// 用户开着的功能才算，否则算了也看不到。每首歌开始前都会再问，中途关掉自动预处理就不接着做了
    func automaticItems() async -> [PrepareItem: String] {
        guard app.settings.preparing.isAutomatic else { return [:] }
        var items: [PrepareItem: String] = [:]
        if app.settings.insight.isOn { items[.mood] = "1" }
        // 存满了再做，会把听过的挤掉
        if app.settings.lyrics.alignsWords, let model = app.aligner.installer.model, (try? await app.core.wordTimings.hasRoom())?.boolValue ?? true { items[.lyrics] = model.revision }
        if app.settings.preparing.spreadsSound, app.spatial.store.hasRoom, (try? await hasSpatialNetwork()) == true { items[.spatial] = SpatialStore.version }
        return items
    }

    /// 最近听过的、收藏的，然后是别的歌单
    private func candidates() async -> [Song] {
        var songs = ((try? await app.core.recentlyPlayed(limit: 500)) ?? []).map(\.song)
        songs += (try? await app.core.playlistSongs(id: LocalPlaylist.favoritesId)) ?? []
        for playlist in app.playlists where playlist.id != LocalPlaylist.favoritesId && songs.count < AutomaticRound.songLimit {
            songs += (try? await app.core.playlistSongs(id: playlist.id)) ?? []
        }
        return songs
    }
}
