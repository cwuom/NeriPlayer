import CoreImage
import SwiftUI

/// 播放页背景，三种都和安卓一致：流动的颜色、模糊的封面，或者只有一层从封面取来的暗色
struct PlayerBackground: View {
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled

    var body: some View {
        let look = app.settings.look, palette = app.player.backdrop.palette, scene = app.mods.scene
        ZStack {
            switch look.playerBackground {
            case _ where scene.background != nil: CalmColor(palette: palette)
            case .flowing where FluidBackground.isSupported:
                FluidBackground(
                    palette: palette.tuned(by: scene.tuning), speed: scene.tuning?.speed ?? 1, reactivity: Float(scene.tuning?.reactivity ?? 1), isMoving: !reduceMotion && !lowPower && scenePhase != .background, isPlaying: app.player.isAdvancing,
                    pulse: look.followsMusic ? { app.sound.pulse() } : nil
                )
            case .blurred: BlurredCover(image: app.player.artwork, blur: look.coverBlur, shade: look.coverShade, palette: palette)
            default: CalmColor(palette: palette)
            }
            if let layer = scene.background { ModPicture(layer: layer, patience: ModPicture.backgroundPatience, shortSide: 540).id(layer.key) }
            ModLayers(layers: scene.backdrop)
        }
        .ignoresSafeArea()
        .onReceive(NotificationCenter.default.publisher(for: .NSProcessInfoPowerStateDidChange).receive(on: DispatchQueue.main)) { _ in
            lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        }
        .accessibilityHidden(true)
    }
}

/// 封面的暗色，上方一团柔光，上下两头压暗
private struct CalmColor: View {
    let palette: CoverPalette

    var body: some View {
        let tone = palette.backdrop, lit = tone + (SIMD3(repeating: 1) - tone) * 0.14
        GeometryReader { proxy in
            color(tone)
                .overlay {
                    RadialGradient(
                        colors: [color(lit), color(lit).opacity(0)], center: .init(x: 0.5, y: 0.24),
                        startRadius: 0, endRadius: max(proxy.size.width, proxy.size.height) * 0.62
                    )
                }
                .overlay { LinearGradient(stops: [.init(color: .clear, location: 0.55), .init(color: .black.opacity(0.28), location: 1)], startPoint: .top, endPoint: .bottom) }
                .overlay { LinearGradient(colors: [.black.opacity(0.12), .clear], startPoint: .top, endPoint: .bottom) }
        }
        .animation(.easeInOut(duration: 0.45), value: palette)
    }

    private func color(_ value: SIMD3<Float>) -> Color { Color(red: Double(value.x), green: Double(value.y), blue: Double(value.z)) }
}

private struct BlurredCover: View {
    let image: UIImage?
    let blur: Double
    let shade: Double
    let palette: CoverPalette
    @State private var shown: UIImage?

    var body: some View {
        CalmColor(palette: palette)
            .overlay {
                if let shown { Image(uiImage: shown).resizable().scaledToFill().id(ObjectIdentifier(shown)).transition(.opacity) }
            }
            .clipped()
            .overlay { Color.black.opacity(shade) }
            .animation(.easeInOut(duration: 0.45), value: shown)
            .task(id: Request(image: image.map(ObjectIdentifier.init), blur: blur)) {
                // 拖滑块时不用每一格都算
                try? await Task.sleep(for: .milliseconds(shown == nil ? 0 : 60))
                guard !Task.isCancelled else { return }
                let made = if let cover = image?.cgImage { await Self.render(cover, blur: blur) } else { UIImage?.none }
                if !Task.isCancelled { shown = made }
            }
    }

    private struct Request: Equatable { var image: ObjectIdentifier?; var blur: Double }

    /// 模糊以后没有细节，先缩小再算又快又省内存。强度按 1080 像素的封面计
    @concurrent
    private nonisolated static func render(_ cover: CGImage, blur: Double) async -> UIImage? {
        guard blur > 0 else { return UIImage(cgImage: cover) }
        let shrink = max(1, min(8, blur / 4)), side = 1080 / shrink
        let source = CIImage(cgImage: cover), scale = side / max(source.extent.width, source.extent.height)
        let small = source.transformed(by: .init(scaleX: min(1, scale), y: min(1, scale)))
        let soft = small.clampedToExtent().applyingGaussianBlur(sigma: blur / shrink).cropped(to: small.extent)
        return CIContext().createCGImage(soft, from: soft.extent.integral).map { UIImage(cgImage: $0) }
    }
}
