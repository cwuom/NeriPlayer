import AVFoundation
import NeriCore
import UIKit

/// 把手机的几样状态告诉模组：声音从哪里出来、现在的音质、音量、充电和省电。
/// 只说种类，不说设备的名字；音量和充电只在有模组要听时才盯着
final class ModDevice {
    private let facts: ModDeviceFacts
    private var needs: NeriCore.Subscription?
    private var volume: NSKeyValueObservation?
    private var power: [any NSObjectProtocol] = []

    init(facts: ModDeviceFacts, bridge: PlaybackBridge) {
        self.facts = facts
        bridge.followOutput { [facts] in facts.outputChanged(kind: $0.route.modKind) }
        needs = facts.observeNeeds { [weak self] needs in MainActor.assumeIsolated { self?.follow(needs) } }
    }

    private func follow(_ needs: ModNeeds) {
        if needs.volume, volume == nil {
            volume = AVAudioSession.sharedInstance().observe(\.outputVolume, options: [.initial, .new]) { [facts] session, _ in facts.volumeChanged(value: Double(session.outputVolume)) }
        } else if !needs.volume {
            volume = nil
        }
        guard needs.power == power.isEmpty else { return }
        UIDevice.current.isBatteryMonitoringEnabled = needs.power
        if needs.power {
            power = [UIDevice.batteryStateDidChangeNotification, .NSProcessInfoPowerStateDidChange].map {
                NotificationCenter.default.addObserver(forName: $0, object: nil, queue: .main) { [weak self] _ in MainActor.assumeIsolated { self?.tellPower() } }
            }
            tellPower()
        } else {
            power.forEach(NotificationCenter.default.removeObserver)
            power = []
        }
    }

    private func tellPower() {
        facts.powerChanged(isCharging: [.charging, .full].contains(UIDevice.current.batteryState), savesPower: ProcessInfo.processInfo.isLowPowerModeEnabled)
    }
}

extension SoundOutput.Route {
    /// 和安卓给模组的说法一样
    var modKind: String {
        switch self {
        case .speaker: "speaker"
        case .wired: "wired"
        case .bluetooth: "bluetooth"
        case .usb: "usb"
        default: "other"
        }
    }
}
