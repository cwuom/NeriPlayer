import Observation
import QuartzCore

/// 逐字点亮用的钟，每秒最多走六十下。
///
/// 每走一下都要用显卡重画正在唱的那一句，画布只有几张，要等前一张从屏幕上换下来才能再用。
/// 只要有一次画晚了，后面画得和屏幕换得一样快，排着的队就再也消不掉，主线程每一帧都得停下来等画布，
/// 这时的封面动画和歌词滚动会跟着一直掉帧。所以一跟不上就歇两下，让队伍排空
@Observable
final class LyricClock {
    /// 走到第几下。看它的视图跟着重画
    private(set) var beat = 0
    @ObservationIgnored private var pace = LyricPace()
    @ObservationIgnored private var link: CADisplayLink?

    func set(running: Bool) {
        guard running != (link != nil) else { return }
        link?.invalidate()
        link = nil
        guard running else { return }
        pace = LyricPace()
        let made = CADisplayLink(target: Ticker(self), selector: #selector(Ticker.tick))
        made.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 60, preferred: 60)
        made.add(to: .main, forMode: .common)
        link = made
    }

    /// CADisplayLink 会强引用目标，隔一层才不会互相拽住
    private final class Ticker {
        private weak var clock: LyricClock?
        init(_ clock: LyricClock) { self.clock = clock }
        @objc func tick(_ link: CADisplayLink) {
            guard let clock else { return link.invalidate() }
            if clock.pace.takes(at: link.timestamp, until: link.targetTimestamp, now: CACurrentMediaTime()) { clock.beat &+= 1 }
        }
    }
}

/// 决定这一下画不画
nonisolated struct LyricPace {
    private var last: Double?
    private var resting = 0

    mutating func takes(at time: Double, until next: Double, now: Double) -> Bool {
        let period = max(0.004, next - time), gap = last.map { time - $0 } ?? 0
        last = time
        if resting > 0 {
            resting -= 1
            // 歇完一定画一次，再忙也不会停着不动
            return resting == 0
        }
        // 中间漏了一帧，或者叫到这里时已经晚了，都说明主线程还在忙上一帧
        guard gap > period * 1.6 || now - time > period * 0.4 else { return true }
        resting = Self.rest
        return false
    }

    /// 算上发现的那一下，一共让出两帧。让一帧就不用再等了，多一帧留作余量
    private static let rest = 2
}

nonisolated enum LyricBuild {
    /// 第几个搭：先是当前句，再是上面一句、下面一句。上面只看得见两三句，之后就只往下
    static func order(of row: Int, around active: Int) -> Int {
        let offset = row - active
        if offset < -above { return Int.max }
        if offset < 0 { return -offset * 2 - 1 }
        return offset <= above ? offset * 2 : offset + above
    }

    private static let above = 3
}
