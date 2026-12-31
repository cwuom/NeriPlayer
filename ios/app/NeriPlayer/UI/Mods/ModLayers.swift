import MetalKit
import NeriCore
import SwiftUI
import Synchronization

/// 模组画在播放页上的几层，[slot] 一样的叠在一起。只是画，不拦截触摸，也不影响朗读
struct ModLayers: View {
    let layers: [ModLayer]
    /// 排在后面的先停
    var first = 0

    var body: some View {
        ForEach(Array(layers.enumerated()), id: \.element.key) { index, layer in
            ModPicture(layer: layer, patience: ModPicture.layerPatience + 2 - first - index, shortSide: 900)
        }
    }
}

/// 一层画面：试运行、参数和什么时候该停都在这里定
struct ModPicture: View {
    let layer: ModLayer
    /// 连续掉帧几段以后停掉它。同时掉帧时先停最不要紧的：封面效果、排在后面的动效、排在前面的，最后才是背景
    let patience: Int
    /// 画布短边的像素上限。雪花、极光这些本来就柔和，按屏幕的分辨率画看不出区别，只会让显卡多干几倍的活
    let shortSide: CGFloat
    /// 封面效果作用在这张图上
    var cover: UIImage?
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled

    static let coverPatience = 1, layerPatience = 2, backgroundPatience = 5

    var body: some View {
        ModPictureSurface(
            layer: layer, core: app.mods.core, patience: patience, shortSide: shortSide, cover: cover,
            isMoving: app.player.isAdvancing && !reduceMotion && !lowPower && scenePhase == .active,
            accent: app.player.backdrop.palette.lively, pulse: { app.sound.pulse() }
        )
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .onReceive(NotificationCenter.default.publisher(for: .NSProcessInfoPowerStateDidChange).receive(on: DispatchQueue.main)) { _ in
            lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        }
    }
}

extension CoverPalette {
    /// 封面的点缀色提亮以后的样子，画在深色的播放页上看得见
    nonisolated var lively: SIMD3<Float> {
        let color = fields.count > 1 ? fields[1] : SIMD3(0.6, 0.6, 0.7)
        let bright = color * (0.9 / max(0.05, color.max()))
        return bright + (SIMD3(repeating: 1) - bright) * 0.2
    }

    /// 模组调过饱和度、亮度或者直接给了颜色。给的颜色不够五个时循环使用
    func tuned(by tuning: ModTuning?) -> CoverPalette {
        guard let tuning else { return self }
        let colors = tuning.colors.map { hex -> SIMD3<Float> in
            let value = UInt32(bitPattern: hex.int32Value)
            return SIMD3(Float(value >> 16 & 0xFF), Float(value >> 8 & 0xFF), Float(value & 0xFF)) / 255
        }
        return CoverPalette(
            fields: colors.isEmpty ? fields : fields.indices.map { colors[$0 % colors.count] }, light: light + Float(tuning.brightness),
            saturation: saturation + Float(tuning.saturation), backdrop: backdrop
        )
    }
}

private struct ModPictureSurface: UIViewRepresentable {
    let layer: ModLayer
    let core: Mods
    let patience: Int
    let shortSide: CGFloat
    let cover: UIImage?
    let isMoving: Bool
    let accent: SIMD3<Float>
    let pulse: () -> SoundPulse.Moment

    func makeUIView(context: Context) -> ModPictureView { ModPictureView(core: core, patience: patience, shortSide: shortSide) }

    func updateUIView(_ view: ModPictureView, context: Context) {
        view.pulse = pulse
        view.accent = accent
        view.show(cover: cover)
        view.show(layer)
        view.set(isMoving: isMoving)
    }

    static func dismantleUIView(_ view: ModPictureView, coordinator: ()) { view.stop() }
}

/// 不管效果写得怎么样，都不能拖慢应用：先降分辨率，再降帧率，还是掉帧就停掉它
final class ModPictureView: UIView {
    var pulse: (() -> SoundPulse.Moment)?
    var accent = SIMD3<Float>(repeating: 0.6) { didSet { if accent != oldValue { redraw() } } }

    private let core: Mods
    private var visuals: ModVisuals { core.visuals }
    private let shortSide: CGFloat
    private var guardian: ModFrameGuard
    private var layerShown: ModLayer?
    private var shader: MetalShader?
    private var pipeline: (any MTLRenderPipelineState)?
    private var values: [Float] = []
    private var places: [String: Int] = [:]
    private var preparing: Task<Void, Never>?
    /// 核心记着正在用的那一层，不画了要说一声
    private var layerInUse: ModLayer?
    /// 还没有平稳地画过一阵
    private var isOnTrial = false

    private var link: CADisplayLink?
    private var isMoving = false
    private var needsDraw = true
    private var detail: CGFloat = 1
    private var isHalfRate = false
    private var skips = false
    private var time: Double = 0
    private var lastFrame: Double = 0
    private var level: Float = 0
    private var beat: Float = 0
    private let brush = ModBrush()
    private var coverImage: UIImage?
    private var coverTexture: (any MTLTexture)?
    /// 着色器要画频谱或波形时才有
    private var sound: ModSoundTextures?

    override class var layerClass: AnyClass { CAMetalLayer.self }
    private var surface: CAMetalLayer { layer as! CAMetalLayer }

    init(core: Mods, patience: Int, shortSide: CGFloat) {
        self.core = core
        self.shortSide = shortSide
        guardian = ModFrameGuard(patience: patience)
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        surface.pixelFormat = .bgra8Unorm
        surface.framebufferOnly = true
        surface.isOpaque = false
        surface.maximumDrawableCount = 2
        surface.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
        surface.device = ModPictureEngine.shared?.device
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not supported") }

    // MARK: 准备

    func show(_ next: ModLayer) {
        guard next != layerShown else { return }
        let isSame = next.key == layerShown?.key
        layerShown = next
        if isSame, let shader { return apply(next, shader) }
        giveUp()
        guard let engine = ModPictureEngine.shared else { return }
        preparing = Task { [visuals] in
            do {
                guard let shader = try await visuals.prepare(layer: next) else { return }
                guard !Task.isCancelled else { return visuals.left(layer: next) }
                (layerInUse, isOnTrial) = (next, true)
                let made = try await engine.pipeline(for: shader.source)
                guard !Task.isCancelled else { return }
                self.shader = shader
                pipeline = made
                sound = core.ears.strips(shader: shader).map { ModSoundTextures($0, shader, engine.device) }
                sound?.isListening = isMoving
                apply(next, shader)
            } catch {
                guard !Task.isCancelled else { return }
                visuals.stop(layer: next, reason: error.localizedDescription)
                leave()
            }
        }
    }

    private func apply(_ layer: ModLayer, _ shader: MetalShader) {
        values = layer.values(shader: shader).map(\.floatValue)
        places = Dictionary(shader.inputs.enumerated().map { ($1.name, $0) }, uniquingKeysWith: { first, _ in first })
        redraw()
    }

    func show(cover: UIImage?) {
        guard cover !== coverImage else { return }
        coverImage = cover
        coverTexture = cover.flatMap { ModPictureEngine.shared?.texture(of: $0) }
        redraw()
    }

    private func giveUp() {
        preparing?.cancel()
        leave()
        (shader, pipeline) = (nil, nil)
        dropSound()
    }

    private func leave() {
        if let layerInUse { visuals.left(layer: layerInUse) }
        (layerInUse, isOnTrial) = (nil, false)
    }

    private func dropSound() {
        sound?.isListening = false
        sound = nil
    }

    // MARK: 时钟

    func set(isMoving: Bool) {
        guard isMoving != self.isMoving else { return }
        self.isMoving = isMoving
        sound?.isListening = isMoving
        restart()
    }

    func stop() {
        link?.invalidate()
        link = nil
        preparing?.cancel()
        leave()
        dropSound()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { link?.isPaused = true } else { restart() }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        resize()
    }

    private func resize() {
        let screen = window?.screen.scale ?? 2, short = min(bounds.width, bounds.height)
        guard short > 0 else { return }
        let scale = min(screen, shortSide * detail / short)
        let size = CGSize(width: (bounds.width * scale).rounded(), height: (bounds.height * scale).rounded())
        guard size != surface.drawableSize else { return }
        surface.drawableSize = size
        redraw()
    }

    private func redraw() {
        needsDraw = true
        restart()
    }

    private func restart() {
        guard window != nil, pipeline != nil else { return }
        if link == nil {
            let made = CADisplayLink(target: Ticker(self), selector: #selector(Ticker.tick))
            made.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 60, preferred: 60)
            made.add(to: .main, forMode: .common)
            link = made
        }
        if link?.isPaused == true { lastFrame = 0 }
        link?.isPaused = false
    }

    /// CADisplayLink 会强引用目标，隔一层才不会互相拽住
    private final class Ticker {
        private weak var view: ModPictureView?
        init(_ view: ModPictureView) { self.view = view }
        @objc func tick(_ link: CADisplayLink) { if let view { view.step(link) } else { link.invalidate() } }
    }

    private func step(_ link: CADisplayLink) {
        guard isMoving else {
            // 静止时只画一张。还没动过的停在淡入以后的样子，不然什么也看不到
            if time < Self.still {
                time = Self.still
                sound?.freeze(at: time)
            }
            if !needsDraw || draw() {
                needsDraw = false
                link.isPaused = true
                lastFrame = 0
            }
            return
        }
        let now = link.targetTimestamp, gap = lastFrame == 0 ? 0 : now - lastFrame
        lastFrame = now
        time += min(0.25, gap)
        // 着色器里的小数精度有限，每小时从淡入结束的地方重新开始
        if time > 3600 { time = Self.fade }
        let moment = pulse?() ?? .init()
        // 上一帧还在画时不往前走，不然几张图轮完一圈，会改到显卡正在读的那张
        if !brush.isBusy.load(ordering: .acquiring) { sound?.advance(to: now) }
        level += (moment.level - level) * 0.12
        beat = max(moment.beat, beat * 0.88)
        skips = isHalfRate && !skips
        judge(guardian.next(
            gap: gap, expected: link.targetTimestamp - link.timestamp, gpu: ModPictureEngine.shared?.lastCost(of: ObjectIdentifier(self)) ?? 0,
            isLate: skips ? nil : brush.isBusy.load(ordering: .acquiring)
        ))
        if !skips, draw() { needsDraw = false }
    }

    private func judge(_ verdict: ModFrameGuard.Verdict) {
        guard let layerShown else { return }
        switch verdict {
        case .running: break
        case .smooth:
            guard isOnTrial else { break }
            isOnTrial = false
            visuals.passed(layer: layerShown)
        case .slowDown:
            if detail == 1 { detail = 0.6; resize() } else { isHalfRate = true }
        case .stop:
            link?.isPaused = true
            pipeline = nil
            dropSound()
            visuals.stop(layer: layerShown, reason: "it kept dropping frames")
            leave()
        }
    }

    // MARK: 画

    private static let fade = 0.8, still = 8.0

    private func draw() -> Bool {
        guard let pipeline, let shader, let layerShown else { return false }
        guard !shader.usesImage || coverTexture != nil else { return false }
        let size = surface.drawableSize
        set("resolution", [Float(size.width), Float(size.height)])
        set("time", [Float(time)])
        set("level", [level])
        set("beat", [beat])
        set("accent", [accent.x, accent.y, accent.z, 1])
        // 播放页始终是深色的
        set("dark", [1])
        // 封面效果盖在封面上，淡入会让封面跟着变暗
        let opacity = shader.usesImage ? 1 : Float(layerShown.alpha * min(1, time / Self.fade))
        return ModPictureEngine.shared?.draw(
            on: surface, with: pipeline, inputs: values, frame: SIMD4(Float(size.width), Float(size.height), opacity, 0), images: [shader.usesImage ? coverTexture : nil, sound?.spectrum, sound?.waveform],
            owner: ObjectIdentifier(self), brush: brush
        ) == true
    }

    private func set(_ name: String, _ numbers: [Float]) {
        guard let place = places[name], let count = shader.map({ Int($0.inputs[place].size) }), count <= numbers.count else { return }
        for index in 0..<count { values[place * 4 + index] = numbers[index] }
    }
}

/// 着色器里的 `spectrum` 和 `waveform`：各是一条一个点高的图，里面是数值不是颜色
private final class ModSoundTextures {
    private let strips: ModStrips
    private let bands: Strip?
    private let wave: Strip?

    init(_ strips: ModStrips, _ shader: MetalShader, _ device: any MTLDevice) {
        self.strips = strips
        bands = shader.usesSpectrum ? Strip(device, points: Int(ModStrips.companion.BANDS)) : nil
        wave = shader.usesWaveform ? Strip(device, points: Int(ModStrips.companion.POINTS)) : nil
        fill()
    }

    var spectrum: (any MTLTexture)? { bands?.current }
    var waveform: (any MTLTexture)? { wave?.current }
    /// 画面停着就不听，免得白白分析
    var isListening = false { didSet { strips.setListening(isListening: isListening) } }

    func advance(to time: Double) {
        strips.advance(nanos: Int64(time * 1_000_000_000))
        fill()
    }

    func freeze(at time: Double) {
        strips.freeze(seconds: Float(time), level: 0.6)
        fill()
    }

    private func fill() {
        bands?.fill(strips.doCopySpectrum(target:))
        wave?.fill(strips.doCopyWaveform(target:))
    }

    private final class Strip {
        private let points: Int
        private let textures: [any MTLTexture]
        private var turn = 0
        private var numbers: [Float]
        private var halves: [Float16]

        /// 上一张可能还在画，几张轮流用
        init?(_ device: any MTLDevice, points: Int) {
            let layout = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rg16Float, width: points, height: 1, mipmapped: false)
            layout.usage = .shaderRead
            textures = (0..<3).compactMap { _ in device.makeTexture(descriptor: layout) }
            self.points = points
            numbers = .init(repeating: 0, count: points * 2)
            halves = .init(repeating: 0, count: points * 2)
            if textures.count < 3 { return nil }
        }

        var current: any MTLTexture { textures[turn] }

        func fill(_ write: (UnsafeMutableRawPointer) -> Void) {
            numbers.withUnsafeMutableBytes { write($0.baseAddress!) }
            for index in numbers.indices { halves[index] = Float16(numbers[index]) }
            turn = (turn + 1) % textures.count
            textures[turn].replace(region: MTLRegionMake2D(0, 0, points, 1), mipmapLevel: 0, withBytes: halves, bytesPerRow: halves.count * MemoryLayout<Float16>.stride)
        }
    }
}

/// 盯着真实的帧间隔和显卡花的时间。切歌、开关面板造成的短暂卡顿只占一小段，不会触发
struct ModFrameGuard {
    enum Verdict { case running, smooth, slowDown, stop }

    let patience: Int
    private var spent = 0.0
    private var slow = 0.0
    private var slowWindows = 0
    private var isBehind = false

    init(patience: Int) { self.patience = patience }

    /// [isLate] 是轮到画的时候上一帧还没画完，空的表示降了帧率、这一下本来就不画
    mutating func next(gap: Double, expected: Double, gpu: Double, isLate: Bool?) -> Verdict {
        // 一帧就占住显卡这么久，不必等它拖满一段时间
        if gpu > 0.25 { return .stop }
        spent += gap
        // 从该画却没画成到下一帧真的画出去，看到的都是旧的那张
        if isLate == true { isBehind = true }
        if isBehind || gap > max(0.028, expected * 1.7) || gpu > 0.014 { slow += gap }
        if isLate == false { isBehind = false }
        guard spent >= 1.5 else { return .running }
        let isSlow = slow * 2 > spent
        (spent, slow) = (0, 0)
        slowWindows = isSlow ? slowWindows + 1 : 0
        return !isSlow ? .smooth : slowWindows > patience ? .stop : .slowDown
    }
}

/// 显卡那边画完了没有
nonisolated final class ModBrush: Sendable {
    let isBusy = Atomic(false)
}

/// 所有模组画面共用的显卡队列。同样的源码只编译一次
final class ModPictureEngine {
    static let shared = ModPictureEngine()

    let device: any MTLDevice
    private let queue: any MTLCommandQueue
    private var pipelines: [String: any MTLRenderPipelineState] = [:]
    private var costs: [ObjectIdentifier: Double] = [:]

    private init?() {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else { return nil }
        (self.device, self.queue) = (device, queue)
    }

    func pipeline(for source: String) async throws -> any MTLRenderPipelineState {
        if let ready = pipelines[source] { return ready }
        let library = try await device.makeLibrary(source: source, options: nil)
        let descriptor = MTLRenderPipelineDescriptor()
        descriptor.vertexFunction = library.makeFunction(name: "modVertex")
        descriptor.fragmentFunction = library.makeFunction(name: "modFragment")
        descriptor.colorAttachments[0].pixelFormat = .bgra8Unorm
        let made = try await device.makeRenderPipelineState(descriptor: descriptor)
        if pipelines.count >= 16 { pipelines.removeAll() }
        pipelines[source] = made
        return made
    }

    /// 封面铺满一个正方形，和界面上显示的裁法一样
    func texture(of image: UIImage) -> (any MTLTexture)? {
        let side = min(1080, min(image.size.width, image.size.height) * image.scale)
        guard side > 0 else { return nil }
        let format = UIGraphicsImageRendererFormat()
        (format.scale, format.opaque, format.preferredRange) = (1, true, .standard)
        let square = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let grow = side / min(image.size.width, image.size.height), size = CGSize(width: image.size.width * grow, height: image.size.height * grow)
            image.draw(in: CGRect(x: (side - size.width) / 2, y: (side - size.height) / 2, width: size.width, height: size.height))
        }
        return square.cgImage.flatMap { try? MTKTextureLoader(device: device).newTexture(cgImage: $0, options: [.SRGB: false]) }
    }

    /// 上一帧在显卡上花了几秒
    func lastCost(of owner: ObjectIdentifier) -> Double { costs.removeValue(forKey: owner) ?? 0 }

    /// 系统暂时不给画布时返回假。上一帧还没画完也是：再要一张画布会在主线程上一直等，画面重的时候手指也跟着卡
    func draw(on surface: CAMetalLayer, with pipeline: any MTLRenderPipelineState, inputs: [Float], frame: SIMD4<Float>, images: [(any MTLTexture)?], owner: ObjectIdentifier, brush: ModBrush) -> Bool {
        guard surface.drawableSize.width > 0, !brush.isBusy.exchange(true, ordering: .acquiring) else { return false }
        var isSent = false
        defer { if !isSent { brush.isBusy.store(false, ordering: .releasing) } }
        guard let drawable = surface.nextDrawable(), let buffer = queue.makeCommandBuffer() else { return false }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = drawable.texture
        pass.colorAttachments[0].loadAction = .dontCare
        pass.colorAttachments[0].storeAction = .store
        guard let encoder = buffer.makeRenderCommandEncoder(descriptor: pass) else { return false }
        let numbers = inputs.isEmpty ? [0, 0, 0, 0] : inputs
        var frame = frame
        encoder.setRenderPipelineState(pipeline)
        encoder.setFragmentBytes(numbers, length: numbers.count * MemoryLayout<Float>.stride, index: 0)
        encoder.setFragmentBytes(&frame, length: MemoryLayout<SIMD4<Float>>.stride, index: 1)
        for (index, image) in images.enumerated() where image != nil { encoder.setFragmentTexture(image, index: index) }
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        encoder.endEncoding()
        buffer.present(drawable)
        buffer.addCompletedHandler { @Sendable [weak self] done in
            // 显卡报错多半是画得太久被系统掐断了
            let cost = done.error == nil ? done.gpuEndTime - done.gpuStartTime : 1
            brush.isBusy.store(false, ordering: .releasing)
            Task { @MainActor in self?.costs[owner] = cost }
        }
        buffer.commit()
        isSent = true
        return true
    }
}
