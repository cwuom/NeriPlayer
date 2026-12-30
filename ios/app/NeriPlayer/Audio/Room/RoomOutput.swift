import AVFoundation
import NeriCore
import os

/// 局域网一起听的播放器：先停在约好的位置把声音备好，到了约好的时刻从那里响起来。
///
/// 时刻用系统的主机时钟说，播放器按人听到声音的那一刻对齐，蓝牙和扬声器的延迟由系统扣掉。
/// 位置都按房间的说法，和播放器自己的进度差着 `trim`
final class RoomOutput: LanOutput {
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "room")

    private var player = AVPlayer()
    private let listener: any LanOutputListener
    /// 成员从房主那里取来的声音临时放在这里，和听歌缓存分开
    private let cache: StreamCache
    private let network: StreamNetwork
    private let claimSession: () async -> Bool
    private let onClosed: () -> Void

    private var sound: LanSound?
    private var loader: StreamLoader?
    private var file: RoomAudioFile?
    private var item: AVPlayerItem?
    /// 系统在开头猜着多裁掉的一小段，别的设备没有裁
    private var trim = CMTime.zero
    private var work: Task<Void, Never>?
    private var isLoaded = false
    /// 已经发令，正在响或者马上要响
    private var isStarted = false
    private var observations: [NSKeyValueObservation] = []
    private var tokens: [any NSObjectProtocol] = []

    init(listener: any LanOutputListener, cache: StreamCache, network: StreamNetwork, claimSession: @escaping () async -> Bool, onClosed: @escaping () -> Void) {
        (self.listener, self.cache, self.network, self.claimSession, self.onClosed) = (listener, cache, network, claimSession, onClosed)
        configure()
        let center = NotificationCenter.default
        tokens = [
            center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
                let item = note.object as? AVPlayerItem
                MainActor.assumeIsolated { self?.ended(item) }
            },
            center.addObserver(forName: AVPlayerItem.playbackStalledNotification, object: nil, queue: .main) { [weak self] note in
                let item = note.object as? AVPlayerItem
                MainActor.assumeIsolated { self?.stalled(item) }
            },
            center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.rebuild() }
            }
        ]
    }

    private func configure() {
        #if targetEnvironment(simulator)
        player.isMuted = !UserDefaults.standard.bool(forKey: "simulatorSound")
        #endif
        player.allowsExternalPlayback = false
        // 什么时候开始由房间定，播放器不能自己多等一会儿
        player.automaticallyWaitsToMinimizeStalling = false
        player.sourceClock = CMClockGetHostTimeClock()
        player.actionAtItemEnd = .pause
        observations = [player.observe(\.timeControlStatus) { [weak self] _, _ in DispatchQueue.main.async { self?.statusChanged() } }]
    }

    /// 系统的声音服务重启过，之前的播放器再也放不出声，要换一个新的
    private func rebuild() {
        let (volume, hadSound) = (player.volume, item != nil)
        observations.forEach { $0.invalidate() }
        clear()
        player = AVPlayer()
        player.volume = volume
        configure()
        if hadSound { listener.onOutputFailed() }
    }

    // MARK: 准备

    func load(sound: LanSound, positionMs: Int64, onReady: @escaping (String?) -> Void) {
        let isSame = self.sound?.mediaId == sound.mediaId && item?.status != .failed && item != nil
        if !isSame { clear() }
        self.sound = sound
        run { [weak self] in
            guard let self else { return }
            guard await claimSession() else { return onReady("AUDIO_SUSPENDED") }
            if !isSame { open(sound) }
            let problem = await prepare(positionMs)
            // 那边在等答复，中途作废也要说一声
            guard !Task.isCancelled else { return onReady("SOURCE_CHANGED") }
            isLoaded = problem == nil
            if let problem { Self.log.error("sound is not ready: \(problem, privacy: .public)") }
            onReady(problem)
            listener.onOutputChanged()
        }
    }

    private func open(_ sound: LanSound) {
        let asset: AVURLAsset
        if let file = sound.file as? RoomAudioFile {
            self.file = file
            asset = file.makeAsset()
        } else if let url = URL(string: sound.url) {
            let type = AudioContainer(mimeType: sound.mimeType)
            let source = StreamSource(
                key: "lan:\(sound.mediaId)", url: url, headers: ["Authorization": "Bearer \(sound.token)"], mimeType: type?.rawValue, fileExtension: type?.fileExtension ?? "",
                isFromRoom: true
            )
            let loader = StreamLoader(source: source, cache: cache, network: network)
            self.loader = loader
            asset = loader.makeAsset()
        } else { return }
        let item = AVPlayerItem(asset: asset)
        // 追进度时只快慢百分之一，不用保持音高，省电也更干净
        item.audioTimePitchAlgorithm = .varispeed
        self.item = item
        player.replaceCurrentItem(with: item)
    }

    /// 返回空表示停好了、随时能响
    private func prepare(_ positionMs: Int64) async -> String? {
        guard let item else { return "SOURCE" }
        while item.status == .unknown, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(20)) }
        guard !Task.isCancelled else { return nil }
        guard item.status == .readyToPlay else { return problem(with: item) }
        let (file, loader) = (file, loader)
        let trim = await GuessedTrim.length(in: item.asset) { file?.honorsDelay ?? loader?.honorsDelay }
        guard !Task.isCancelled else { return nil }
        self.trim = trim
        return await settle(at: positionMs) ? nil : item.status == .failed ? problem(with: item) : "LOCAL_TRANSFER"
    }

    private func problem(with item: AVPlayerItem) -> String {
        if let error = item.error { Self.log.error("item failed: \(errorTrail(error), privacy: .public)") }
        if file?.failedOnNetwork ?? loader?.failedOnNetwork ?? false { return "LOCAL_TRANSFER" }
        return "AUDIO_FORMAT"
    }

    /// 停在准确的位置，等缓冲够开场再预热解码器
    private func settle(at positionMs: Int64) async -> Bool {
        guard let item else { return false }
        player.pause()
        let target = max(.zero, playerTime(positionMs))
        if player.currentTime() != target {
            let isThere = await withCheckedContinuation { continuation in
                item.cancelPendingSeeks()
                player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { continuation.resume(returning: $0) }
            }
            guard isThere, !Task.isCancelled else { return false }
        }
        let limit = ContinuousClock.now + .seconds(10)
        while !hasEnough(from: target), item.status == .readyToPlay, .now < limit, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(30)) }
        // 不满足这两个条件时预热会直接抛异常
        guard !Task.isCancelled, player.rate == 0, player.status == .readyToPlay, item.status == .readyToPlay else { return false }
        return await withCheckedContinuation { continuation in player.preroll(atRate: 1) { continuation.resume(returning: $0) } }
    }

    private func hasEnough(from target: CMTime) -> Bool {
        guard let item else { return false }
        if item.isPlaybackBufferFull { return true }
        let ready = buffered(from: target)
        let rest = item.duration.isNumeric ? item.duration - target : .positiveInfinity
        return ready >= min(CMTime(seconds: 3, preferredTimescale: 1000), rest - CMTime(value: 200, timescale: 1000))
    }

    private func buffered(from time: CMTime) -> CMTime {
        let slack = CMTime(value: 100, timescale: 1000)
        let range = item?.loadedTimeRanges.map(\.timeRangeValue).first { $0.start - slack <= time && time < $0.end }
        return range.map { $0.end - time } ?? .zero
    }

    /// 房间说的位置落在播放器进度的哪里。最开头的一小段播放器里没有，会是负的
    private func playerTime(_ positionMs: Int64) -> CMTime { CMTime(value: positionMs, timescale: 1000) - trim }

    func cue(positionMs: Int64, onReady: @escaping (String?) -> Void) {
        isStarted = false
        player.pause()
        run { [weak self] in
            guard let self else { return }
            // 通话中拿不到声音，不是这份声音坏了
            guard await claimSession() else { return onReady("AUDIO_SUSPENDED") }
            let isReady = await settle(at: positionMs)
            onReady(isReady && !Task.isCancelled ? nil : "LOCAL_TRANSFER")
        }
    }

    /// 新的安排来了，前一个没做完的就不做了
    private func run(_ action: @escaping () async -> Void) {
        work?.cancel()
        player.cancelPendingPrerolls()
        work = Task { await action() }
    }

    // MARK: 出声

    func start(positionMs: Int64, delayMs: Int64) {
        guard isLoaded, item?.status == .readyToPlay else { return }
        isStarted = true
        let time = playerTime(positionMs), due = Self.hostTime + CMTime(value: delayMs, timescale: 1000)
        // 被裁掉的那一小段放不出来，等它过去再出声
        player.setRate(1, time: max(.zero, time), atHostTime: due - min(.zero, time))
    }

    private static var hostTime: CMTime { CMClockGetTime(CMClockGetHostTimeClock()) }

    func pause() {
        isStarted = false
        work?.cancel()
        player.cancelPendingPrerolls()
        player.pause()
    }

    /// 直接改 `rate` 每次会停顿二十多毫秒，写明哪一刻放到哪里就接得上
    func setRate(rate: Float) {
        guard player.rate != 0, player.rate != rate else { return }
        let lead = CMTime(value: 100, timescale: 1000)
        player.setRate(rate, time: player.currentTime() + CMTimeMultiplyByFloat64(lead, multiplier: Float64(player.rate)), atHostTime: Self.hostTime + lead)
    }

    func setGain(gain: Float) { player.volume = gain }

    func isPlaying() -> Bool { isStarted && player.rate != 0 && player.timeControlStatus == .playing }
    func exactPositionMs() -> Double { max(0, (player.currentTime() + trim).seconds * 1000) }

    func bufferedMs() -> Int64 {
        let now = player.currentTime()
        return Self.milliseconds(now + buffered(from: now) + trim)
    }

    func durationMs() -> Int64 { item.map { Self.milliseconds($0.duration + trim) } ?? 0 }

    private static func milliseconds(_ time: CMTime) -> Int64 { time.isNumeric ? max(0, Int64(time.seconds * 1000)) : 0 }

    // MARK: 收尾

    func clear() {
        pause()
        isLoaded = false
        item = nil
        trim = .zero
        player.replaceCurrentItem(with: nil)
        (sound, loader, file) = (nil, nil, nil)
    }

    func close() {
        clear()
        observations.forEach { $0.invalidate() }
        observations = []
        tokens.forEach(NotificationCenter.default.removeObserver)
        tokens = []
        onClosed()
    }

    // MARK: 播放器的消息

    private func ended(_ item: AVPlayerItem?) {
        guard item === self.item, isStarted else { return }
        isStarted = false
        listener.onOutputEnded()
    }

    private func stalled(_ item: AVPlayerItem?) {
        guard item === self.item, isStarted else { return }
        Self.log.notice("sound ran dry")
        isStarted = false
        listener.onOutputStalled()
    }

    private func statusChanged() {
        listener.onOutputChanged()
        guard isStarted, player.timeControlStatus == .paused else { return }
        if item?.status == .failed { return fail() }
        // 来电时系统先停播放器再发通知，等一等，别当成没缓冲好去打扰整个房间
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(600))
            guard let self, isStarted, player.timeControlStatus == .paused else { return }
            stalled(item)
        }
    }

    private func fail() {
        guard item != nil else { return }
        isStarted = false
        isLoaded = false
        listener.onOutputFailed()
    }
}
