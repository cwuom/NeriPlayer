import Foundation
import Observation
import OSLog

/// 整首都在本机的一份声音
struct WholeSound {
    var source: SongSource
    var seconds: Double
    /// 用完时叫一声，临时取来的就删掉
    var done: () -> Void = {}
}

/// 正在放的歌没有摆法时边放边算，算好马上换上，然后替下一首先算好。
///
/// 整首到了本机才算。等了一会儿还没到，又连着 Wi-Fi，才另外取一份最低音质的
@Observable
final class SpatialPlacer {
    /// 一首要铺开的歌
    struct Track {
        /// 认不出是哪份录音的是空的，比如直播和试听
        var recording: String?
        /// 平台标的时长，0 是不知道
        var listed: Double
        /// 播放器量出来的，还没打开时是空的
        var measured: () -> Double?
        /// 整首已经在本机了才有
        var whole: () async throws -> WholeSound?
        /// 另外取一份最低音质的
        var fetch: () async throws -> WholeSound
    }

    enum Phase: Equatable {
        /// 等它整首到本机，或者等模型
        case waiting
        case computing
        /// `isPlain` 是原曲已经很宽，自动时不拆
        case placed(isPlain: Bool)
        case impossible
    }

    /// 取来的和正在放的不是同一个版本
    private struct Mismatch: Error {}

    @Observable
    fileprivate final class Job {
        @ObservationIgnored let track: Track
        /// 还没轮到放它，不急
        @ObservationIgnored var isAhead: Bool
        @ObservationIgnored var task: Task<Void, Never>?
        var phase = Phase.waiting

        init(_ track: Track, isAhead: Bool) { (self.track, self.isAhead) = (track, isAhead) }
    }

    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "spatial")

    /// 正在放的这首算到哪里了。没在放、没在用空间音频时是空的
    var phase: Phase? { current?.phase }

    private var current: Job?
    @ObservationIgnored private var ahead: Job?
    @ObservationIgnored private var next: Track?
    /// 算过、算不出来的，这一次打开应用都不再试
    @ObservationIgnored private var hopeless: Set<String> = []

    @ObservationIgnored private let maker: SpatialMaker
    @ObservationIgnored private let installer: ModelInstaller<SpatialNetwork>
    @ObservationIgnored private let wakeup: Wakeup
    /// 等播放器自己下完，最多等这么久
    @ObservationIgnored private let patience: Duration
    /// 连着 Wi-Fi，能另外下载
    @ObservationIgnored private let isFree: () -> Bool
    /// 算好了一首
    @ObservationIgnored private let onPlaced: (String) -> Void

    init(maker: SpatialMaker, installer: ModelInstaller<SpatialNetwork>, wakeup: Wakeup, patience: Duration = .seconds(6), isFree: @escaping () -> Bool, onPlaced: @escaping (String) -> Void) {
        (self.maker, self.installer, self.wakeup, self.patience) = (maker, installer, wakeup, patience)
        (self.isFree, self.onPlaced) = (isFree, onPlaced)
    }

    /// 换了歌、接好了下一首都叫一声。`now` 为空是正在打开，提前算着的先留着，打开的多半就是它
    func follow(_ now: Track?, next: Track?) {
        self.next = next
        if now == nil || current?.track.recording != now?.recording {
            current?.task?.cancel()
            current = nil
        }
        if let now, current == nil { current = begin(now) }
        // 后面没有歌了，提前算着的也不要了
        if now != nil, next == nil { dropAhead() }
        lookAhead()
    }

    /// 关掉了空间音频、摘了耳机，都不用算了
    func stop() {
        [current, ahead].forEach { $0?.task?.cancel() }
        (current, ahead, next) = (nil, nil, nil)
    }

    private func begin(_ track: Track) -> Job {
        defer { ahead = nil }
        // 提前算着的正好轮到了，接着算
        if let ahead, ahead.task != nil, ahead.track.recording == track.recording {
            ahead.isAhead = false
            // 提前算的要等不省电，轮到它放就不用等了
            wakeup.ring()
            return ahead
        }
        ahead?.task?.cancel()
        return start(track, isAhead: false)
    }

    /// 正在放的这首有了结果，再替下一首算
    private func lookAhead() {
        guard let current, current.task == nil, let next, let recording = next.recording, recording != current.track.recording, recording != ahead?.track.recording else { return }
        ahead?.task?.cancel()
        ahead = start(next, isAhead: true)
    }

    private func start(_ track: Track, isAhead: Bool) -> Job {
        let job = Job(track, isAhead: isAhead)
        job.task = Task(priority: .utility) { [weak self] in
            await self?.run(job)
            guard !Task.isCancelled else { return }
            job.task = nil
            self?.lookAhead()
        }
        return job
    }

    private func dropAhead() {
        ahead?.task?.cancel()
        ahead = nil
    }

    // MARK: 一首歌

    private func run(_ job: Job) async {
        guard let recording = job.track.recording, job.track.listed < SpatialAnalyst.longest, !hopeless.contains(recording) else { return job.phase = .impossible }
        do { try await place(job, recording) } catch {
            guard !Task.isCancelled else { return }
            Self.log.error("placing failed: \(errorTrail(error), privacy: .public)")
            hopeless.insert(recording)
            job.phase = .impossible
        }
    }

    private func place(_ job: Job, _ recording: String) async throws {
        let began = ContinuousClock.now, known = await SpatialMaker.facts(recording, in: maker.store)
        if let known {
            job.phase = .placed(isPlain: known.isPlain)
            // 下一首等放到它再核对长度
            if job.isAhead { return }
            if known.fits(try await measured(job)) { return }
            job.phase = .waiting
        }
        let network = try await network()
        // 本来就有一份、只是对不上的，不算别人刚算好的
        guard let sound = try await sound(for: job, since: began, unless: { [maker] in known == nil && maker.store.contains(recording) }) else { return try await place(job, recording) }
        defer { sound.done() }
        try await wakeup.until { !(job.isAhead ? wakeup.isStrained : wakeup.isHot) }
        job.phase = .computing
        let made = try await maker.make(recording, from: sound.source, seconds: sound.seconds, network: network, isUrgent: !job.isAhead)
        try Task.checkCancellation()
        onPlaced(recording)
        if !job.isAhead, !made.fits(try await measured(job)) { throw Mismatch() }
        job.phase = .placed(isPlain: made.isPlain)
    }

    /// 播放器打开以后才知道准确的长度
    private func measured(_ job: Job) async throws -> Double {
        while true {
            if let seconds = job.track.measured() { return seconds }
            try await wakeup.next()
        }
    }

    /// 没有模型就去下载，上次没下成的每换一首新歌再试一次
    private func network() async throws -> SpatialNetwork {
        installer.install()
        while true {
            if let found = installer.model { return found }
            try await wakeup.next()
        }
    }

    /// 等的时候预处理把这首算好了，就不用再听，返回空
    private func sound(for job: Job, since began: ContinuousClock.Instant, unless isMade: () -> Bool) async throws -> WholeSound? {
        // 播放器要到快放下一首时才会接着下它，等也没用
        var fetchAt: ContinuousClock.Instant? = job.isAhead ? began : began + patience
        while true {
            if isMade() { return nil }
            if let own = try await job.track.whole() { return own }
            guard let at = fetchAt, at <= .now, isFree() else {
                try await wait(until: fetchAt)
                continue
            }
            do { return try await job.track.fetch() } catch {
                try Task.checkCancellation()
                // 中途断了 Wi-Fi 的过一会儿再取，别的原因再取也一样，只等播放器自己下完
                fetchAt = if case SongAudio.Trouble.metered = error { .now + patience } else { nil }
            }
        }
    }

    /// 等到有人叫，或者到了时间
    private func wait(until deadline: ContinuousClock.Instant?) async throws {
        let alarm = deadline.flatMap { at in
            at <= .now ? nil : Task { [wakeup] in
                try await Task.sleep(until: at)
                wakeup.ring()
            }
        }
        defer { alarm?.cancel() }
        try await wakeup.next()
    }
}
