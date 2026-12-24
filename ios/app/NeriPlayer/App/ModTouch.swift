import CoreHaptics
import NeriCore

/// 模组让手机震动。用户在系统里关掉触感反馈时由系统拦下
enum ModTouch {
    /// 平板没有震动马达
    nonisolated static let isAvailable = CHHapticEngine.capabilitiesForHardware().supportsHaptics
    private static var engine: CHHapticEngine?

    static func play(_ beats: [ModBuzzBeat]) {
        do {
            let engine = try engine ?? CHHapticEngine()
            // 只要震动，别的应用的声音不受影响
            engine.playsHapticsOnly = true
            engine.isAutoShutdownEnabled = true
            self.engine = engine
            try engine.start()
            try engine.makePlayer(with: pattern(beats)).start(atTime: CHHapticTimeImmediate)
        } catch {
            engine = nil
            AppLog.app.error("vibration failed: \(error.localizedDescription, privacy: .public)")
        }
    }

    static func pattern(_ beats: [ModBuzzBeat]) throws -> CHHapticPattern {
        var events: [CHHapticEvent] = [], curves: [CHHapticParameterCurve] = []
        for beat in beats {
            let start = Double(beat.atMs) / 1000, length = Double(beat.millis) / 1000
            let look = [
                CHHapticEventParameter(parameterID: .hapticIntensity, value: Float(beat.strength)), CHHapticEventParameter(parameterID: .hapticSharpness, value: Float(beat.sharpness))
            ]
            events.append(
                length > 0 ? CHHapticEvent(eventType: .hapticContinuous, parameters: look, relativeTime: start, duration: length)
                    : CHHapticEvent(eventType: .hapticTransient, parameters: look, relativeTime: start)
            )
            curves += curve(.hapticIntensityControl, beat.shape.map { (Double($0.atMs) / 1000, Float($0.strength)) }, from: start)
            // 清脆程度的控制是加上去的，不是乘
            curves += curve(.hapticSharpnessControl, beat.shape.map { (Double($0.atMs) / 1000, Float($0.sharpness - beat.sharpness)) }, from: start)
        }
        // 控制值对整段都管用。画过曲线以后，后面的那一下要恢复原样
        for beat in beats where beat.shape.isEmpty && !curves.isEmpty {
            let start = Double(beat.atMs) / 1000
            curves += [CHHapticParameterCurve(parameterID: .hapticIntensityControl, controlPoints: [.init(relativeTime: 0, value: 1)], relativeTime: start)]
            curves += [CHHapticParameterCurve(parameterID: .hapticSharpnessControl, controlPoints: [.init(relativeTime: 0, value: 0)], relativeTime: start)]
        }
        return try CHHapticPattern(events: events, parameterCurves: curves.sorted { $0.relativeTime < $1.relativeTime })
    }

    /// 一条曲线系统最多收 16 个点，多了要接成几条，接头的点两边都有
    private static func curve(_ parameter: CHHapticDynamicParameter.ID, _ points: [(at: Double, value: Float)], from start: Double) -> [CHHapticParameterCurve] {
        guard points.count > 1 else { return [] }
        return stride(from: 0, to: points.count - 1, by: most - 1).map { first in
            let part = points[first..<min(first + most, points.count)], base = part.first!.at
            return CHHapticParameterCurve(
                parameterID: parameter, controlPoints: part.map { .init(relativeTime: $0.at - base, value: $0.value) }, relativeTime: start + base
            )
        }
    }

    private static let most = 16
}
