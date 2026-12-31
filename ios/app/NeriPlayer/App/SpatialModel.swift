import AVFoundation
import Observation

/// 空间音频：提前算好每首歌的摆法，戴着支持的耳机时按它把立体声铺成 5.1，再由系统放到周围
@Observable
final class SpatialModel {
    /// iOS 27 起，系统才让应用把立体声歌变成多声道
    static var isSupported: Bool { if #available(iOS 27, *) { true } else { false } }

    let store = SpatialStore()
    /// 正接着的耳机现在能放
    private(set) var isPlayable = PlaybackBridge.canSpread
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private let bridge: PlaybackBridge

    init(settings: AppSettings, bridge: PlaybackBridge) {
        (self.settings, self.bridge) = (settings, bridge)
        bridge.onSpreadChanged = { [weak self] now in
            self?.isPlayable = now
            self?.apply()
        }
        apply()
    }

    /// 正在放的这首刚算好
    func placed(_ recording: String) { bridge.placed(recording) }

    func apply() {
        let isOn = settings.preparing.spreadsSound && Self.isSupported
        // 告诉系统会有多声道的声音，耳机才会按空间音频来放
        if isOn { try? AVAudioSession.sharedInstance().setSupportsMultichannelContent(true) }
        bridge.apply(placements: isOn && isPlayable ? store : nil)
    }
}
