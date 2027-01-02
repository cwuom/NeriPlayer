import SwiftUI

/// 三十根音柱排出来的样子：一种心情是一种轮廓，和进度条、统计里同一种情绪是同一个形状，数值和安卓相同
nonisolated struct MoodContour: Equatable, Sendable {
    /// 一根代表一首分析过的歌，正好是够漫游的数目
    static let count = 30
    /// 一个来回要多少秒
    static let cycle = 3.2
    private static let valley = 0.16
    /// 音柱比进度条高得多，同样的起伏要再放大一点才看得出来
    private static let rippleScale = 1.5

    private let swells: [(shape: SwellShape, height: Double)]
    let heights: [Double]

    /// `mood` 为空是什么心情都行，四种轮廓各来一段
    init(_ mood: Mood?) {
        if let shape = mood?.swell {
            // 起伏快的情绪多几段
            swells = (shape.cycles > 1 ? [0.72, 1, 0.62] : [1, 0.68]).map { (shape, $0) }
        } else {
            swells = [(.bloom, 0.78), (.ebb, 1), (.drift, 0.85), (.surge, 0.92)]
        }
        heights = (0..<Self.count).map { [swells] bar in
            let at = (Double(bar) + 0.5) / Double(Self.count), place = at * Double(swells.count), swell = swells[Int(place)]
            // 两头收成一个点，中间的低谷留一点高度，看着还是连着的一段
            let rest = Self.valley * smooth(min(at, 1 - at) * Double(swells.count) * 2)
            return rest + (1 - rest) * swell.shape.lift(at: place - Double(Int(place))) * swell.height
        }
    }

    /// 放着歌时这一根缩到原来的多少。只往下收，不往上顶，最高的几根才不会被削平
    func sway(_ bar: Int, phase: Double) -> Double {
        let place = (Double(bar) + 0.5) / Double(Self.count) * Double(swells.count), shape = swells[Int(place)].shape
        let wave = sin(phase * 2 * .pi * shape.cycles - (place - Double(Int(place))) * 1.2 * 2 * .pi)
        return 1 + (wave - 1) * shape.ripple * Self.rippleScale
    }

    static func == (one: Self, other: Self) -> Bool { one.heights == other.heights }
}

/// 心情转盘转到了哪里。手指每动一点就变一次，直接交给音柱，不惊动 SwiftUI 重新排版
@MainActor
final class MoodStage {
    fileprivate weak var bars: MoodBarsView?
    private(set) var position: Double

    init(position: Double) { self.position = position }

    func turn(to position: Double) {
        guard position != self.position else { return }
        self.position = position
        bars?.turn(to: position)
    }
}

/// 漫游卡片上的音柱。整段动画交给系统的图形层，放着歌时应用不用一帧帧重画
struct MoodBars: View {
    let stage: MoodStage
    /// 每种心情的颜色，第一个是什么都行
    let moods: [Mood?]
    let accent: Color
    /// 前几根亮着，其余缩成一个点等着歌
    let lit: Double
    /// 场景只让音柱更高或更平
    let energy: Double
    let isRoaming: Bool
    let isPlaying: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(Router.self) private var router

    var body: some View {
        // 被播放页盖住时停下来，看不见的动画不该耗电
        Layers(
            stage: stage, colors: moods.map { UIColor($0?.color ?? accent) }, contours: moods.map(MoodContour.init),
            look: .init(lit: lit, energy: energy, isRoaming: isRoaming, sways: isRoaming && isPlaying && !reduceMotion && !router.showsPlayer, isStill: reduceMotion)
        )
        .accessibilityHidden(true)
    }

    private struct Layers: UIViewRepresentable {
        let stage: MoodStage
        let colors: [UIColor]
        let contours: [MoodContour]
        let look: MoodBarsView.Look

        func makeUIView(context: Context) -> MoodBarsView { MoodBarsView(contours: contours, colors: colors, look: look, position: stage.position) }

        func updateUIView(_ view: MoodBarsView, context: Context) {
            stage.bars = view
            view.update(contours: contours, colors: colors, look: look)
        }
    }
}

final class MoodBarsView: UIView {
    struct Look: Equatable {
        var lit: Double
        var energy: Double
        var isRoaming: Bool
        var sways: Bool
        /// 系统里关了动画，只换样子
        var isStill: Bool
    }

    private static let steps = 32
    private let bars = (0..<MoodContour.count).map { _ in CALayer() }
    private var contours: [MoodContour]
    private var colors: [UIColor]
    private var look: Look
    private var position: Double
    /// 正在摇的是哪种心情，没在摇时为空
    private var swaying: Int?
    private var hasRisen = false

    init(contours: [MoodContour], colors: [UIColor], look: Look, position: Double) {
        (self.contours, self.colors, self.look, self.position) = (contours, colors, look, position)
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        bars.forEach(layer.addSublayer)
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (view: MoodBarsView, _) in view.paint() }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not used") }

    /// 和情绪的小图形一样，柱子和空隙一样宽
    private var barWidth: CGFloat { bounds.width / CGFloat(bars.count * 2 - 1) }

    func update(contours: [MoodContour], colors: [UIColor], look: Look) {
        if colors != self.colors {
            self.colors = colors
            paint()
        }
        guard look != self.look || contours != self.contours else { return }
        let starts = look.isRoaming && !self.look.isRoaming
        (self.contours, self.look) = (contours, look)
        settle()
        if starts { surge() }
    }

    func turn(to position: Double) {
        let isJump = abs(position - self.position) > 0.34
        self.position = position
        // 手指带着走时直接跟上，停在一种心情上才接着摇
        if isJump || swaying != nil || position == position.rounded() { settle() } else { place() }
        paint()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0 else { return }
        let width = barWidth
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, bar) in bars.enumerated() {
            bar.cornerRadius = width / 2
            bar.position = CGPoint(x: width * (CGFloat(index) * 2 + 0.5), y: bounds.midY)
        }
        CATransaction.commit()
        place()
        paint()
        sway()
        rise()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        // 滚出去再回来时，系统会把动画清掉
        if window != nil, bounds.width > 0 { sway() }
    }

    // MARK: 样子

    private func height(_ bar: Int) -> CGFloat {
        let low = min(contours.count - 1, max(0, Int(position))), high = min(contours.count - 1, low + 1)
        let from = contours[low].heights[bar], to = contours[high].heights[bar]
        let awake = min(1, max(0, look.lit - Double(bar)))
        return barWidth + (bounds.height - barWidth) * (from + (to - from) * (position - Double(low))) * min(1, max(0, look.energy)) * awake
    }

    private func place() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, bar) in bars.enumerated() { bar.bounds = CGRect(x: 0, y: 0, width: barWidth, height: height(index)) }
        CATransaction.commit()
    }

    private func paint() {
        let low = min(colors.count - 1, max(0, Int(position))), high = min(colors.count - 1, low + 1)
        let ink = colors[low].resolvedColor(with: traitCollection).blended(with: colors[high].resolvedColor(with: traitCollection), by: position - Double(low))
        let idle = UIColor.label.resolvedColor(with: traitCollection).withAlphaComponent(0.16)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (index, bar) in bars.enumerated() { bar.backgroundColor = idle.blended(with: ink, by: min(1, max(0, look.lit - Double(index)))).cgColor }
        CATransaction.commit()
    }

    // MARK: 动

    /// 换了样子：从眼下的高度接过去，不管刚才摇到哪里都不会跳
    private func settle() {
        guard window != nil, bounds.width > 0 else {
            place()
            paint()
            return
        }
        let before = bars.map { $0.presentation()?.bounds.height ?? $0.bounds.height }
        bars.forEach { $0.removeAnimation(forKey: "glide") }
        place()
        paint()
        sway()
        guard !look.isStill else { return }
        for (index, bar) in bars.enumerated() {
            let now = bar.bounds.height + (swaying.map { swayed(index, in: $0, phase: 0) } ?? 0)
            guard abs(before[index] - now) > 0.25 else { continue }
            let glide = CASpringAnimation(perceptualDuration: 0.5, bounce: 0.24)
            glide.keyPath = "bounds.size.height"
            (glide.fromValue, glide.toValue, glide.isAdditive) = (before[index] - now, 0, true)
            glide.duration = glide.settlingDuration
            bar.add(glide, forKey: "glide")
        }
    }

    /// 摇到这个时候比原来矮多少
    private func swayed(_ bar: Int, in mood: Int, phase: Double) -> CGFloat { (bars[bar].bounds.height - barWidth) * (contours[mood].sway(bar, phase: phase) - 1) }

    private func sway() {
        bars.forEach { $0.removeAnimation(forKey: "sway") }
        let mood = Int(position.rounded())
        swaying = look.sways && position == position.rounded() && contours.indices.contains(mood) ? mood : nil
        guard let swaying else { return }
        let now = CACurrentMediaTime()
        for (index, bar) in bars.enumerated() {
            let dance = CAKeyframeAnimation(keyPath: "bounds.size.height")
            dance.values = (0...Self.steps).map { swayed(index, in: swaying, phase: Double($0) / Double(Self.steps)) }
            dance.isAdditive = true
            dance.duration = MoodContour.cycle
            dance.beginTime = bar.convertTime(now, from: nil)
            dance.repeatCount = .infinity
            // 退到后台再回来还要接着动
            dance.isRemovedOnCompletion = false
            dance.preferredFrameRateRange = CAFrameRateRange(minimum: 15, maximum: 30, preferred: 24)
            bar.add(dance, forKey: "sway")
        }
    }

    /// 第一次看到时从左到右一根根升起来
    private func rise() {
        guard !hasRisen, window != nil else { return }
        hasRisen = true
        guard !look.isStill else { return }
        let now = CACurrentMediaTime()
        for (index, bar) in bars.enumerated() {
            let grow = CABasicAnimation(keyPath: "bounds.size.height")
            (grow.fromValue, grow.toValue, grow.isAdditive) = (barWidth - bar.bounds.height, 0, true)
            grow.duration = 0.42
            grow.beginTime = bar.convertTime(now, from: nil) + 0.5 * Double(index) / Double(bars.count)
            grow.fillMode = .backwards
            grow.timingFunction = CAMediaTimingFunction(controlPoints: 0.16, 1, 0.3, 1)
            bar.add(grow, forKey: "rise")
        }
    }

    /// 开始漫游时，一道浪从左推到右。本来就高的推得少，推到顶也不会被削平
    private func surge() {
        guard window != nil, !look.isStill else { return }
        let now = CACurrentMediaTime()
        for (index, bar) in bars.enumerated() {
            let wave = CAKeyframeAnimation(keyPath: "bounds.size.height"), room = (bounds.height - bar.bounds.height) * 0.5
            wave.values = (0...12).map { room * sin(Double($0) / 12 * .pi) }
            wave.isAdditive = true
            wave.duration = 0.46
            wave.beginTime = bar.convertTime(now, from: nil) + 0.64 * Double(index) / Double(bars.count)
            bar.add(wave, forKey: "surge")
        }
    }
}

private extension UIColor {
    func blended(with other: UIColor, by part: Double) -> UIColor {
        guard part > 0 else { return self }
        guard part < 1 else { return other }
        var one = (CGFloat(0), CGFloat(0), CGFloat(0), CGFloat(0)), two = one
        getRed(&one.0, green: &one.1, blue: &one.2, alpha: &one.3)
        other.getRed(&two.0, green: &two.1, blue: &two.2, alpha: &two.3)
        func mix(_ a: CGFloat, _ b: CGFloat) -> CGFloat { a + (b - a) * part }
        return UIColor(red: mix(one.0, two.0), green: mix(one.1, two.1), blue: mix(one.2, two.2), alpha: mix(one.3, two.3))
    }
}
