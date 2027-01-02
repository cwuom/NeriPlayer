import Foundation
import NeriCore
import Observation
import SwiftUI

/// 给没有逐字时间的歌词补上：在本机把歌听一遍，按歌声给每个字定时间。自带的不准时也能按歌声校准。
///
/// 规则、模型和结果的存法都跟安卓一样。算过的存着，再放同一首时马上就有
@Observable
final class WordAligner {
    enum Phase: Equatable {
        case idle
        /// 等这首歌开始放
        case waiting
        /// 在移动网络上，等播放器自己把整首下完
        case loading
        /// 低电量模式或者机身发热，等好了再听
        case resting
        case listening(Double)
        case done(lines: Int, total: Int, change: Change)
        case skipped(Reason)
    }

    /// 听完以后改了什么：补上逐字时间、换掉自带的，或者只把自带的整份挪了一下
    enum Change { case added, replaced, shifted }

    enum Reason { case noLyrics, hasWords, language, mismatch, audio }

    /// 自动校准整首歌词的提前量
    enum Sync: Equatable { case idle, listening(Double), synced, uneven, mismatch, audio }

    let installer = ModelInstaller.lyrics()
    private(set) var phase = Phase.idle
    private(set) var sync = Sync.idle

    @ObservationIgnored private let core: MusicCore
    @ObservationIgnored private let player: PlayerModel
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private let lyrics: LyricsModel
    @ObservationIgnored private let cache: StreamCache
    @ObservationIgnored private let wakeup: Wakeup
    @ObservationIgnored private let sound: (Song) -> PlayingSound?
    @ObservationIgnored private let listener = SongListener()
    /// 模型删掉以后，以前算好的都不在了
    @ObservationIgnored var onCleared: () -> Void = {}
    /// 移动网络上不为对齐多花流量
    @ObservationIgnored private var isOnCellular = false

    @ObservationIgnored private var job: Job?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var calibration: Task<Void, Never>?
    @ObservationIgnored private var warmup: Task<Void, Never>?
    /// 听不了的那份声音，不反复试
    @ObservationIgnored private var unreadable: String?
    /// 正在听的那一份声音
    @ObservationIgnored private var hearing: SongSource?

    private struct Job {
        var song: Song
        var lyrics: Lyrics
        var request: TimingRequest
        /// 用户自己点的，马上就听
        var isAsked = false
    }

    private struct Skip: Error { var reason: Reason }
    /// 没算出来，多半是当时内存不够。和对不上不一样，以后还要再试
    private struct Unfinished: Error {}

    init(core: MusicCore, player: PlayerModel, settings: AppSettings, lyrics: LyricsModel, cache: StreamCache, wakeup: Wakeup, sound: @escaping (Song) -> PlayingSound?) {
        self.core = core
        self.player = player
        self.settings = settings
        self.lyrics = lyrics
        self.cache = cache
        self.wakeup = wakeup
        self.sound = sound
        lyrics.onOriginal = { [weak self] song, found in self?.take(song, found) }
        lyrics.onOffsetMoved = { [weak self] in self?.offsetMoved() }
        installer.onChange = { [weak self] in self?.installChanged() }
        player.trackObservers.append { [weak self] in self?.trackChanged() }
    }

    var isOn: Bool { settings.lyrics.alignsWords }

    /// 现在这份歌词能不能自动校准整体的提前量
    var canCalibrate: Bool { job?.request.hasOffset == true }

    /// 自带逐字时间的歌词，做到哪一步都能换回原来的
    var canRestore: Bool { job?.request.hasWords == true && phase != .idle && phase != .skipped(.hasWords) }

    /// 只挪了整体的时候，还可以选择每个字都换成听出来的
    var canRecalibrate: Bool { if case .done(_, _, .shifted) = phase { true } else { phase == .skipped(.hasWords) } }

    func set(isOnCellular: Bool) {
        guard isOnCellular != self.isOnCellular else { return }
        self.isOnCellular = isOnCellular
        // 听到一半离开了 Wi-Fi：停下来，等播放器自己下完，或者回到 Wi-Fi
        guard isOnCellular, let job else { return }
        // 看的是正在听的那一份，中途换过音质的话，播放器那边已经是另一份了
        switch hearing ?? sound(job.song)?.source {
        case .file: return
        case .stream(let loader): if cache.completeFile(key: loader.key) != nil { return }
        case nil: break
        }
        // 两件事可能同时在做，重来时一件也不能少
        let isCalibrating = if case .listening = sync { true } else { false }
        if case .listening = phase { restart() }
        if isCalibrating { calibrate() }
    }

    /// 开关变了
    func settingChanged() {
        if isOn { return restart() }
        stop()
        phase = .idle
        lyrics.showOriginal()
    }

    /// “始终校准”变了。没有逐字时间的歌词本来就要补，正听到一半的不用从头来
    func calibrationChanged() {
        if job?.request.hasWords == true { restart() }
    }

    /// 歌词自带逐字时间但不准：按歌声重新定一遍
    func recalibrate() { choose(retimed: true) }

    /// 换回歌词自带的时间
    func restore() { choose(retimed: false) }

    private func choose(retimed: Bool) {
        job?.isAsked = true
        guard let job else { return }
        stop()
        task = Task {
            await forgetOffsets(job)
            try? await core.wordTimings.choose(request: job.request, retimed: retimed)
            guard !Task.isCancelled else { return }
            lyrics.showOriginal()
            restart()
        }
    }

    // MARK: 什么时候做

    /// 没人看歌词时也先准备好，等打开歌词页就已经是逐字的
    private func trackChanged() {
        if job != nil, job?.song.key != player.song?.key {
            stop()
            job = nil
            phase = .idle
            sync = .idle
        }
        guard isOn, installer.isInstalled, player.isAdvancing, job?.song.key != player.song?.key else { return }
        warmup?.cancel()
        warmup = Task {
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { lyrics.need() }
        }
    }

    private func take(_ song: Song, _ found: Lyrics) {
        job = Job(song: song, lyrics: found, request: core.wordTimings.request(lyrics: found))
        sync = .idle
        restart()
    }

    private func installChanged() {
        guard installer.isInstalled else {
            stop()
            phase = .idle
            sync = .idle
            listener.forget()
            lyrics.showOriginal()
            Task { try? await core.wordTimings.clear() }
            onCleared()
            return
        }
        restart()
    }

    private func stop() {
        task?.cancel()
        calibration?.cancel()
        task = nil
        calibration = nil
        hearing = nil
        if case .listening = sync { sync = .idle }
    }

    private func restart() {
        stop()
        guard isOn, let job, let files = installer.model else { return phase = .idle }
        task = Task { await run(job, files) }
    }

    // MARK: 对齐

    private func run(_ job: Job, _ files: LyricModelFiles) async {
        do {
            guard !job.lyrics.lines.isEmpty else { throw Skip(reason: .noLyrics) }
            let calibration = try await core.wordTimings.calibration(request: job.request, always: settings.lyrics.alwaysCalibrates)
            guard calibration != SyncWordCalibration.none else { throw Skip(reason: .hasWords) }
            show(.waiting)
            let (times, song) = try await times(job, files) { [weak self] in self?.show($0) }
            let offset = settings.lyrics.offset(job.lyrics.source) + lyrics.songOffsetMs
            guard let retimed = try await core.wordTimings.apply(
                request: job.request, times: times, song: song, model: files.revision, offsetMs: offset, calibration: calibration
            ) else { throw Skip(reason: .mismatch) }
            guard !Task.isCancelled else { return }
            lyrics.show(retimed.lyrics)
            let change: Change = retimed.isShifted ? .shifted : job.request.hasWords ? .replaced : .added
            show(.done(lines: Int(times.alignedLines), total: Int(times.totalLines), change: change))
        } catch let skip as Skip {
            guard !Task.isCancelled else { return }
            // 关掉“始终校准”以后，正在显示的可能还是校准过的
            lyrics.showOriginal()
            show(.skipped(skip.reason))
        } catch {
            if !error.isCancellation { AppLog.app.error("word timing failed: \(errorTrail(error), privacy: .public)") }
            if !Task.isCancelled { show(.idle) }
        }
    }

    private func show(_ next: Phase) {
        guard next != phase else { return }
        withAnimation(Motion.gentle) { phase = next }
    }

    /// 存过就直接用，没有就听一遍
    private func times(_ job: Job, _ files: LyricModelFiles, report: @escaping @MainActor @Sendable (Phase) -> Void) async throws -> (WordTimes, String) {
        var playing = try await playingSound(of: job.song), song = playing.name
        if let known = try await core.wordTimings.stored(request: job.request, song: song, model: files.revision) { return (try usable(known), song) }
        // 预处理听的是另一种音质，时间是一样的
        if let early = sound(job.song)?.recording, let known = try await core.wordTimings.stored(request: job.request, song: early, model: files.revision) {
            return (try usable(known), early)
        }
        if unreadable == song { throw Skip(reason: .audio) }
        // 读音先查好，读不了的歌词不用白听一遍
        guard let plan = try await core.wordTimings.plan(request: job.request, reader: listener.readings(files)) else { throw Skip(reason: .language) }
        // 连着切歌时不白听
        while !player.isAdvancing || player.positionMs < 1_000 {
            if player.isAdvancing { try await Task.sleep(for: .milliseconds(400)) } else { try await wakeup.next() }
        }
        try await wakeup.untilCalm(isAsked: job.isAsked) {
            if case .stream = playing.source, isOnCellular { report(.loading) }
            try await untilFree(job.song, &playing)
        } onWait: { report(.resting) }
        report(.listening(0))
        let heard: HeardAudio
        do {
            // 进度从别的线程来，隔几个百分点报一次就够
            let steps = ProgressSteps { value in Task { @MainActor in report(.listening(value)) } }
            heard = try await hear(job.song, &playing, files) { steps.update($0) }
        } catch SongListener.Trouble.audio {
            // 中间换过音质或者来源的话，读不了的是换过以后的那份
            unreadable = playing.name
            throw Skip(reason: .audio)
        }
        try Task.checkCancellation()
        // 边下边放时，下完才知道准确的长度
        song = playing.source.identity() ?? playing.name
        guard let found = try await core.wordTimings.align(request: job.request, plan: plan, heard: heard, song: song, model: files.revision) else { throw Skip(reason: .mismatch) }
        return (try usable(found), song)
    }

    /// 地址过期、断网时等播放器那边好了，再拿它现在用的那一份从头听
    private func hear(
        _ song: Song, _ playing: inout (source: SongSource, seconds: Double, name: String), _ files: LyricModelFiles, progress: @escaping @Sendable (Double) -> Void
    ) async throws -> HeardAudio {
        while true {
            hearing = playing.source
            do { return try await listener.hear(playing.source, song: playing.name, seconds: playing.seconds, files: files, isQuiet: isUnseen, progress: progress) } catch SongListener.Trouble.network {
                while case .stream(let loader) = playing.source, loader.isOutOfReach {
                    // 停着时不急，接着放或者网络变了再问
                    if !player.isAdvancing { try await wakeup.next() }
                    // 播放器停着，或者靠缓存就够放的时候，没有人会去问通了没有
                    if !isOnCellular { loader.askAgain() }
                    try await Task.sleep(for: .seconds(2))
                    playing = try await playingSound(of: song)
                }
                try await untilFree(song, &playing)
            }
        }
    }

    /// 不为这个用流量：等播放器自己下完，或者回到 Wi-Fi
    private func untilFree(_ song: Song, _ playing: inout (source: SongSource, seconds: Double, name: String)) async throws {
        while isOnCellular, case .stream(let loader) = playing.source {
            if let file = cache.completeFile(key: loader.key) { return playing.source = .file(file, key: loader.key) }
            try await wakeup.next()
            // 等的时候换了音质，要等的就是另一份
            playing = try await playingSound(of: song)
        }
    }

    /// 锁着屏或者在用别的应用，早一点晚一点都一样
    private var isUnseen: Bool { UIApplication.shared.applicationState == .background }

    private func usable(_ times: WordTimes) throws -> WordTimes {
        guard times.usable else { throw Skip(reason: .mismatch) }
        return times
    }

    /// 等播放器把这首歌打开。试听片段对不上整首的歌词，不做
    private func playingSound(of song: Song) async throws -> (source: SongSource, seconds: Double, name: String) {
        while true {
            try Task.checkCancellation()
            if player.isPreview { throw Skip(reason: .audio) }
            if let found = sound(song), let name = found.source.identity() { return (found.source, found.seconds, name) }
            if player.isAdvancing { try await Task.sleep(for: .milliseconds(200)) } else { try await wakeup.next() }
        }
    }

    // MARK: 整首的提前量

    func calibrate() {
        guard var job, let files = installer.model, job.request.hasOffset else { return }
        calibration?.cancel()
        job.isAsked = true
        sync = .listening(0)
        calibration = Task { [job] in
            do {
                let (times, _) = try await times(job, files) {
                    // 取消以后还会有一两条进度送到，不能再写回“正在听”
                    if case .listening(let part) = $0, self.calibration?.isCancelled == false { self.sync = .listening(part) }
                }
                guard !Task.isCancelled else { return }
                guard let total = core.wordTimings.measure(request: job.request, times: times, isReplaced: lyrics.isRetimed)?.int64Value else { return sync = .uneven }
                lyrics.setSongOffset(total - settings.lyrics.offset(job.lyrics.source), byHand: false)
                sync = .synced
            } catch let skip as Skip {
                if !Task.isCancelled { sync = skip.reason == .audio ? .audio : .mismatch }
            } catch {
                if !Task.isCancelled { sync = .idle }
            }
        }
    }

    /// 用户自己拨了刻度尺
    private func offsetMoved() {
        calibration?.cancel()
        sync = .idle
        guard !lyrics.isRetimed, let job else { return }
        Task { await forgetOffsets(job) }
    }

    /// 这首歌的结果可能存在两个名字下面：自己听的和预处理的
    private func forgetOffsets(_ job: Job) async {
        guard let revision = installer.model?.revision, let sound = sound(job.song) else { return }
        for name in [sound.source.identity(), sound.recording].compactMap(\.self) {
            try? await core.wordTimings.forgetOffset(request: job.request, song: name, model: revision)
        }
    }

    // MARK: 预处理

    /// 不用播放，提前把这首歌的逐字时间对好。歌词不用对、对不了的也算做完
    func prepare(_ song: Song, lyrics: Lyrics, recording: String, audio: () async throws -> (source: SongSource, seconds: Double)) async throws {
        guard !lyrics.lines.isEmpty, let files = installer.model else { return }
        let timings = core.wordTimings, request = timings.request(lyrics: lyrics)
        guard try await timings.calibration(request: request, always: settings.lyrics.alwaysCalibrates) != SyncWordCalibration.none,
              try await timings.stored(request: request, song: recording, model: files.revision) == nil,
              let plan = try await timings.plan(request: request, reader: listener.readings(files)) else { return }
        let (source, seconds) = try await audio()
        let own = source.identity() ?? recording
        // 本地的歌放的时候已经对过，结果存在文件自己的名字下
        if recording != song.key, try await timings.stored(request: request, song: own, model: files.revision) != nil { return }
        let heard = try await listener.hear(source, song: own, seconds: seconds, files: files) { _ in }
        guard try await timings.align(request: request, plan: plan, heard: heard, song: recording, model: files.revision) != nil else { throw Unfinished() }
    }
}

/// 播放器正在放的那份声音
struct PlayingSound {
    var source: SongSource
    var seconds: Double
    /// 不分音质的名字，提前对好的按它存
    var recording: String?
}

/// 每往前走 2% 才报一次
private nonisolated final class ProgressSteps: @unchecked Sendable {
    private let report: @Sendable (Double) -> Void
    // 听歌的那边保证一次只来一个
    private var shown = 0.0

    init(_ report: @escaping @Sendable (Double) -> Void) { self.report = report }

    func update(_ value: Double) {
        guard value - shown >= 0.02 || value >= 1 else { return }
        shown = value
        report(value)
    }
}
