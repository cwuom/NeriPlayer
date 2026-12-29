import MetalKit
import SwiftUI
import Synchronization

/// 流体背景：五团从封面取来的颜色慢慢游动、互相交融，跟着音量和鼓点起伏。
///
/// 画法、参数和安卓的 HyperBackground 一致。算一整屏颜色只是显卡上很轻的一步，看不见的时候完全停下
struct FluidBackground: UIViewRepresentable {
    let palette: CoverPalette
    /// 模组可以让它游得快一点，或者对音乐更敏感
    var speed = 1.0
    var reactivity: Float = 1
    /// 静止时只在换歌或改变大小时画
    let isMoving: Bool
    /// 声音没在走时不需要那么顺，省一半电
    let isPlaying: Bool
    /// 取现在这一刻的音量和鼓点
    let pulse: (() -> SoundPulse.Moment)?

    static var isSupported: Bool { FluidEngine.shared != nil }

    func makeUIView(context: Context) -> FluidView { FluidView() }

    func updateUIView(_ view: FluidView, context: Context) {
        view.pulse = pulse
        (view.speed, view.reactivity) = (speed, reactivity)
        view.show(palette)
        view.set(isMoving: isMoving, isPlaying: isPlaying)
    }

    static func dismantleUIView(_ view: FluidView, coordinator: ()) { view.stop() }
}

final class FluidView: UIView {
    var pulse: (() -> SoundPulse.Moment)?
    var speed = 1.0
    var reactivity: Float = 1

    private var link: CADisplayLink?
    private var isMoving = true
    private var isPlaying = false
    private var shown: CoverPalette?
    /// 换歌时从旧颜色过渡过来
    private var previous: CoverPalette?
    private var changedAt = 0.0
    private var time = 0.0
    private var lastFrame = 0.0
    private var level: Float = 0
    private var beat: Float = 0
    private var needsDraw = true
    private let brush = FluidBrush()

    override class var layerClass: AnyClass { CAMetalLayer.self }
    private var surface: CAMetalLayer { layer as! CAMetalLayer }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        surface.pixelFormat = .bgra8Unorm
        surface.framebufferOnly = true
        surface.isOpaque = true
        surface.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
        surface.device = FluidEngine.shared?.device
        FluidEngine.shared?.prepare { [weak self] in self?.needsDraw = true }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not supported") }

    func show(_ palette: CoverPalette) {
        guard shown != palette else { return }
        let now = CACurrentMediaTime()
        previous = shown.map { mixed($0, at: now) }
        shown = palette
        changedAt = now
        surface.backgroundColor = UIColor(red: CGFloat(palette.backdrop.x), green: CGFloat(palette.backdrop.y), blue: CGFloat(palette.backdrop.z), alpha: 1).cgColor
        needsDraw = true
        restart()
    }

    func set(isMoving: Bool, isPlaying: Bool) {
        guard (isMoving, isPlaying) != (self.isMoving, self.isPlaying) else { return }
        (self.isMoving, self.isPlaying) = (isMoving, isPlaying)
        restart()
    }

    func stop() {
        link?.invalidate()
        link = nil
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { stop() } else { restart() }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // 全是柔和的渐变，按一半的密度画再放大看不出区别
        let scale = max(1, (window?.screen.scale ?? 2) / 2)
        let size = CGSize(width: (bounds.width * scale).rounded(), height: (bounds.height * scale).rounded())
        guard size.width > 0, size.height > 0, size != surface.drawableSize else { return }
        surface.drawableSize = size
        needsDraw = true
        restart()
    }

    private func restart() {
        guard window != nil, FluidEngine.shared != nil else { return }
        if link == nil {
            let made = CADisplayLink(target: Ticker(self), selector: #selector(Ticker.tick))
            made.add(to: .main, forMode: .common)
            link = made
            lastFrame = 0
        }
        let rate: Float = isPlaying ? 60 : 30
        link?.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: rate, preferred: rate)
        link?.isPaused = false
    }

    /// CADisplayLink 会强引用目标，隔一层才不会互相拽住
    private final class Ticker {
        private weak var view: FluidView?
        init(_ view: FluidView) { self.view = view }
        @objc func tick(_ link: CADisplayLink) { if let view { view.step(link.targetTimestamp) } else { link.invalidate() } }
    }

    private func step(_ now: Double) {
        let elapsed = lastFrame == 0 ? 0 : min(0.25, now - lastFrame)
        lastFrame = now
        if isMoving {
            time = (time + elapsed * speed).truncatingRemainder(dividingBy: 20 * .pi)
            follow(frames: min(8, max(1, Int((elapsed * 60).rounded()))))
        }
        let isFading = previous != nil && now - changedAt < Self.fade
        // 先看画完没有，再看有没有画成。反过来的话，正好在中间没画成的那一次会漏掉，画面就一直停在旧的
        let isBusy = brush.isBusy.load(ordering: .acquiring)
        if brush.missed.exchange(false, ordering: .acquiring) { needsDraw = true }
        guard isMoving || isFading || needsDraw || isBusy else {
            previous = nil
            link?.isPaused = true
            lastFrame = 0
            return
        }
        // 上一帧还没画完就跳过这一帧，不排队
        guard let shown, let engine = FluidEngine.shared, !brush.isBusy.exchange(true, ordering: .acquiring) else { return }
        needsDraw = false
        engine.draw(on: surface, uniforms: uniforms(mixed(shown, at: now)), with: brush)
    }

    /// 起得快落得慢。系数是按每秒 60 帧定的，掉帧时多走几步
    private func follow(frames: Int) {
        var moment = pulse?() ?? .init()
        (moment.level, moment.beat) = (min(1, moment.level * reactivity), min(1, moment.beat * reactivity))
        for _ in 0..<frames {
            level += (moment.level - level) * (moment.level > level ? 0.12 : 0.045)
            let goal = moment.beat * 0.94
            beat += (goal - beat) * (goal > beat ? 0.46 : 0.12)
        }
    }

    // MARK: 参数

    private static let fade = 0.52

    private func mixed(_ palette: CoverPalette, at now: Double) -> CoverPalette {
        guard let previous else { return palette }
        let part = Float(min(1, max(0, (now - changedAt) / Self.fade))), amount = part * part * (3 - 2 * part)
        return CoverPalette(
            fields: zip(previous.fields, palette.fields).map { $0 + ($1 - $0) * amount },
            light: previous.light + (palette.light - previous.light) * amount,
            saturation: previous.saturation + (palette.saturation - previous.saturation) * amount,
            backdrop: previous.backdrop + (palette.backdrop - previous.backdrop) * amount
        )
    }

    /// 五团颜色的位置和大小
    private static let points: [SIMD3<Float>] = [[0.52, 0.48, 0.90], [0.14, 0.32, 0.72], [0.92, 0.28, 0.76], [0.24, 0.88, 0.78], [0.86, 0.86, 0.82]]

    private func uniforms(_ palette: CoverPalette) -> FluidUniforms {
        func ease(_ low: Float, _ high: Float, _ value: Float) -> Float {
            let part = min(1, max(0, (value - low) / (high - low)))
            return part * part * (3 - 2 * part)
        }
        let levelEase = ease(0.04, 0.82, level), beatEase = ease(0.03, 0.62, beat), clock = Float(time)
        let motion = min(1, 0.42 * levelEase + 0.82 * beatEase)
        let drift = 0.1 + 0.022 * levelEase + 0.108 * beatEase, swell = 1 + 0.045 * levelEase + 0.220 * beatEase
        let points = Self.points.map { point -> SIMD4<Float> in
            var spot = SIMD2(point.x, point.y)
            spot.x += sin(clock + spot.y) * drift
            spot.y += cos(clock + spot.x) * drift
            let push = spot - 0.5 + 1e-4
            spot += push * (beatEase * 0.118 / max(1e-6, (push * push).sum().squareRoot()))
            return SIMD4(spot.x, spot.y, point.z * swell, 0)
        }
        // 颜色集中在靠上的一块，大小按点算，屏幕再大也不会摊薄
        let width = Float(bounds.width), height = Float(bounds.height), reach: Float = 416 * 1.3
        let share = reach / height
        let bound: SIMD4<Float> = width <= reach ? [0, 1 - share, 1, share] : [(width - reach) / 2 / width, 1 - share, reach / width, share]
        func color(_ index: Int) -> SIMD4<Float> { SIMD4(palette.fields[index], 1) }
        return FluidUniforms(
            points: (points[0], points[1], points[2], points[3], points[4]), colors: (color(0), color(1), color(2), color(3), color(4)),
            bound: bound, backdrop: SIMD4(palette.backdrop, 1), resolution: SIMD2(Float(surface.drawableSize.width), Float(surface.drawableSize.height)),
            drift: SIMD2(sin(clock * 1.9), cos(clock * 1.6)) * (motion * 0.006), time: clock, saturation: palette.saturation, light: palette.light,
            beat: beatEase, motion: motion, zoom: 1 + 0.024 * levelEase + 0.105 * beatEase, pulse: min(1, 0.68 * levelEase + 0.32 * beatEase), strength: 0.8
        )
    }
}

/// 和着色器里的 Fluid 逐项对应
private nonisolated struct FluidUniforms {
    typealias Five = (SIMD4<Float>, SIMD4<Float>, SIMD4<Float>, SIMD4<Float>, SIMD4<Float>)
    var points: Five
    var colors: Five
    var bound: SIMD4<Float>
    var backdrop: SIMD4<Float>
    var resolution: SIMD2<Float>
    var drift: SIMD2<Float>
    var time: Float
    var saturation: Float
    var light: Float
    var beat: Float
    var motion: Float
    var zoom: Float
    var pulse: Float
    var strength: Float
}

/// 主线程和画画的队列之间传话用
private nonisolated final class FluidBrush: Sendable {
    let isBusy = Atomic(false)
    /// 这一帧没画成，要再来一次
    let missed = Atomic(false)
}

/// 着色器只编译一次，整个应用共用
private final class FluidEngine {
    static let shared = FluidEngine()

    let device: any MTLDevice
    private let queue: any MTLCommandQueue
    /// 要画布时屏幕可能还没腾出来，最长要等一整帧。在主线程上等会拖住正在进行的动画
    private let canvas = DispatchQueue(label: "moe.ouom.neriplayer.fluid", qos: .userInteractive)
    private var pipeline: (any MTLRenderPipelineState)?
    private var waiting: [() -> Void] = []
    private var isPreparing = false

    private init?() {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else { return nil }
        (self.device, self.queue) = (device, queue)
    }

    func prepare(_ done: @escaping () -> Void) {
        guard pipeline == nil else { return done() }
        waiting.append(done)
        guard !isPreparing else { return }
        isPreparing = true
        Task {
            do { pipeline = try await Self.compile(on: device) } catch {
                AppLog.app.error("fluid background failed: \(error.localizedDescription, privacy: .public)")
            }
            isPreparing = false
            waiting.forEach { $0() }
            waiting = []
        }
    }

    /// 连上系统的编译服务要几十毫秒，不能在主线程上等
    @concurrent
    private nonisolated static func compile(on device: any MTLDevice) async throws -> any MTLRenderPipelineState {
        let library = try await device.makeLibrary(source: FluidShader.source, options: nil)
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = library.makeFunction(name: "fluidVertex")
        descriptor.fragmentFunction = library.makeFunction(name: "fluidFragment")
        descriptor.colorAttachments[0].pixelFormat = .bgra8Unorm
        return try await device.makeRenderPipelineState(descriptor: descriptor)
    }

    /// 着色器还没编译好或系统暂时不给画布时会记下来，下一帧再试
    func draw(on surface: CAMetalLayer, uniforms: FluidUniforms, with brush: FluidBrush) {
        guard let pipeline else {
            brush.missed.store(true, ordering: .relaxed)
            return brush.isBusy.store(false, ordering: .releasing)
        }
        nonisolated(unsafe) let surface = surface
        canvas.async { [queue] in
            if !Self.paint(surface, uniforms, pipeline, queue) { brush.missed.store(true, ordering: .relaxed) }
            brush.isBusy.store(false, ordering: .releasing)
        }
    }

    private nonisolated static func paint(_ surface: CAMetalLayer, _ uniforms: FluidUniforms, _ pipeline: any MTLRenderPipelineState, _ queue: any MTLCommandQueue) -> Bool {
        guard let drawable = surface.nextDrawable(), let buffer = queue.makeCommandBuffer() else { return false }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = drawable.texture
        pass.colorAttachments[0].loadAction = .dontCare
        pass.colorAttachments[0].storeAction = .store
        guard let encoder = buffer.makeRenderCommandEncoder(descriptor: pass) else { return false }
        var uniforms = uniforms
        encoder.setRenderPipelineState(pipeline)
        encoder.setFragmentBytes(&uniforms, length: MemoryLayout<FluidUniforms>.stride, index: 0)
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        encoder.endEncoding()
        buffer.present(drawable)
        buffer.commit()
        return true
    }
}
