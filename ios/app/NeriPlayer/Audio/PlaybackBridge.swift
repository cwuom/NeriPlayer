import AVFoundation
import NeriCore
import OSLog
import UIKit

/// 空间音频是分别给两只耳朵算的，从音箱里放出来反而不对
nonisolated enum EarRoute: Equatable {
    case none
    /// 插着线的
    case headphones
    /// 系统不说蓝牙连的是耳机还是音箱。`isSpatial` 为真的一定是耳机，用户可以在控制中心把它关掉
    case bluetooth(id: String, isSpatial: Bool)

    /// 每副耳机各记一套调整时用来认它的，改了名字也还是它
    var key: String? {
        switch self {
        case .none: nil
        case .headphones: "wired"
        case .bluetooth(let id, _): id
        }
    }
}

/// 把 Kotlin 播放状态机和 AVFoundation 接起来，并处理来电、拔耳机这些系统事件
final class PlaybackBridge: AudioEngine, QueueEngineDelegate {
    private static let log = Logger(subsystem: "moe.ouom.neriplayer", category: "playback")

    /// 系统不让出声，通常是正在通话
    var onBlocked: (() -> Void)?
    /// 解码器读出了当前这首的实际格式
    var onDetails: ((AudioDetails) -> Void)?
    /// 换了耳机、音箱，按设备存的音效要跟着换
    var onOutputChanged: ((SoundOutput) -> Void)?
    private var outputFollowers: [(SoundOutput) -> Void] = []
    /// 正接着的耳机能不能放空间音频变了。没有戴、耳机不支持、在控制中心里关掉时都是假
    var onEarsChanged: ((EarRoute) -> Void)?
    private var ears = PlaybackBridge.ears
    private(set) var output = SoundOutput()
    private var mixesWithOthers = false

    /// 已经接好的下一首
    private(set) var enqueued: EngineItem?
    /// 换了正在放的或者下一首、正在放的打开了，或者空间音频给别的音效让开了
    var onSongsChanged: (() -> Void)?

    private let engine: QueueEngine
    private nonisolated let chains: ChainRoom
    private weak var controller: PlayerController?
    private var backgroundTask = UIBackgroundTaskIdentifier.invalid
    private var isSessionActive = false
    private var activation = 0
    /// 听歌识曲正开着麦克风，这时用的是另一套声音设置
    private var isRecording = false
    /// 正在换成录音的设置，或者正在换回来。没换完之前不能放歌
    private var changeover: Task<String?, Never>?
    private var startedToken: Int64 = -1
    private var observers: [any NSObjectProtocol] = []

    init(cache: StreamCache, controller: PlayerController, placements: SpatialStore = SpatialStore()) {
        engine = QueueEngine(cache: cache, placements: placements)
        chains = engine.sound.chains
        self.controller = controller
        engine.delegate = self
        engine.onSpreadingChanged = { [weak self] in self?.onSongsChanged?() }
        configureSession()
        observeSystemEvents()
        controller.attach(engine: self)
    }

    // MARK: AudioEngine

    func prepareForLoad() {
        // 后台切歌要先联网拿地址，这段时间没有声音，不申请的话系统会把应用挂起
        beginBackgroundTask()
        engine.giveWay()
    }

    func load(item: EngineItem, startMs: Int64, autoplay: Bool) {
        if autoplay { activateSession() }
        enqueued = nil
        engine.load(track(item), startMs: startMs, autoplay: autoplay)
        onSongsChanged?()
        if !autoplay { endBackgroundTask() }
    }

    func enqueueNext(item: EngineItem?) {
        engine.enqueueNext(item.map(track))
        enqueued = item
        onSongsChanged?()
    }
    func skipToEnqueued() { engine.skipToEnqueued() }

    func play() {
        controller?.cancelInterruptionResume()
        activateSession()
        engine.play()
    }

    func pause() {
        engine.pause()
        endBackgroundTask()
    }

    func stop() {
        controller?.cancelInterruptionResume()
        engine.stop()
        endBackgroundTask()
    }

    func seek(positionMs: Int64) { engine.seek(positionMs) }
    func setRate(rate: Float) { engine.setRate(rate) }

    func apply(_ values: SoundTarget.Values, _ settings: SoundSettings) {
        engine.apply(values)
        engine.apply(fades: settings.fades)
        engine.setPitchFollowsRate(settings.effects.speedPitchLinked)
        guard mixesWithOthers != settings.mixesWithOthers else { return }
        mixesWithOthers = settings.mixesWithOthers
        configureSession()
    }

    func attach(vocals: VocalWorker) { engine.attach(vocals: vocals) }
    func apply(vocals gains: NeriVocalGains, waits: Bool) { engine.apply(vocals: gains, waits: waits) }

    func apply(renderer: SpatialRenderer, taste: SpatialTaste) {
        // 不先说好，系统会把六声道折成两个再送出去
        try? AVAudioSession.sharedInstance().setSupportsMultichannelContent(renderer == .system)
        engine.apply(taste: taste)
        engine.apply(renderer: renderer)
    }
    func placed(_ recording: String) { engine.placed(recording) }
    /// 正在放的这首是不是真的铺开了
    var isSpreading: Bool { engine.isSpreading }
    /// 接好的下一首会不会铺开
    var spreadsNext: Bool { engine.spreadsNext }

    func follow(music: Bool) { engine.follow(music: music) }
    func listen(_ wanted: Bool) { engine.listen(wanted) }
    var heard: (ear: SoundEar, seconds: Double, speed: Float)? { engine.heard }

    var meter: NeriSoundMeter { engine.sound.meter }
    func pulse() -> SoundPulse.Moment { engine.pulse() }
    func sound(of song: Song) -> PlayingSound? { engine.sound(of: song.key) }
    /// 自动化检查时不出声
    func setMutedForTesting() { engine.setMutedForTesting() }
    func positionMs() -> Int64 { engine.positionMs }

    private func track(_ item: EngineItem) -> EngineTrack {
        let stream = item.stream
        Self.log.notice("track \(item.token): \(item.song.platform.name, privacy: .public) \(stream.quality?.name ?? "-", privacy: .public) \(stream.bitrateKbps) kbps \(stream.fileExtension, privacy: .public)\(stream.isLocalFile ? " file" : "", privacy: .public)\(stream.isPreview ? " preview" : "", privacy: .public)")
        let origin: SoundOrigin = switch stream.replacement ?? item.song.platform {
        case .netease: .netease
        case .bilibili: .bilibili
        case .youtube: .youtube
        default: .other
        }
        let recording = RecordingID.name(of: item.song, playing: stream)
        guard !stream.isLocalFile, let url = URL(string: stream.url) else {
            return EngineTrack(token: item.token, songKey: item.song.key, recording: recording, origin: origin, location: .file(URL(filePath: stream.url)))
        }
        return EngineTrack(token: item.token, songKey: item.song.key, recording: recording, origin: origin, location: stream.isLive ? .live(url) : .stream(StreamSource(stream, url: url)))
    }

    // MARK: QueueEngineDelegate

    func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool) {
        if playing {
            endBackgroundTask()
            if startedToken != token { Self.log.notice("track \(token) started") }
            startedToken = token
        } else if buffering {
            // 放到一半没了声音，在后台很快会被挂起，看门狗也跟着停。留出换地址的时间
            if startedToken == token { Self.log.notice("track \(token) waits for data") }
            beginBackgroundTask()
        }
        controller?.onPlaybackChanged(token: token, playing: playing, buffering: buffering)
    }

    func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64) {
        controller?.onProgress(token: token, positionMs: position, durationMs: duration)
    }

    func engine(_ engine: QueueEngine, didEnd token: Int64) { controller?.onEnded(token: token) }
    func engine(_ engine: QueueEngine, didAdvanceTo token: Int64) { controller?.onAdvanced(token: token) }

    func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool) {
        Self.log.error("track \(token) failed: \(message, privacy: .public)")
        controller?.onFailed(token: token, message: message, network: isNetwork)
    }

    func engine(_ engine: QueueEngine, token: Int64, didRead details: AudioDetails) {
        onDetails?(details)
        onSongsChanged?()
    }

    // MARK: 系统事件

    private func configureSession() {
        // 正在录音或者正在换设置时不插队，换回来以后用的是最新的设置
        guard !isRecording, changeover == nil else { return }
        Self.setPlaybackCategory(mixes: mixesWithOthers)
        output = Self.currentOutput()
    }

    private nonisolated static func setPlaybackCategory(mixes: Bool) {
        let session = AVAudioSession.sharedInstance()
        if mixes {
            // 混在一起放时系统不允许按“听音乐”路由，锁屏上也不再显示播放控制
            try? session.setCategory(.playback, mode: .default, options: .mixWithOthers)
        } else {
            // longFormAudio 让隔空播放和蓝牙按“听音乐”路由，切设备时不会被别的提示音打断
            try? session.setCategory(.playback, mode: .default, policy: .longFormAudio)
        }
    }

    private static func currentOutput() -> SoundOutput {
        guard let port = AVAudioSession.sharedInstance().currentRoute.outputs.first else { return SoundOutput() }
        let route: SoundOutput.Route = switch port.portType {
        case .builtInSpeaker, .builtInReceiver: .speaker
        case .headphones, .lineOut: .wired
        case .bluetoothA2DP, .bluetoothLE, .bluetoothHFP: .bluetooth
        case .usbAudio: .usb
        case .HDMI: .hdmi
        default: .other
        }
        return SoundOutput(route: route, name: port.portName)
    }

    /// 马上报一次现在的，以后每次换设备再报
    func followOutput(_ tell: @escaping (SoundOutput) -> Void) {
        outputFollowers.append(tell)
        tell(output)
    }

    static var ears: EarRoute {
        guard let port = AVAudioSession.sharedInstance().currentRoute.outputs.first else { return .none }
        return switch port.portType {
        case .headphones, .usbAudio: .headphones
        // 手机自己的扬声器也会说支持空间音频，蓝牙里只有耳机才会
        case .bluetoothA2DP, .bluetoothLE: .bluetooth(id: port.uid, isSpatial: port.isSpatialAudioEnabled)
        default: .none
        }
    }

    /// 声音现在送到哪个设备，只给界面看
    static var outputName: String? { AVAudioSession.sharedInstance().currentRoute.outputs.first?.portName }

    private func earsMayHaveChanged() {
        let now = Self.ears
        guard now != ears else { return }
        ears = now
        onEarsChanged?(now)
    }

    private func outputMayHaveChanged() {
        earsMayHaveChanged()
        let now = Self.currentOutput()
        guard now != output else { return }
        output = now
        // 设备名常带着人名，不写进日志
        Self.log.notice("output is now \(String(describing: now.route), privacy: .public)")
        onOutputChanged?(now)
        outputFollowers.forEach { $0(now) }
    }

    /// 激活要等系统的音频服务答复，机器忙时能等上几百毫秒，所以放到后台做。
    /// 激活好之前、或者设置还没换完，引擎先按住不出声，歌曲照常开始加载
    private func activateSession() {
        if !isSessionActive || changeover != nil { engine.hold() }
        activation += 1
        let ticket = activation, before = changeover
        Task.detached(priority: .userInitiated) { [weak self] in
            _ = await before?.value
            var refusal: String?
            do { try AVAudioSession.sharedInstance().setActive(true) } catch { refusal = errorTrail(error) }
            await self?.sessionAnswered(ticket, refusal: refusal)
        }
    }

    private func sessionAnswered(_ ticket: Int, refusal: String?) {
        guard ticket == activation else { return }
        guard let refusal else {
            isSessionActive = true
            engine.release()
            return
        }
        // 通话中系统会拒绝。这时停在原地，不能当成这首歌坏了一首首往后跳
        Self.log.error("audio session refused: \(refusal, privacy: .public)")
        isSessionActive = false
        controller?.beginInterruption(wasPlaying: false)
        onBlocked?()
    }

    /// 局域网一起听有自己的播放器，声音的使用权仍由这里统一管。通话中拿不到
    func claimSession() async -> Bool {
        _ = await changeover?.value
        if isSessionActive { return true }
        let isGranted = await Task.detached(priority: .userInitiated) { (try? AVAudioSession.sharedInstance().setActive(true)) != nil }.value
        isSessionActive = isGranted
        return isGranted
    }

    // MARK: 录音

    /// 听歌识曲要开麦克风时换一套设置。别的应用正在放的歌不能停，要认的往往就是它。
    /// 换设置要等系统的音频服务，和激活一样放到后台做。返回换不成的原因，通常是正在通话
    func beginRecording() async -> String? {
        isRecording = true
        return await change {
            let session = AVAudioSession.sharedInstance()
            do {
                // 蓝牙只要听的那一半：用耳机上的麦克风的话，耳机里的歌会变成打电话的音质
                try session.setCategory(.playAndRecord, mode: .default, options: [.mixWithOthers, .defaultToSpeaker, .allowBluetoothA2DP, .allowAirPlay])
                // 默认录音时不震动，认出来的那一下就没了
                try? session.setAllowHapticsAndSystemSoundsDuringRecording(true)
                try session.setActive(true)
                return nil
            } catch { return errorTrail(error) }
        }
    }

    /// 麦克风已经关了，换回放歌的设置
    func endRecording() async {
        guard isRecording else {
            _ = await changeover?.value
            return
        }
        isRecording = false
        let mixes = mixesWithOthers
        // 录音时又点了播放，或者一起听的房间还在响，就只换设置。
        // 其余时候先让出来再换：不让的话，换回去的那一刻会把别的应用正在放的歌停掉
        let isWanted = controller.map { $0.current.wantsToPlay || $0.isShared } ?? false
        if !isWanted { isSessionActive = false }
        _ = await change {
            if !isWanted { try? AVAudioSession.sharedInstance().setActive(false) }
            Self.setPlaybackCategory(mixes: mixes)
            return nil
        }
        // 换的这一会儿里用户改了“和其他应用一起放”
        if mixes != mixesWithOthers { configureSession() }
        outputMayHaveChanged()
    }

    /// 几次更换排着队做，后一次等前一次做完
    private func change(_ work: @escaping @Sendable () -> String?) async -> String? {
        let before = changeover
        let task = Task.detached(priority: .userInitiated) {
            _ = await before?.value
            return work()
        }
        changeover = task
        let refusal = await task.value
        // 后面又排了一次的话，要等的是那一次
        if changeover == task { changeover = nil }
        return refusal
    }

    private func observeSystemEvents() {
        let center = NotificationCenter.default
        let session = AVAudioSession.sharedInstance()
        observers = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
                let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
                let options = AVAudioSession.InterruptionOptions(rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
                MainActor.assumeIsolated { self?.interrupted(type, options) }
            },
            center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) { [weak self] note in
                let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
                MainActor.assumeIsolated {
                    // 拔掉耳机或蓝牙断开时必须停，不能突然外放
                    if reason == .oldDeviceUnavailable {
                        self?.engine.halt()
                        self?.controller?.onOutputDisconnected()
                    }
                    self?.outputMayHaveChanged()
                }
            },
            center.addObserver(forName: AVAudioSession.spatialPlaybackCapabilitiesChangedNotification, object: session, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.earsMayHaveChanged() }
            },
            center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: session, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.isSessionActive = false
                    self?.configureSession()
                    self?.engine.rebuildAfterMediaServicesReset()
                }
            }
        ]
    }

    private func interrupted(_ type: AVAudioSession.InterruptionType?, _ options: AVAudioSession.InterruptionOptions) {
        guard let controller else { return }
        if type == .began {
            isSessionActive = false
            // 系统有时先把播放器停住才来通知，这时看到的已经是“暂停”，不能当成用户自己按的
            let wasPlaying = controller.current.wantsToPlay || engine.wasJustStoppedBySystem
            Self.log.notice("interrupted by the system")
            engine.halt()
            controller.beginInterruption(wasPlaying: wasPlaying)
        } else if type == .ended {
            if options.contains(.shouldResume) { controller.resumeAfterInterruption() }
            else { controller.cancelInterruptionResume() }
        }
    }

    private func beginBackgroundTask() {
        guard backgroundTask == .invalid else { return }
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "load-next-song") { [weak self] in
            MainActor.assumeIsolated { self?.endBackgroundTask() }
        }
    }

    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
    }
}

/// 模组怎么处理声音由核心合成一份，这里照着做
extension PlaybackBridge: ModChainPlayer {
    nonisolated func load(chain: ModChain?) {
        let plan = chain.map(ChainRoom.Plan.init)
        MainActor.assumeIsolated { engine.apply(chain: plan) }
    }

    nonisolated func state() -> ModChainState { chains.status().core }
}

nonisolated extension StreamSource {
    init(_ stream: ResolvedStream, url: URL) {
        self.init(
            key: stream.cacheKey, url: url, headers: stream.headers,
            mimeType: stream.mimeType, fileExtension: stream.fileExtension
        )
    }
}
