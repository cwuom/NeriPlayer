import AVFoundation
import UIKit

/// 要播放的一段音频
nonisolated struct EngineTrack: Sendable {
    enum Location: Sendable {
        case file(URL)
        case stream(StreamSource)
        /// 没有结尾的直播，由系统直接连，不缓存，也不经过音效和人声分离
        case live(URL)
    }

    var token: Int64
    /// 同一首歌不管什么音质都一样，用来记响度
    var songKey: String
    /// 提前算好的结果按它找，换了来源的、只有试听的是空的
    var recording: String?
    var origin = SoundOrigin.other
    var location: Location
}

@MainActor
protocol QueueEngineDelegate: AnyObject {
    func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool)
    func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64)
    func engine(_ engine: QueueEngine, didEnd token: Int64)
    func engine(_ engine: QueueEngine, didAdvanceTo token: Int64)
    func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool)
    func engine(_ engine: QueueEngine, token: Int64, didRead details: AudioDetails)
}

/// AVQueuePlayer 的一层薄封装：当前歌加一首提前接好的下一首，由系统无缝衔接
@MainActor
final class QueueEngine {
    weak var delegate: QueueEngineDelegate?

    private struct Slot {
        /// 换成另一种条目时要重新做一份
        var track: EngineTrack
        var token: Int64 { track.token }
        var item: AVPlayerItem
        /// 资源加载代理是弱引用，要和条目活得一样久
        var loader: StreamLoader?
        /// 放的是缓存里的完整文件：握着就不会被清理掉，坏了要连缓存一起扔，不然每次都放不了
        var cached: StreamCache.Hold?
        var songKey: String { track.songKey }
        var recording: String? { track.recording }
        var origin: SoundOrigin { track.origin }
        var statusObservation: NSKeyValueObservation?
        /// 接进来的音效带不带变调
        var shiftsPitch = false
        /// 人声分离读的是同一份声音，算好的人声经 `feed` 交给音频线程
        var source: SongSource
        var feed: VocalFeed
        /// 音量和鼓点，播放页的背景跟着它动
        let pulse = SoundPulse()
        /// 给模组听的
        let ear = SoundEar()
        var format: (rate: Int, seconds: Double)?
        var isLive: Bool { if case .live = track.location { true } else { false } }
        /// 由应用渲染的空间音频，后台在给它提前准备
        var stage: SpatialStage?
        /// 铺成六声道交给系统的
        var bed: SpatialBed?
        /// 系统本来会给哪些歌加空间音频，我们自己铺的时候要关掉，不铺了再还回去
        let spatialization: AVAudioSpatializationFormats

        /// 换掉了，都不用再准备
        func retire() {
            stage?.retire()
            bed?.retire()
        }
    }

    private let cache: StreamCache
    private let network: StreamNetwork
    private var player = QueueEngine.makePlayer()
    private var current: Slot?
    private var next: Slot?
    private var observations: [NSKeyValueObservation] = []
    private var notificationTokens: [any NSObjectProtocol] = []
    private var timeObserver: Any?
    private var wantsToPlay = false
    /// 声音还没拿到使用权，先加载、先不出声
    private var isHeld = false
    private var pendingSeek: CMTime?
    private var seekTarget: CMTime?
    private var seekGeneration = 0
    private var rate: Float = 1
    private var reported: (token: Int64, status: AVPlayer.TimeControlStatus)?
    /// 不是我们要停、播放器自己停下的时刻，多半是来电
    private var stoppedBySystemAt: ContinuousClock.Instant?
    let sound = SoundTarget()
    private let loudness = LoudnessMemory()
    private var usesSound = false
    private var followsMusic = false
    private var usesChain = false
    private var isListening = false
    /// 上一次取鼓点时放到了第几秒
    private var pulseSeen = 0.0
    let vocalTarget = VocalTarget()
    private var vocals: VocalWorker?
    private var usesVocals = false
    /// 开始放和跳转时要不要等人声。分离做不了的时候不等
    private var waitsForVocals = false
    private var vocalWait: Task<Void, Never>?
    /// 空间音频由谁渲染，没开、没戴耳机时都不用
    private var renderer = SpatialRenderer.none
    /// 眼下真的在用的，和别的音效冲突时让开
    private var spreading = SpatialRenderer.none { didSet { if spreading != oldValue { onSpreadingChanged?() } } }
    /// 正在放的这首开始铺开了，或者不铺了
    var onSpreadingChanged: (() -> Void)?
    /// 每首歌的空间摆法
    private let placements: SpatialStore
    /// 空间音频的个人设置
    let knobs = SpatialKnobs()
    /// 放起来才发现铺不开的，这一次都不再试
    private var stereoOnly: Set<Int64> = [] { didSet { if stereoOnly != oldValue { onSpreadingChanged?() } } }
    private var shiftsPitch = false
    private var remixesChannels = false
    private var pitchFollowsRate = true

    /// 想放却没有声音的时候才有，放起来就停
    private var watchdog: Task<Void, Never>?
    var patience = StallWatch.Patience()

    private var fades = FadeSettings()
    private let ramp = VolumeRamp()
    /// 等真正出声时再开始淡入，免得在缓冲的静音里就走完了
    private var fadeIn = 0.0
    /// 接下来换上的歌用多长淡入。空的就按开始播放算
    private var nextFadeIn: Double?
    /// 上一首正在淡出，淡完才执行这一步换到新歌。期间 `current` 已经是新歌
    private var handover: (() -> Void)?

    init(cache: StreamCache, placements: SpatialStore = SpatialStore()) {
        (self.cache, self.placements) = (cache, placements)
        network = StreamNetwork(queue: cache.queue)
        configurePlayer()
    }

    // MARK: 控制

    func load(_ track: EngineTrack, startMs: Int64, autoplay: Bool) {
        let isSkipping = handover != nil
        if isSkipping { forgetSlots() } else { discardSlots() }
        wantsToPlay = autoplay
        fadeIn = nextFadeIn ?? (fades.onPlay ? fades.playIn : 0)
        nextFadeIn = nil
        let slot = makeSlot(track)
        current = slot
        // 直播断了重连，听的总是现在
        let startMs = slot.isLive ? 0 : startMs
        pendingSeek = startMs > 0 ? CMTime(value: startMs, timescale: 1000) : nil
        if startMs > 0 { slot.feed.pin(startMs) }
        let begin = { [weak self] in
            guard let self, self.current?.token == slot.token else { return }
            self.player.removeAllItems()
            self.player.actionAtItemEnd = .pause
            self.player.insert(slot.item, after: nil)
            self.observeStatus()
            // 有断点时等条目就绪、跳到位之后再出声，否则开头会漏出一小段
            if self.wantsToPlay, self.pendingSeek == nil { self.startPlayer() }
            self.watchForStall()
        }
        if isSkipping { handover = begin } else { begin() }
    }

    /// 换歌前让旧的声音退场：正在响就淡出，其他情况立刻停
    func giveWay() {
        let isLoud = isAudible
        if isLoud || handover != nil { nextFadeIn = fades.onSkip ? fades.skipIn : 0 }
        guard isLoud, fades.onSkip, fades.skipOut > 0 else { return stop() }
        wantsToPlay = false
        forgetSlots()
        player.items().dropFirst().forEach(player.remove)
        player.actionAtItemEnd = .pause
        fadeOut { [weak self] in self?.player.removeAllItems() }
    }

    private func fadeOut(then change: @escaping () -> Void) {
        handover = change
        ramp.run(player, to: 0, over: max(1, fades.skipOut)) { [weak self] in self?.finishHandover() }
    }

    private func finishHandover() {
        guard let change = handover else { return }
        handover = nil
        ramp.cancel()
        player.pause()
        change()
        reportPlayback()
    }

    /// 耳机拔掉、来电这类情况，一刻也不能多响
    func halt() {
        wantsToPlay = false
        fadeIn = 0
        stopWaitingForVocals()
        ramp.cancel()
        player.pause()
        player.volume = 1
        finishHandover()
    }

    func enqueueNext(_ track: EngineTrack?) {
        if let handover {
            // 新歌还没换上去，等它上去了再接下一首，不打断淡出
            self.handover = { [weak self] in
                handover()
                self?.enqueueNext(track)
            }
            return
        }
        if let next {
            self.next = nil
            next.statusObservation?.invalidate()
            next.retire()
            player.remove(next.item)
            publishVocalSongs()
        }
        player.actionAtItemEnd = .pause
        guard let track, let current else { return }
        let slot = makeSlot(track)
        guard player.canInsert(slot.item, after: current.item) else { return }
        next = slot
        player.insert(slot.item, after: current.item)
        player.actionAtItemEnd = .advance
        observeNextStatus()
    }

    func skipToEnqueued() {
        finishHandover()
        guard next != nil else { return }
        let isLoud = isAudible
        promoteNext()
        // 旧的不用淡出时，新的也还要淡入
        guard isLoud, fades.onSkip, fades.skipOut > 0 || fades.skipIn > 0 else { return player.advanceToNextItem() }
        fadeIn = fades.skipIn
        fadeOut { [weak self] in
            guard let self else { return }
            self.player.advanceToNextItem()
            if let target = self.pendingSeek, self.current?.item.status == .readyToPlay {
                self.pendingSeek = nil
                self.perform(seek: target)
            } else if self.wantsToPlay, self.pendingSeek == nil {
                self.startPlayer()
            }
        }
    }

    private var isFadingOut: Bool { !wantsToPlay && ramp.isRunning }

    private var isAudible: Bool { current != nil && player.timeControlStatus == .playing && player.rate > 0 }

    /// 来电时系统有时先把播放器停住，过一会儿才通知
    var wasJustStoppedBySystem: Bool { stoppedBySystemAt.map { $0.duration(to: .now) < .seconds(3) } ?? false }

    func play() {
        stoppedBySystemAt = nil
        wantsToPlay = true
        guard handover == nil else { return }
        // 停过以后，手里存着的是刚才的声音，连接多半也断了
        if let current, current.isLive, player.timeControlStatus == .paused, player.currentTime().seconds > 0 {
            return load(current.track, startMs: 0, autoplay: true)
        }
        // 停了很久再放时，连接多半已经断了，不能等到存着的放完才发现
        [current, next].forEach { $0?.loader?.revive(silentFor: patience.silence) }
        // 单曲循环是先跳回开头再播放，要接得上，不淡入
        if !isAudible || ramp.isRunning { fadeIn = fades.onPlay && seekTarget == nil ? fades.playIn : 0 }
        if pendingSeek == nil { startPlayer() }
        watchForStall()
    }

    func hold() { isHeld = true }

    func release() {
        guard isHeld else { return }
        isHeld = false
        if wantsToPlay, current != nil, handover == nil, pendingSeek == nil, seekTarget == nil { startPlayer() }
        // 从断点接着放的还没跳到位，上面不会开始放，也得看着
        watchForStall()
    }

    func pause() {
        wantsToPlay = false
        fadeIn = 0
        if handover != nil { return finishHandover() }
        stopWaitingForVocals()
        guard isAudible, fades.onPlay, fades.playOut > 0 else { return halt() }
        ramp.run(player, to: 0, over: fades.playOut * Double(player.volume)) { [weak self] in self?.halt() }
    }

    func stop() {
        handover = nil
        halt()
        discardSlots()
    }

    func seek(_ positionMs: Int64) {
        if current?.isLive == true { return }
        // 声音还没淡完就跳走，会漏出那边的一小段
        if isFadingOut { halt() }
        let time = CMTime(value: positionMs, timescale: 1000)
        guard let current, handover == nil, current.item.status == .readyToPlay else {
            pendingSeek = time
            return
        }
        perform(seek: time)
    }

    func setRate(_ value: Float) {
        rate = value
        player.defaultRate = value
        updatePitchAlgorithm()
        if player.rate != 0 { player.rate = value }
    }

    /// 变速时音调要不要跟着变，像唱片转快转慢
    func setPitchFollowsRate(_ value: Bool) {
        guard pitchFollowsRate != value else { return }
        pitchFollowsRate = value
        updatePitchAlgorithm()
    }

    private func updatePitchAlgorithm() { player.items().forEach { $0.audioTimePitchAlgorithm = pitchAlgorithm } }

    func apply(fades: FadeSettings) { self.fades = fades }

    var positionMs: Int64 {
        let time = pendingSeek ?? seekTarget ?? (handover == nil ? player.currentTime() : .zero)
        return time.isNumeric ? max(0, Int64(time.seconds * 1000)) : 0
    }

    /// 音效只在需要时才接进来；已经接上后改数值不用动播放器
    func apply(_ values: SoundTarget.Values) {
        sound.set(values)
        usesSound = !values.isNeutral
        shiftsPitch = values.semitones != 0
        remixesChannels = values.remixesChannels
        respread()
        // 播到一半拆掉会断一下，已经接上的留着当直通，下一首自然就没有了
        attachSound()
    }

    /// 播放页的背景要不要跟着声音动
    func follow(music: Bool) {
        guard followsMusic != music else { return }
        followsMusic = music
        attachSound()
    }

    /// 正听到的这一刻有多响，和上次来问以后有没有鼓点
    func pulse() -> SoundPulse.Moment {
        guard let current, player.timeControlStatus == .playing else { return .init() }
        let now = player.currentTime().seconds
        guard now.isFinite else { return .init() }
        let from = pulseSeen < now && now - pulseSeen < 0.5 ? pulseSeen : now - 0.03
        pulseSeen = now
        return current.pulse.moment(from: from, to: now)
    }

    /// 模组的效果链，空表示不要了
    func apply(chain: ChainRoom.Plan?) {
        sound.chains.publish(chain)
        usesChain = chain != nil
        respread()
        attachSound()
    }

    /// 有模组要听正在放的声音
    func listen(_ wanted: Bool) {
        guard isListening != wanted else { return }
        isListening = wanted
        [current, next].compactMap(\.self).forEach { $0.ear.listen(wanted) }
        attachSound()
    }

    /// 正听到的是哪一首的第几秒，没有声音时为空
    var heard: (ear: SoundEar, seconds: Double, speed: Float)? {
        guard let current, handover == nil, player.timeControlStatus == .playing else { return nil }
        let now = player.currentTime().seconds
        return now.isFinite ? (current.ear, now, player.rate) : nil
    }

    /// 声音要经过应用自己。锁着屏听时看不到背景，只为它的话就原样交给系统，更省电
    private var needsSound: Bool { usesSound || usesChain || isListening }

    private func attachSound() {
        for slot in [current, next].compactMap(\.self) where !slot.isLive && slot.bed == nil && ((needsSound || followsMusic) && (slot.item.audioMix == nil || shiftsPitch && !slot.shiftsPitch) || usesVocals && slot.format == nil) {
            attachSound(to: slot)
        }
    }

    // MARK: 空间音频

    /// 开关、耳机变了。正在放的这首要重新接一次，会顿一下
    func apply(renderer: SpatialRenderer) {
        guard self.renderer != renderer else { return }
        self.renderer = renderer
        respread()
        for slot in [current, next].compactMap(\.self) { slot.item.allowedAudioSpatializationFormats = formats(for: slot) }
    }

    /// 个人设置变了，正在放的接着就变
    func apply(taste: SpatialTaste) {
        knobs.set(taste)
        current?.stage?.wake()
        next?.stage?.wake()
    }

    /// 系统默认只铺开多声道的。应用已经渲染成给两只耳朵听的，系统再铺一遍会变糊；铺不开的歌还是双声道，让系统照它自己的来
    private func formats(for slot: Slot) -> AVAudioSpatializationFormats {
        if slot.bed != nil { return .multichannel }
        if slot.stage != nil { return [] }
        return renderer == .system ? .monoStereoAndMultichannel : slot.spatialization
    }

    /// 变调、卡拉 OK 和模组的效果链要拿原来的声音去算；单声道、左右互换和消除人声会把铺开的又混到一起。
    /// 和它们一起开着时放原来的声音
    private var canSpread: Bool { !shiftsPitch && !usesChain && !usesVocals && !remixesChannels }

    /// 接着处理环节时整体低 2 dB，用不上就拆掉。六声道的从头就是另一种条目，要换一份
    private func respread() {
        let wanted = canSpread ? renderer : .none
        guard spreading != wanted else { return }
        let before = spreading
        spreading = wanted
        if before == .system || wanted == .system { return remake() }
        for slot in [current, next].compactMap(\.self) where !slot.isLive {
            slot.stage?.set(isAllowed: wanted == .app)
            attachSound(to: slot, replacing: true)
        }
    }

    /// 换成该用的那种条目，从正在放的地方接着放
    private func remake() {
        guard let current, !current.isLive else { return }
        let following = next?.track
        nextFadeIn = 0
        load(current.track, startMs: positionMs, autoplay: wantsToPlay)
        if let following { enqueueNext(following) }
    }

    private func spreads(_ token: Int64, by renderer: SpatialRenderer) -> Bool { spreading == renderer && !stereoOnly.contains(token) }

    /// 正在放的这首是不是真的铺开了
    var isSpreading: Bool { isSpread(current) }
    var spreadsNext: Bool { isSpread(next) }
    private func isSpread(_ slot: Slot?) -> Bool { spreading != .none && slot.map { !stereoOnly.contains($0.token) } ?? true }

    private func makeStage(for slot: Slot) -> SpatialStage? {
        guard spreads(slot.token, by: .app), let format = slot.format else { return nil }
        return SpatialStage(
            source: slot.source, rate: format.rate, seconds: format.seconds, feed: slot.feed, knobs: knobs, placement: placement(of: slot.track), onUnfit: onUnfit(slot.token)
        )
    }

    private func makeBed(_ track: EngineTrack, _ source: SongSource) -> SpatialBed {
        SpatialBed(source: source, knobs: knobs, placement: placement(of: track), onUnfit: onUnfit(track.token))
    }

    /// 摆法有零点几兆，要用时才在后台读
    private func placement(of track: EngineTrack) -> @Sendable () -> Data? {
        { [placements, recording = track.recording] in recording.flatMap(placements.read) }
    }

    private func onUnfit(_ token: Int64) -> @Sendable () -> Void {
        { [weak self] in Task { @MainActor in self?.leaveStereo(token) } }
    }

    /// 刚算好摆法，正在放的这首马上换上，不用等下次播放
    func placed(_ recording: String) {
        for slot in [current, next].compactMap(\.self) where slot.recording == recording {
            slot.bed?.place()
            slot.stage?.place()
        }
    }

    private func leaveStereo(_ token: Int64) {
        guard let slot = slot(token), !stereoOnly.contains(token) else { return }
        keepStereo(token)
        if slot.bed == nil { return attachSound(to: slot, replacing: true) }
        if token == current?.token { remake() } else { enqueueNext(slot.track) }
    }

    /// 这首放原来的声音。别的已经不会再放了
    private func keepStereo(_ token: Int64) { stereoOnly = stereoOnly.intersection([current, next].compactMap { $0?.token }).union([token]) }

    private func slot(_ token: Int64) -> Slot? { [current, next].compactMap(\.self).first { $0.token == token } }

    private func change(_ token: Int64, _ edit: (inout Slot) -> Void) {
        if current?.token == token { edit(&current!) } else if next?.token == token { edit(&next!) }
    }

    // MARK: 人声分离

    func attach(vocals: VocalWorker) { self.vocals = vocals }

    /// `waits` 为假时照常开始放，不等人声
    func apply(vocals gains: NeriVocalGains, waits: Bool) {
        vocalTarget.set(gains)
        waitsForVocals = waits
        if !waits { finishWaitingForVocals() }
        guard usesVocals != gains.enabled else { return }
        usesVocals = gains.enabled
        respread()
        attachSound()
        publishVocalSongs()
    }

    private func publishVocalSongs() {
        guard let vocals else { return }
        var songs: [VocalWorker.Song] = []
        for slot in [current, next].compactMap(\.self) {
            // 关掉以后也说一声还在放哪首，算好的留着，再打开接着用
            guard let format = slot.format else { break }
            songs.append(.init(token: slot.token, source: slot.source, rate: format.rate, seconds: format.seconds, feed: slot.feed))
        }
        vocals.set(songs: songs)
    }

    /// 正在放的这一首的声音，给歌词对齐另外读一份。还没打开时为空
    func sound(of songKey: String) -> PlayingSound? {
        guard let current, current.songKey == songKey, current.item.status == .readyToPlay else { return nil }
        let seconds = current.item.duration.seconds
        return seconds.isFinite && seconds > 0 ? PlayingSound(source: current.source, seconds: seconds, recording: current.recording) : nil
    }

    private var lacksVocals: Bool {
        guard usesVocals, waitsForVocals, let current, !current.isLive else { return false }
        return current.feed.lacks(positionMs, seconds: 1)
    }

    /// 人声还没好就先不出声，免得开头漏一句原唱。最多等两秒半，再久就先放原声
    private func holdsForVocals() -> Bool {
        if vocalWait != nil { return true }
        guard lacksVocals else { return false }
        vocalWait = Task { [weak self] in
            for _ in 0..<52 {
                try? await Task.sleep(for: .milliseconds(50))
                guard !Task.isCancelled, let self else { return }
                if !self.lacksVocals { break }
            }
            self?.finishWaitingForVocals()
        }
        reportBuffering()
        return true
    }

    /// 播放器可能是被我们停住的，对外都说在缓冲
    private func reportBuffering() {
        guard let current, reported.map({ $0 != (current.token, .waitingToPlayAtSpecifiedRate) }) ?? true else { return }
        reported = (current.token, .waitingToPlayAtSpecifiedRate)
        delegate?.engine(self, token: current.token, playing: false, buffering: true)
    }

    private func finishWaitingForVocals() {
        guard vocalWait != nil else { return }
        stopWaitingForVocals()
        if wantsToPlay, pendingSeek == nil, seekTarget == nil { startPlayer(isReady: true) }
        watchForStall()
    }

    private func stopWaitingForVocals() {
        vocalWait?.cancel()
        vocalWait = nil
    }

    /// `replacing` 为真时换掉已经接好的，什么都不需要了就拆掉
    private func attachSound(to slot: Slot, replacing: Bool = false) {
        // 六声道的一开始就接好了
        guard slot.bed == nil else { return }
        let target = sound, key = slot.songKey, origin = slot.origin, token = slot.token, feed = slot.feed, pulse = slot.pulse, ear = slot.ear
        Task { [weak self, weak item = slot.item] in
            guard let track = try? await item?.asset.loadTracks(withMediaType: .audio).first else { return }
            // 等轨道信息期间可能已经关掉音效、换了歌，或者另一次调用已经接好
            guard let self, let item, self.needsSound || self.usesVocals || self.followsMusic || self.spreading == .app || replacing else { return }
            if self.usesVocals || self.spreading == .app { await self.readFormat(of: track, token: token) }
            let withPitch = self.shiftsPitch
            guard let known = self.slot(token), replacing || item.audioMix == nil || withPitch && !known.shiftsPitch else { return }
            let stage = self.makeStage(for: known)
            // 采样率太高、不知道多长的铺不开，也就不用替它算
            if stage == nil, self.spreads(token, by: .app) { self.keepStereo(token) }
            known.stage?.retire()
            guard stage != nil || self.needsSound || self.usesVocals || self.followsMusic else {
                self.change(token) { $0.stage = nil }
                self.slot(token).map { item.allowedAudioSpatializationFormats = self.formats(for: $0) }
                return item.audioMix = nil
            }
            item.audioMix = SoundTap.makeMix(
                for: track.trackID, target: target, origin: origin, vocals: feed, pulse: pulse, ear: ear, shiftsPitch: withPitch, prior: self.loudness[key],
                spatial: stage.map(SoundTap.Spatial.stage) ?? .none
            ) { [weak self] measured in
                DispatchQueue.main.async { self?.loudness.record(key, measured) }
            }
            self.change(token) { ($0.shiftsPitch, $0.stage) = (withPitch, stage) }
            self.slot(token).map { item.allowedAudioSpatializationFormats = self.formats(for: $0) }
            guard let stage else { return }
            feed.watch()
            stage.wake()
        }
    }

    private func readFormat(of track: AVAssetTrack, token: Int64) async {
        guard let format = try? await track.load(.formatDescriptions).first, let layout = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee,
              let duration = try? await track.asset?.load(.duration), duration.isNumeric else { return }
        let known = (rate: Int(layout.mSampleRate), seconds: duration.seconds)
        if current?.token == token { current?.format = known } else if next?.token == token { next?.format = known }
        publishVocalSongs()
    }

    /// 系统媒体服务重启后旧播放器全部失效，只能重建
    func rebuildAfterMediaServicesReset() {
        let token = current?.token
        ramp.cancel()
        handover = nil
        discardSlots()
        teardownPlayer()
        player = QueueEngine.makePlayer()
        configurePlayer()
        if let token { delegate?.engine(self, didFail: token, message: "media services were reset", isNetwork: false) }
    }

    /// 自动化检查时不出声
    func setMutedForTesting() { player.isMuted = true }

    var volumeForTesting: Float { player.volume }
    var stageForTesting: SpatialStage? { current?.stage }
    var bedForTesting: SpatialBed? { current?.bed }
    var spatializationForTesting: AVAudioSpatializationFormats? { current?.item.allowedAudioSpatializationFormats }

    // MARK: 条目

    private func makeSlot(_ track: EngineTrack) -> Slot {
        var loader: StreamLoader?
        var cached: StreamCache.Hold?
        let asset: AVURLAsset
        let audio: SongSource
        var isLive = false
        switch track.location {
        case .live(let url):
            isLive = true
            audio = .file(url)
            asset = AVURLAsset(url: url)
        case .file(let url):
            audio = .file(url)
            asset = AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        case .stream(let source):
            if let file = cache.hold(key: source.key) {
                cached = file
                audio = .file(file.url, key: source.key)
                asset = AVURLAsset(url: file.url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
            } else {
                let created = StreamLoader(source: source, cache: cache, network: network)
                loader = created
                audio = .stream(created)
                asset = created.makeAsset()
            }
        }
        let bed = !isLive && spreads(track.token, by: .system) ? makeBed(track, audio) : nil
        let item = AVPlayerItem(asset: bed?.makeAsset() ?? asset)
        item.audioTimePitchAlgorithm = pitchAlgorithm
        // 调用的地方随后就把它存进 current 或 next，等轨道信息读出来时已经找得到
        let slot = Slot(track: track, item: item, loader: loader, cached: cached, source: audio, feed: VocalFeed(target: vocalTarget), bed: bed, spatialization: item.allowedAudioSpatializationFormats)
        item.allowedAudioSpatializationFormats = formats(for: slot)
        slot.ear.listen(isListening)
        guard !slot.isLive else { return slot }
        if let bed {
            // 轨道的号码是自己定的，不用等它打开，一开始放就接好了
            item.audioMix = SoundTap.makeMix(
                for: SpatialBed.trackID, target: sound, origin: slot.origin, vocals: slot.feed, pulse: slot.pulse, ear: slot.ear, shiftsPitch: false, prior: loudness[slot.songKey], spatial: .bed(bed)
            ) { [weak self, key = slot.songKey] measured in
                DispatchQueue.main.async { self?.loudness.record(key, measured) }
            }
            return slot
        }
        if needsSound || usesVocals || spreads(slot.token, by: .app) || followsMusic && UIApplication.shared.applicationState != .background { attachSound(to: slot) }
        return slot
    }

    /// 原速时不做变调处理；变速时用音乐友好的算法
    private var pitchAlgorithm: AVAudioTimePitchAlgorithm {
        rate == 1 ? .timeDomain : pitchFollowsRate ? .varispeed : .spectral
    }

    private func discardSlots() {
        forgetSlots()
        player.removeAllItems()
    }

    private func forgetSlots() {
        current?.statusObservation?.invalidate()
        next?.statusObservation?.invalidate()
        [current, next].forEach { $0?.retire() }
        current = nil
        next = nil
        pendingSeek = nil
        seekTarget = nil
        seekGeneration += 1
        stopWaitingForVocals()
        publishVocalSongs()
    }

    private func promoteNext() {
        current?.statusObservation?.invalidate()
        current?.retire()
        current = next
        next = nil
        current?.stage?.wake()
        pendingSeek = nil
        seekTarget = nil
        seekGeneration += 1
        stopWaitingForVocals()
        publishVocalSongs()
        player.actionAtItemEnd = .pause
        observeStatus()
    }

    private func observeStatus() {
        guard let item = current?.item, let token = current?.token else { return }
        current?.statusObservation?.invalidate()
        current?.statusObservation = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            let status = item.status
            let error = item.error
            DispatchQueue.main.async { self?.currentStatusChanged(token: token, status: status, error: error) }
        }
    }

    private func observeNextStatus() {
        guard let item = next?.item, let token = next?.token else { return }
        next?.statusObservation = item.observe(\.status) { [weak self] item, _ in
            guard item.status == .failed else { return }
            let error = item.error
            DispatchQueue.main.async {
                guard let self, let next = self.next, next.token == token else { return }
                self.report(next, failedWith: error)
            }
        }
    }

    private func currentStatusChanged(token: Int64, status: AVPlayerItem.Status, error: (any Error)?) {
        guard let current, current.token == token else { return }
        switch status {
        case .readyToPlay:
            if let target = pendingSeek {
                pendingSeek = nil
                perform(seek: target)
            }
            // 直播没有总时长，去读会一直等
            guard !current.isLive else { return }
            // 六声道是自己铺的，要说歌本来的
            Task { [weak self, asset = current.item.asset, original = current.bed?.details ?? current.loader?.details] in
                let details = if let original { original } else { await AudioDetails.read(asset) }
                guard let details, let self, self.current?.token == token else { return }
                self.delegate?.engine(self, token: token, didRead: details)
            }
        case .failed:
            report(current, failedWith: error)
        default:
            break
        }
    }

    private func report(_ slot: Slot, failedWith error: (any Error)?) {
        if let key = slot.cached?.key { cache.discard(key: key) }
        let isNetwork = slot.loader?.failedOnNetwork == true || error.map(isNetworkTrouble) == true
        delegate?.engine(self, didFail: slot.token, message: error.map(errorTrail) ?? "unknown", isNetwork: isNetwork)
    }

    private func perform(seek time: CMTime) {
        seekGeneration += 1
        let generation = seekGeneration
        seekTarget = time
        stopWaitingForVocals()
        if let current, usesVocals {
            current.feed.pin(Int64(time.seconds * 1000))
            vocals?.moved()
            // 那边的人声还没有，先停住，到位后等它
            if player.rate != 0, lacksVocals { player.pause() }
        } else if let current, let stage = current.stage {
            current.feed.pin(Int64(time.seconds * 1000))
            stage.wake()
        }
        // 之前那一处要不来，和要去的地方没有关系
        current?.loader?.forgetFailure()
        player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            DispatchQueue.main.async {
                guard let self, self.seekGeneration == generation else { return }
                self.seekTarget = nil
                self.current?.feed.land()
                if self.wantsToPlay, self.player.timeControlStatus == .paused { self.startPlayer() }
                self.reportProgress()
            }
        }
        watchForStall()
    }

    private func startPlayer(isReady: Bool = false) {
        guard !isHeld, handover == nil, isReady || !holdsForVocals() else { return }
        player.defaultRate = rate
        ramp.cancel()
        if fadeIn == 0 { player.volume = 1 } else if !isAudible { player.volume = 0 }
        player.play()
        current?.stage?.wake()
        fadeInIfPlaying()
        watchForStall()
    }

    // MARK: 看门狗

    private var isWaitingForSound: Bool {
        current != nil && wantsToPlay && !isHeld && handover == nil && vocalWait == nil && player.timeControlStatus != .playing
    }

    /// 后面的数据要不来时，系统播放器有时既不报错也不再要，会一直等下去。
    /// 没有声音的时候隔一会儿看一眼，看出来没指望了就当成放不了，由核心换个地址从断开的地方接着放
    private func watchForStall() {
        guard watchdog == nil, isWaitingForSound else { return }
        watchdog = Task { [weak self, patience] in
            var watch = StallWatch(patience: patience)
            while true {
                try? await Task.sleep(for: patience.tick)
                guard let self, !Task.isCancelled else { return }
                guard self.isWaitingForSound, let current = self.current else { return self.watchdog = nil }
                // 跳转和从断点接着放时播放器是停着的，自己不会说在等
                self.reportBuffering()
                let verdict = watch.look(self.signs(of: current))
                switch verdict {
                case .waiting: current.loader?.revive(silentFor: patience.silence)
                case .ready: self.player.playImmediately(atRate: self.rate)
                case .lost, .stuck:
                    self.watchdog = nil
                    return self.giveUp(on: current, verdict)
                }
            }
        }
    }

    private func signs(of slot: Slot) -> StallWatch.Signs {
        let now = player.currentTime().seconds, supply = slot.loader?.supply
        let loaded = slot.item.loadedTimeRanges.map(\.timeRangeValue)
        // 正要跳去的地方有没有声音，要等跳到了才知道
        let isSettled = pendingSeek == nil && seekTarget == nil && now.isFinite
        let here = isSettled ? loaded.first { $0.start.seconds <= now + 0.1 && now < $0.end.seconds } : nil
        return StallWatch.Signs(
            token: slot.token, position: now.isFinite ? now : 0, bufferedTo: loaded.last?.end.seconds ?? 0, ahead: here.map { $0.end.seconds - now } ?? 0,
            received: supply?.received ?? 0, isReady: slot.item.status == .readyToPlay, isAbandoned: supply?.isAbandoned ?? false
        )
    }

    private func giveUp(on slot: Slot, _ verdict: StallWatch.Verdict) {
        // 平时一秒报一次，这里要从断开的地方接着放，差一点就会重复一小段
        reportProgress()
        let reason = slot.loader?.failureReason.map { ": \($0)" } ?? ""
        // 卡死不是这首歌的错，换一首也一样，按断网处理会停在原地过一会儿再试
        let isNetwork = verdict == .stuck || slot.loader?.failedOnNetwork == true
        delegate?.engine(self, didFail: slot.token, message: (verdict == .lost ? "buffer lost" : "stuck") + reason, isNetwork: isNetwork)
    }

    private func fadeInIfPlaying() {
        guard fadeIn > 0, wantsToPlay, handover == nil, player.timeControlStatus == .playing else { return }
        ramp.run(player, to: 1, over: fadeIn * Double(1 - player.volume))
        fadeIn = 0
    }

    // MARK: 播放器事件

    private static func makePlayer() -> AVQueuePlayer {
        #if targetEnvironment(simulator)
        let player = QuietPlayer()
        player.volume = 1
        return player
        #else
        return AVQueuePlayer()
        #endif
    }

    private func configurePlayer() {
        player.allowsExternalPlayback = false
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .pause
        observations = [
            player.observe(\.timeControlStatus) { [weak self] _, _ in
                DispatchQueue.main.async { self?.reportPlayback() }
            },
            player.observe(\.currentItem) { [weak self] _, _ in
                DispatchQueue.main.async { self?.currentItemChanged() }
            }
        ]
        // 每秒一次足够驱动进度和歌词校准，更密只会白白唤醒
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 1), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.reportProgress() }
        }
        let center = NotificationCenter.default
        notificationTokens = [
            center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
                let item = note.object.map { ObjectIdentifier($0 as AnyObject) }
                MainActor.assumeIsolated { self?.itemEnded(item) }
            },
            center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
                let item = note.object.map { ObjectIdentifier($0 as AnyObject) }
                let error = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? any Error
                MainActor.assumeIsolated { self?.itemFailed(item, error) }
            }
        ]
    }

    private func teardownPlayer() {
        observations.forEach { $0.invalidate() }
        observations = []
        if let timeObserver { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        notificationTokens.forEach(NotificationCenter.default.removeObserver)
        notificationTokens = []
    }

    private func currentItemChanged() {
        guard let next, player.currentItem === next.item else { return }
        promoteNext()
        // 按了暂停，声音还没淡完就到了下一首：到此为止，下一首不能响
        if !wantsToPlay { halt() }
        // 网络慢、下一首又只缓存了一部分时，系统偶尔会把上一首放过的时长算进来，从中间开始放
        if player.currentTime().seconds > 1 { perform(seek: .zero) }
        delegate?.engine(self, didAdvanceTo: next.token)
        reportPlayback()
    }

    private func itemEnded(_ item: ObjectIdentifier?) {
        // 接着有下一首时由 currentItemChanged 处理
        guard let current, item == ObjectIdentifier(current.item), next == nil else { return }
        // 自己放完的，接上的歌不淡入
        nextFadeIn = 0
        delegate?.engine(self, didEnd: current.token)
    }

    private func itemFailed(_ item: ObjectIdentifier?, _ error: (any Error)?) {
        guard let current, item == ObjectIdentifier(current.item) else { return }
        report(current, failedWith: error)
    }

    private func reportPlayback() {
        guard let current, handover == nil else { return }
        watchForStall()
        let status = player.timeControlStatus
        // 卡久了后台会歇着，缓冲好以后是播放器自己接着放的
        if status == .playing { current.stage?.wake() }
        // 已经按了暂停，淡完之前卡一下、又接上，都不用说出去
        if status != .paused, isFadingOut { return }
        fadeInIfPlaying()
        if let reported, reported == (current.token, status) { return }
        // 换歌和放到结尾时会短暂停一下，不是用户按的暂停，不通知出去
        if status == .paused, wantsToPlay, isHeld || vocalWait != nil || isTransient { return }
        vocals?.set(isPlaying: status != .paused)
        reported = (current.token, status)
        switch status {
        case .playing:
            delegate?.engine(self, token: current.token, playing: true, buffering: false)
        case .waitingToPlayAtSpecifiedRate:
            delegate?.engine(self, token: current.token, playing: false, buffering: true)
        default:
            if wantsToPlay { stoppedBySystemAt = .now }
            wantsToPlay = false
            delegate?.engine(self, token: current.token, playing: false, buffering: false)
        }
    }

    private var isTransient: Bool {
        guard let item = current?.item, item.status == .readyToPlay, pendingSeek == nil, seekTarget == nil else { return true }
        let duration = item.duration
        return duration.isNumeric && (duration - player.currentTime()).seconds < 0.5
    }

    private func reportProgress() {
        guard let current, handover == nil, seekTarget == nil, pendingSeek == nil else { return }
        let duration = current.item.duration
        delegate?.engine(
            self, token: current.token, position: positionMs,
            duration: duration.isNumeric ? Int64(duration.seconds * 1000) : 0
        )
    }
}

/// 只留错误域和编号，一层层往里展开；地址里可能带凭据，不能进日志
nonisolated func errorTrail(_ error: any Error) -> String {
    var parts: [String] = []
    var next: NSError? = error as NSError
    while let current = next, parts.count < 5 {
        parts.append("\(current.domain) \(current.code)")
        next = current.userInfo[NSUnderlyingErrorKey] as? NSError
    }
    return parts.joined(separator: " < ")
}
