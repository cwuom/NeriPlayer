import SwiftUI

/// 进度条的轨道：一条扁平的胶囊，高潮处自己隆起来，染上那首歌的情绪色；播到那里时跟着起伏。
///
/// 只改形状和颜色，合成交给系统；没有东西在动时一帧也不画
struct SeekTrack: UIViewRepresentable {
    let fraction: Double
    let swell: ChorusSwell?
    /// 情绪色向它靠一小步，免得和背景撞色
    let anchor: SIMD3<Float>
    let isDragging: Bool
    let isPlaying: Bool
    /// 正在等数据，一道柔光沿轨道扫过
    let isWaiting: Bool
    /// 换歌时重新判断要不要从平的涌起来
    let song: String?

    func makeUIView(context: Context) -> SeekTrackView { SeekTrackView() }

    func updateUIView(_ view: SeekTrackView, context: Context) {
        view.update(self, reduceMotion: context.environment.accessibilityReduceMotion)
    }

    static func dismantleUIView(_ view: SeekTrackView, coordinator: ()) { view.stop() }
}

final class SeekTrackView: UIView {
    private static let thin = 5.0, thick = 11.0, bulge = 3.2, shoulderWidth = 9.0
    private static let ink = UIColor.white.withAlphaComponent(0.85), rest = UIColor.white.withAlphaComponent(0.22)

    private let base = CAGradientLayer(), played = CAGradientLayer(), sheen = CAGradientLayer()
    private let baseShape = CAShapeLayer(), playedShape = CAShapeLayer(), sheenShape = CAShapeLayer()

    private var value: SeekTrack?
    private var reducesMotion = false
    /// 按住时变粗，0 到 1
    private var grip = 0.0
    /// 隆起了多少，0 到 1
    private var reveal = 0.0
    private var phase = 0.0
    private var wait = 0.0
    private var link: CADisplayLink?
    private var last = 0.0
    private var drawn = CGSize.zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        for (gradient, shape) in [(base, baseShape), (played, playedShape), (sheen, sheenShape)] {
            gradient.startPoint = CGPoint(x: 0, y: 0.5)
            gradient.endPoint = CGPoint(x: 1, y: 0.5)
            gradient.mask = shape
            layer.addSublayer(gradient)
        }
        sheen.isHidden = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not supported") }

    func stop() {
        link?.invalidate()
        link = nil
    }

    func update(_ next: SeekTrack, reduceMotion: Bool) {
        let old = value
        value = next
        reducesMotion = reduceMotion
        // 打开时已经有结论就直接呈现，听到一半才认出来的从轨道里涌起
        if old?.song != next.song { reveal = next.swell == nil ? 0 : 1 }
        if old?.swell != next.swell || old?.anchor != next.anchor || old == nil { paint() }
        draw()
        run()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.size != drawn else { return }
        drawn = bounds.size
        paint()
        draw()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { stop() } else { run() }
    }

    // MARK: 动画

    private var gripGoal: Double { value?.isDragging == true ? 1 : 0 }
    private var revealGoal: Double { value?.swell == nil ? 0 : 1 }
    private var shoulder: Double { bounds.width > 0 ? Self.shoulderWidth / bounds.width : 0 }
    private var ripples: Bool {
        guard let value, let swell = value.swell, value.isPlaying, !value.isDragging, !reducesMotion else { return false }
        return !swell.isStill(at: value.fraction, shoulder: shoulder)
    }

    private var isBusy: Bool { grip != gripGoal || reveal != revealGoal || ripples || value?.isWaiting == true }

    private func run() {
        guard window != nil, isBusy else {
            link?.isPaused = true
            last = 0
            return
        }
        if link == nil {
            let made = CADisplayLink(target: Ticker(self), selector: #selector(Ticker.tick))
            made.add(to: .main, forMode: .common)
            link = made
        }
        // 起伏很慢，三十帧足够；变粗和涌起要跟手
        let fast = grip != gripGoal || reveal != revealGoal
        link?.preferredFrameRateRange = fast ? CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120) : CAFrameRateRange(minimum: 24, maximum: 30, preferred: 30)
        link?.isPaused = false
    }

    private final class Ticker {
        private weak var view: SeekTrackView?
        init(_ view: SeekTrackView) { self.view = view }
        @objc func tick(_ link: CADisplayLink) { if let view { view.step(link.targetTimestamp) } else { link.invalidate() } }
    }

    private func step(_ now: Double) {
        let elapsed = last == 0 ? 1 / 60 : min(0.1, now - last)
        last = now
        func approach(_ value: inout Double, _ goal: Double, speed: Double) {
            value += (goal - value) * (1 - exp(-elapsed * speed))
            if abs(goal - value) < 0.004 { value = goal }
        }
        approach(&grip, gripGoal, speed: 18)
        let wasRevealing = reveal != revealGoal
        approach(&reveal, revealGoal, speed: 5)
        phase = (phase + elapsed * .pi).truncatingRemainder(dividingBy: 2 * .pi)
        wait = (wait + elapsed / 1.4).truncatingRemainder(dividingBy: 1)
        if wasRevealing { paint() }
        draw()
        run()
    }

    // MARK: 画

    private func paint() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        for layer in [base, played, sheen] { layer.frame = bounds }
        guard let value, let swell = value.swell, bounds.width > 0 else {
            for (layer, color) in [(base, Self.rest), (played, Self.ink)] { (layer.colors, layer.locations) = ([color.cgColor, color.cgColor], [0, 1]) }
            return
        }
        // 没认出情绪时用封面自己的强调色
        let found = swell.moods.map { $0.onDark(near: value.anchor) }
        let moods = found.isEmpty ? [UIColor(red: CGFloat(value.anchor.x), green: CGFloat(value.anchor.y), blue: CGFloat(value.anchor.z), alpha: 1)] : found
        let stops = swell.stops(shoulder: shoulder)
        for (layer, plain, strength) in [(base, Self.rest, 0.56), (played, Self.ink, 1.0)] {
            layer.colors = stops.map { stop -> CGColor in
                guard let index = stop.mood else { return plain.cgColor }
                return plain.mixed(with: moods[min(index, moods.count - 1)].withAlphaComponent(strength), by: stop.amount * reveal).cgColor
            }
            layer.locations = stops.map { NSNumber(value: $0.at) }
        }
    }

    private func draw() {
        guard let value, bounds.width > 0 else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let width = Double(bounds.width), half = (Self.thin + (Self.thick - Self.thin) * grip) / 2
        baseShape.path = slab(to: width, half: half, value)
        let end = width * min(1, max(0, value.fraction))
        // 圆头至少要有一个完整的圆，刚开始放时从左边慢慢露出来
        playedShape.path = end > 0 ? slab(to: max(half * 2, end), half: half, value) : nil
        sheen.isHidden = !value.isWaiting
        if value.isWaiting {
            sheenShape.path = baseShape.path
            let band = 0.28, center = wait * (1 + band) - band / 2
            sheen.colors = [UIColor.clear.cgColor, UIColor.white.withAlphaComponent(0.4).cgColor, UIColor.clear.cgColor]
            sheen.startPoint = CGPoint(x: center - band / 2, y: 0.5)
            sheen.endPoint = CGPoint(x: center + band / 2, y: 0.5)
        }
        CATransaction.commit()
    }

    /// 一段圆头轨道。没有高潮的地方就是两条直线，只在隆起处逐点算
    private func slab(to end: Double, half: Double, _ value: SeekTrack) -> CGPath {
        let width = Double(bounds.width), center = Double(bounds.height) / 2, path = CGMutablePath()
        guard let swell = value.swell, reveal > 0 else {
            path.addRoundedRect(in: CGRect(x: 0, y: center - half, width: end, height: half * 2), cornerWidth: half, cornerHeight: half)
            return path
        }
        let shoulder = shoulder
        func height(_ x: Double) -> Double { half + Self.bulge * reveal * swell.lift(at: x / width, progress: value.fraction, phase: phase, shoulder: shoulder) }
        /// 圆头的半径要等于它和轨道相接处的半高，迭代几次就稳定
        func cap(_ joint: (Double) -> Double) -> Double {
            var radius = 0.0
            for _ in 0..<4 { radius = min(end / 2, height(joint(radius))) }
            return radius
        }
        let left = cap { $0 }, right = cap { end - $0 }, from = left, to = end - right
        var points: [Double] = []
        for mark in swell.marks.sorted(by: { $0.start < $1.start }) {
            let start = max(from, points.last ?? from, (mark.start - shoulder) * width), stop = min(to, (mark.end + shoulder) * width)
            if stop > start { points += Swift.stride(from: start, through: stop, by: 1.5) + [stop] }
        }
        path.addArc(center: CGPoint(x: from, y: center), radius: left, startAngle: .pi / 2, endAngle: .pi * 1.5, clockwise: false)
        let heights = points.map(height)
        for (x, y) in zip(points, heights) { path.addLine(to: CGPoint(x: x, y: center - y)) }
        path.addArc(center: CGPoint(x: to, y: center), radius: right, startAngle: -.pi / 2, endAngle: .pi / 2, clockwise: false)
        for (x, y) in zip(points, heights).reversed() { path.addLine(to: CGPoint(x: x, y: center + y)) }
        path.closeSubpath()
        return path
    }
}

private extension UIColor {
    func mixed(with other: UIColor, by amount: Double) -> UIColor {
        var a: (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0), b = a
        getRed(&a.0, green: &a.1, blue: &a.2, alpha: &a.3)
        other.getRed(&b.0, green: &b.1, blue: &b.2, alpha: &b.3)
        func mix(_ from: CGFloat, _ to: CGFloat) -> CGFloat { from + (to - from) * amount }
        return UIColor(red: mix(a.0, b.0), green: mix(a.1, b.1), blue: mix(a.2, b.2), alpha: mix(a.3, b.3))
    }
}
