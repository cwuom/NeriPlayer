import SwiftUI

/// 标出正在播放的那首歌的三根小竖条。
/// 动画整段交给系统的图形层去跑，应用不用一帧帧重新排版，边看列表边听歌时才省电
struct PlayingBars: View {
    let isActive: Bool
    var color: Color = .white
    /// 播放页里的那个自己就在最上层，不受遮挡影响
    var isInPlayer = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(Router.self) private var router

    var body: some View {
        // 被播放页盖住时停下来，看不见的动画不该耗电
        BarLayers(isMoving: isActive && !reduceMotion && (isInPlayer || !router.showsPlayer), color: color)
            .frame(width: 14, height: 16)
            .accessibilityHidden(true)
    }
}

private struct BarLayers: UIViewRepresentable {
    let isMoving: Bool
    let color: Color

    func makeUIView(context: Context) -> BarsView { BarsView() }

    func updateUIView(_ view: BarsView, context: Context) {
        view.color = UIColor(color)
        view.isMoving = isMoving
    }
}

private final class BarsView: UIView {
    private static let restHeight: CGFloat = 5
    private static let loop = 6.0
    /// 每根条在一轮里起伏几次、从哪里开始，错开了才不会齐刷刷地跳
    private static let heights: [[CGFloat]] = zip([5.0, 6, 4], [0, 1.7, 3.1]).map { cycles, phase in
        (0...120).map { step in
            let turn = Double(step) / 120 * 2 * .pi
            return 5 + 10 * (0.5 + 0.5 * sin(turn * cycles + phase)) * (0.7 + 0.3 * sin(turn * 2 + phase))
        }
    }

    private let bars = (0..<3).map { _ in CALayer() }

    var color: UIColor = .white { didSet { if color != oldValue { paint() } } }
    var isMoving = false { didSet { if isMoving != oldValue, window != nil { if isMoving { start() } else { settle() } } } }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        for (index, bar) in bars.enumerated() {
            bar.anchorPoint = CGPoint(x: 0.5, y: 1)
            bar.bounds = CGRect(x: 0, y: 0, width: 3, height: Self.restHeight)
            bar.position = CGPoint(x: 2 + 5 * CGFloat(index), y: 16)
            bar.cornerRadius = 1.5
            layer.addSublayer(bar)
        }
        paint()
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (view: BarsView, _) in view.paint() }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not used") }

    override var intrinsicContentSize: CGSize { CGSize(width: 14, height: 16) }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        // 列表滚动时会离开又回来，离开后动画会被系统清掉
        if window != nil, isMoving { start() }
    }

    private func paint() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let resolved = color.resolvedColor(with: traitCollection).cgColor
        for bar in bars { bar.backgroundColor = resolved }
        CATransaction.commit()
    }

    private func start() {
        let now = CACurrentMediaTime(), lead = 0.25
        for (bar, heights) in zip(bars, Self.heights) {
            move(bar, to: heights[0], in: lead)
            let dance = CAKeyframeAnimation(keyPath: "bounds.size.height")
            dance.values = heights
            dance.duration = Self.loop
            dance.beginTime = bar.convertTime(now, from: nil) + lead
            dance.repeatCount = .infinity
            // 退到后台再回来还要接着动
            dance.isRemovedOnCompletion = false
            dance.preferredFrameRateRange = CAFrameRateRange(minimum: 15, maximum: 30, preferred: 24)
            bar.add(dance, forKey: "dance")
        }
    }

    private func settle() {
        for bar in bars {
            move(bar, to: Self.restHeight, in: 0.35)
            bar.removeAnimation(forKey: "dance")
        }
    }

    private func move(_ bar: CALayer, to height: CGFloat, in seconds: Double) {
        let glide = CABasicAnimation(keyPath: "bounds.size.height")
        glide.fromValue = bar.presentation()?.bounds.height ?? Self.restHeight
        glide.toValue = height
        glide.duration = seconds
        glide.timingFunction = CAMediaTimingFunction(name: .easeOut)
        bar.add(glide, forKey: "glide")
    }
}
