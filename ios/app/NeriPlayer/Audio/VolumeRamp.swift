import AVFoundation

/// 播放器音量的渐变。只调音量、不碰音频数据，关着音效时也能用
@MainActor
final class VolumeRamp {
    private var timer: (any DispatchSourceTimer)?
    private var completion: (() -> Void)?

    var isRunning: Bool { timer != nil }

    /// `duration` 单位毫秒。中途再次调用时从当前音量接着变，旧的收尾动作作废
    func run(_ player: AVPlayer, to target: Float, over duration: Double, then finish: (() -> Void)? = nil) {
        cancel()
        let start = player.volume, began = ContinuousClock.now
        guard duration > 0, start != target else {
            player.volume = target
            finish?()
            return
        }
        completion = finish
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now(), repeating: .milliseconds(16), leeway: .milliseconds(4))
        timer.setEventHandler { [weak self, weak player] in
            MainActor.assumeIsolated {
                guard let self, let player else { return }
                let elapsed = began.duration(to: .now) / .milliseconds(1)
                let progress = Float(min(1, elapsed / duration))
                player.volume = start + (target - start) * progress
                if progress >= 1 { self.complete() }
            }
        }
        self.timer = timer
        timer.resume()
    }

    /// 停在当前音量，不做收尾
    func cancel() {
        timer?.cancel()
        timer = nil
        completion = nil
    }

    private func complete() {
        let finish = completion
        cancel()
        finish?()
    }
}
