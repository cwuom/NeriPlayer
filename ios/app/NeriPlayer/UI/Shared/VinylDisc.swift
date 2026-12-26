import SwiftUI

/// 一张黑胶。放着歌时慢慢转，转动交给系统的图形层，不占应用的时间
struct VinylDisc: View {
    let label: Color
    var isSpinning = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(Router.self) private var router

    var body: some View {
        ZStack {
            Circle().fill(label).padding(4)
            // 被播放页盖住时停下来
            Turntable(isSpinning: isSpinning && !reduceMotion && !router.showsPlayer)
        }
        .accessibilityHidden(true)
    }
}

private struct Turntable: UIViewRepresentable {
    let isSpinning: Bool

    func makeUIView(context: Context) -> DiscView { DiscView() }
    func updateUIView(_ view: DiscView, context: Context) { view.isSpinning = isSpinning }
}

private final class DiscView: UIView {
    /// 盘面只画一次，中间的标签留空，露出下面的颜色
    private static let picture: CGImage? = {
        let side: CGFloat = 156, middle = CGPoint(x: side / 2, y: side / 2), rim = side / 2
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { renderer in
            let context = renderer.cgContext
            func circle(_ radius: CGFloat) -> CGRect { CGRect(x: middle.x - radius, y: middle.y - radius, width: radius * 2, height: radius * 2) }
            context.addEllipse(in: circle(rim))
            context.clip()
            // 反光绕着圆心一圈明暗交替，一格一格画出来
            let stops: [(CGFloat, CGFloat)] = [(0, 0.10), (0.08, 0.44), (0.16, 0.10), (0.35, 0.02), (0.58, 0.44), (0.66, 0.10), (0.79, 0.02), (0.93, 0.44), (1, 0.10)]
            for step in 0..<360 {
                let place = CGFloat(step) / 360, next = stops.firstIndex { $0.0 > place } ?? stops.count - 1, (from, to) = (stops[next - 1], stops[next])
                context.setFillColor(gray: from.1 + (to.1 - from.1) * (place - from.0) / (to.0 - from.0), alpha: 1)
                context.move(to: middle)
                context.addArc(center: middle, radius: rim, startAngle: place * 2 * .pi, endAngle: (place + 1.5 / 360) * 2 * .pi, clockwise: false)
                context.fillPath()
            }
            context.setLineWidth(1.2)
            context.setStrokeColor(UIColor(white: 0, alpha: 0.45).cgColor)
            for ring in 0..<5 { context.strokeEllipse(in: circle(rim * (0.89 - CGFloat(ring) * 0.09))) }
            context.setStrokeColor(UIColor(white: 1, alpha: 0.32).cgColor)
            context.strokeEllipse(in: circle(rim - 0.6))
            context.setBlendMode(.clear)
            context.fillEllipse(in: circle(rim * 0.42))
            context.setBlendMode(.normal)
            context.setFillColor(UIColor(white: 0.08, alpha: 1).cgColor)
            context.fillEllipse(in: circle(rim * 0.07))
        }.cgImage
    }()

    var isSpinning = false { didSet { if isSpinning != oldValue, window != nil { if isSpinning { start() } else { stop() } } } }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        layer.contents = Self.picture
        layer.minificationFilter = .trilinear
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not used") }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        // 滚出屏幕再回来时动画已经被系统清掉
        if window != nil, isSpinning { start() }
    }

    private func start() {
        let from = angle
        let turn = CABasicAnimation(keyPath: "transform.rotation.z")
        turn.fromValue = from
        turn.toValue = from + 2 * .pi
        turn.duration = 5
        turn.repeatCount = .infinity
        turn.isRemovedOnCompletion = false
        turn.preferredFrameRateRange = CAFrameRateRange(minimum: 15, maximum: 30, preferred: 30)
        layer.add(turn, forKey: "turn")
    }

    /// 停在当时的角度，不弹回去
    private func stop() {
        let stopped = angle
        layer.removeAnimation(forKey: "turn")
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.setAffineTransform(CGAffineTransform(rotationAngle: stopped))
        CATransaction.commit()
    }

    private var angle: CGFloat {
        let now = (layer.presentation() ?? layer).affineTransform()
        return atan2(now.b, now.a)
    }
}
