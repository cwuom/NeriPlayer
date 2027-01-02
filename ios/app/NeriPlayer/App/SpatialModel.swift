import Foundation
import NeriCore
import Observation

/// 空间音频：按每首歌的摆法把立体声铺到四周，戴着耳机时才用。没有摆法的边放边算。
/// 默认铺成六声道交给系统，能跟着头转；也可以由应用自己渲染
@Observable
final class SpatialModel {
    /// 单独调人声和乐器的几项，现在能不能用。没有拆开的歌，调它们什么也不会变
    enum Parts: Equatable {
        case ready
        /// 没有在放歌
        case silent
        /// 没戴耳机，或者给别的音效让开了
        case inactive
        case waiting
        case computing
        case plain
        case impossible
        case downloading
        case failed
    }

    let store: SpatialStore
    let installer: ModelInstaller<SpatialNetwork>
    @ObservationIgnored let maker: SpatialMaker
    /// 连着 Wi-Fi 时另外取一份最低音质的，两条规矩都和预处理一样
    @ObservationIgnored var isFree: () -> Bool = { false }
    @ObservationIgnored var fetching: (Song) -> SongAudio? = { _ in nil }
    private(set) var route = PlaybackBridge.ears
    private var routeName = PlaybackBridge.outputName
    private var headphones = HeadphoneList()
    /// 正在放的真的铺开了；没在放时看现在这样放起来会不会铺开。音效里和它冲突的几项这时要暂停
    private(set) var isInEffect = false
    @ObservationIgnored private lazy var placer = SpatialPlacer(maker: maker, installer: installer, wakeup: wakeup) { [weak self] in
        self?.isFree() == true
    } onPlaced: { [bridge] in bridge.placed($0) }
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private let bridge: PlaybackBridge
    @ObservationIgnored private let player: PlayerModel
    @ObservationIgnored private let cache: StreamCache
    @ObservationIgnored private let wakeup: Wakeup
    /// 真的放起来过的那首。刚打开应用还没点播放时，上次的歌不算
    @ObservationIgnored private var started: String?

    init(
        settings: AppSettings, bridge: PlaybackBridge, player: PlayerModel, cache: StreamCache, wakeup: Wakeup, store: SpatialStore = SpatialStore(),
        installer: ModelInstaller<SpatialNetwork> = .spatial()
    ) {
        (self.settings, self.bridge, self.player, self.cache, self.wakeup) = (settings, bridge, player, cache, wakeup)
        (self.store, self.installer) = (store, installer)
        maker = SpatialMaker(store: store)
        Task.detached(priority: .utility) { store.dropOutdated() }
        headphones.learn(route)
        bridge.onEarsChanged = { [weak self] now in
            self?.route = now
            self?.routeName = PlaybackBridge.outputName
            self?.headphones.learn(now)
            self?.apply()
        }
        bridge.onSongsChanged = { [weak self] in
            self?.follow()
            wakeup.ring()
        }
        installer.onChange = { wakeup.ring() }
        player.trackObservers.append { [weak self] in self?.follow() }
        apply()
    }

    /// 正接着的是耳机
    var isPlayable: Bool { headphones.contains(route) }

    /// 连着蓝牙，要用户说是不是耳机。系统已经说了的不用问
    var needsAnswer: Bool { if case .bluetooth(_, false) = route { true } else { false } }

    var isHeadphones: Bool {
        get { isPlayable }
        set {
            headphones.set(route, newValue)
            apply()
        }
    }

    /// 正戴着的耳机叫什么，没戴时为空
    var headphonesName: String? { isPlayable ? routeName : nil }

    /// 正戴着的这副耳机的调整，改了正在放的歌立刻跟着变
    var taste: SpatialTaste {
        get { settings.preparing.taste(for: isPlayable ? route.key : nil) }
        set {
            guard newValue != taste else { return }
            settings.preparing.set(newValue, for: isPlayable ? route.key : nil)
            apply()
        }
    }

    /// 量好了头有多大
    func set(head: Float) {
        settings.preparing.set(head: head)
        apply()
    }

    /// 耳机在系统里的空间音频开着
    var isSystemOn: Bool { if case .bluetooth(_, true) = route { true } else { false } }

    private var renderer: SpatialRenderer { settings.preparing.renderer(hasHeadphones: isPlayable, isSystemOn: isSystemOn) }

    /// 预处理刚算好一首，正在放的就是它的话马上用上
    func placed(_ recording: String) {
        bridge.placed(recording)
        wakeup.ring()
    }

    func apply() {
        bridge.apply(renderer: renderer, taste: taste)
        follow()
    }

    /// 用户拨了开关。打开时把模型也下好，只有不到 1 MB；没下完又关掉就停下
    func switched() {
        if settings.preparing.spreadsSound { installer.install() } else { installer.cancel() }
        apply()
    }

    // MARK: 边放边算

    var parts: Parts { Self.parts(way: taste.way, phase: placer.phase, model: installer.state, isInEffect: isInEffect) }

    static func parts(way: SpatialTaste.Way, phase: SpatialPlacer.Phase?, model: ModelInstallState, isInEffect: Bool) -> Parts {
        if way == .plain { return .plain }
        return switch phase {
        case .placed(let isPlain): isPlain && way == .auto ? .plain : .ready
        case .computing: .computing
        case .impossible: .impossible
        case .waiting: lacking(model) ?? .waiting
        case nil: lacking(model) ?? (isInEffect ? .silent : .inactive)
        }
    }

    /// 还没有模型，正在等它
    private static func lacking(_ model: ModelInstallState) -> Parts? {
        if case .failed = model { .failed } else { model.isBusy ? .downloading : nil }
    }

    private func follow() {
        if isInEffect != bridge.isSpreading { isInEffect.toggle() }
        guard isInEffect, let song = player.song else { return placer.stop() }
        if player.isAdvancing { started = song.key }
        let now = started == song.key ? player.controller.current.stream.map { track(song, $0) } : nil
        placer.follow(now, next: bridge.spreadsNext ? bridge.enqueued.map { track($0.song, $0.stream) } : nil)
    }

    private func track(_ song: Song, _ stream: ResolvedStream) -> SpatialPlacer.Track {
        let recording = RecordingID.name(of: song, playing: stream)
        // 同一首歌中途可能换了来源，播放器里的不是这份录音就不能拿来算
        let playing = { [bridge] in bridge.sound(of: song).flatMap { $0.recording == recording ? $0 : nil } }
        return .init(recording: recording, listed: Double(song.durationMs) / 1000) { playing()?.seconds } whole: { [weak self] in
            try await self?.whole(stream, playing()?.source)
        } fetch: { [weak self] in
            guard let audio = self?.fetching(song) else { throw SongAudio.Trouble.unreachable }
            do {
                // 下载好的可能换过来源，不是同一份录音
                guard await audio.recording() == recording else { throw SongAudio.Trouble.unreachable }
                let (source, seconds) = try await audio.get()
                return WholeSound(source: source, seconds: seconds, done: audio.close)
            } catch {
                audio.close()
                throw error
            }
        }
    }

    /// 听播放器正在放的那一份，中途换过音质也跟着换。缓存里的要握着，不然会被清理掉
    private func whole(_ stream: ResolvedStream, _ source: SongSource?) async throws -> WholeSound? {
        let (file, key): (URL?, String?) = switch source {
        case .file(let url, let key): (url, key)
        case .stream(let loader): (nil, loader.key)
        case nil: stream.isLocalFile ? (URL(filePath: stream.url), nil) : (nil, stream.cacheKey)
        }
        let kept = key.flatMap { cache.hold(key: $0) }
        guard let url = kept?.url ?? file else { return nil }
        return WholeSound(source: .file(url, key: key), seconds: try await SongAudio.measure(url)) { withExtendedLifetime(kept) {} }
    }
}

/// 哪些蓝牙设备是耳机：用户说过的，和自己说过支持空间音频的。只记在本机
struct HeadphoneList {
    private static let key = "spatial.headphones"
    private let defaults: UserDefaults
    private var known: Set<String>

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        known = Set(defaults.stringArray(forKey: Self.key) ?? [])
    }

    func contains(_ route: EarRoute) -> Bool {
        switch route {
        case .none: false
        case .headphones: true
        case .bluetooth(let id, let isSpatial): isSpatial || known.contains(id)
        }
    }

    /// 在控制中心关掉耳机自带的空间音频以后，系统就不再说它支持，要先记住
    mutating func learn(_ route: EarRoute) {
        if case .bluetooth(_, true) = route { set(route, true) }
    }

    mutating func set(_ route: EarRoute, _ isHeadphones: Bool) {
        guard case .bluetooth(let id, _) = route, known.contains(id) != isHeadphones else { return }
        if isHeadphones { known.insert(id) } else { known.remove(id) }
        defaults.set(known.sorted(), forKey: Self.key)
    }
}
