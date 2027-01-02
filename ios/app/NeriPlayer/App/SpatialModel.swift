import Foundation
import Observation

/// 空间音频：提前算好每首歌的摆法，戴着耳机时按它把立体声铺到四周，算成两只耳朵听到的声音
@Observable
final class SpatialModel {
    let store = SpatialStore()
    /// 算摆法要先听出人声在哪
    let installer = ModelInstaller.voice()
    private(set) var route = PlaybackBridge.ears
    private var headphones = HeadphoneList()
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private let bridge: PlaybackBridge

    init(settings: AppSettings, bridge: PlaybackBridge) {
        (self.settings, self.bridge) = (settings, bridge)
        Task.detached(priority: .utility) { [store] in store.dropOutdated() }
        headphones.learn(route)
        bridge.onEarsChanged = { [weak self] now in
            self?.route = now
            self?.headphones.learn(now)
            self?.apply()
        }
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

    /// 正在放的这首刚算好
    func placed(_ recording: String) { bridge.placed(recording) }

    func apply() { bridge.apply(placements: settings.preparing.spreadsSound && isPlayable ? store : nil) }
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
