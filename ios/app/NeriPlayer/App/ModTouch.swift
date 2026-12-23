import CoreHaptics
import UIKit

/// 模组让手机震动。用户在系统里关掉触感反馈时由系统拦下
enum ModTouch {
    /// 平板没有震动马达
    nonisolated static let isAvailable = CHHapticEngine.capabilitiesForHardware().supportsHaptics
    private static var engine: CHHapticEngine?

    static func play(_ preset: String) {
        switch preset {
        case "tick": UISelectionFeedbackGenerator().selectionChanged()
        case "confirm": UINotificationFeedbackGenerator().notificationOccurred(.success)
        case "heavy": UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
        default: UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        }
    }

    /// 震、停、震……各多少毫秒
    static func play(_ pattern: [Double]) {
        var events: [CHHapticEvent] = [], start = 0.0
        for (index, millis) in pattern.enumerated() {
            if index.isMultiple(of: 2) { events.append(CHHapticEvent(eventType: .hapticContinuous, parameters: [], relativeTime: start / 1000, duration: millis / 1000)) }
            start += millis
        }
        do {
            let engine = try engine ?? CHHapticEngine()
            // 只要震动，别的应用的声音不受影响
            engine.playsHapticsOnly = true
            engine.isAutoShutdownEnabled = true
            self.engine = engine
            try engine.start()
            try engine.makePlayer(with: CHHapticPattern(events: events, parameters: [])).start(atTime: CHHapticTimeImmediate)
        } catch {
            engine = nil
            AppLog.app.error("vibration failed: \(error.localizedDescription, privacy: .public)")
        }
    }
}
