#if targetEnvironment(simulator)
import AVFoundation

/// 模拟器的声音会从开发者的电脑里放出来，默认不出声；要听时把 simulatorSound 设为 true。
/// 不能用 isMuted：静音几秒以后系统就不再解码，跟着声音走的画面会全部停住
nonisolated final class QuietPlayer: AVQueuePlayer, @unchecked Sendable {
    private var level: Float = 1

    override var volume: Float {
        get { level }
        set {
            level = newValue
            super.volume = UserDefaults.standard.bool(forKey: "simulatorSound") ? newValue : 0
        }
    }
}
#endif
