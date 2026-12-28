import CoreImage
import Observation
import SwiftUI
import UIKit

/// 用户自己选的背景图。原图压到屏幕够用的大小存在本机，模糊提前算好，滚动时不用再算
@Observable
final class Wallpaper {
    private(set) var image: UIImage?
    @ObservationIgnored private let file = URL.applicationSupportDirectory.appending(path: "wallpaper.jpg")
    @ObservationIgnored private var original: UIImage?
    @ObservationIgnored private var rendering: Task<Void, Never>?
    /// 选一张或清除一次就加一。照片可能要从云端下载，等到的时候也许早就换了主意
    @ObservationIgnored private var turn = 0

    /// 启动时调用，没设过背景就什么都不做
    func load(blur: Double) {
        guard original == nil, let saved = UIImage(contentsOfFile: file.path) else { return }
        original = saved
        render(blur: blur, delay: false)
    }

    /// 换成刚选的那张。等的时候又选了别的或清除了，就什么都不做，返回 nil
    func set(blur: () -> Double, reading: () async -> Data?) async -> Bool? {
        turn += 1
        let mine = turn
        guard let data = await reading() else { return mine == turn ? false : nil }
        let picture = await ImagePipeline.decode(data, pixels: 2048)
        guard mine == turn else { return nil }
        guard let picture, let encoded = picture.jpegData(compressionQuality: 0.88), (try? encoded.write(to: file, options: .atomic)) != nil else { return false }
        original = picture
        // 等的时候可能又拖过滑块
        render(blur: blur(), delay: false)
        return true
    }

    func remove() {
        turn += 1
        rendering?.cancel()
        original = nil
        withAnimation(Motion.gentle) { image = nil }
        try? FileManager.default.removeItem(at: file)
    }

    /// 拖动滑块时只算停下来的那一次
    func render(blur: Double, delay: Bool = true) {
        guard let original else { return }
        rendering?.cancel()
        rendering = Task {
            if delay { try? await Task.sleep(for: .milliseconds(60)) }
            guard !Task.isCancelled else { return }
            let result = await Self.blurred(original, radius: blur)
            guard !Task.isCancelled else { return }
            withAnimation(Motion.gentle) { image = result }
        }
    }

    @concurrent
    nonisolated private static func blurred(_ image: UIImage, radius: Double) async -> UIImage {
        guard radius >= 0.5, let source = CIImage(image: image) else { return image }
        // 越模糊越看不出细节，小图上算又快又省内存
        let scale = min(1, 900 / max(source.extent.width, source.extent.height))
        let small = source.transformed(by: .init(scaleX: scale, y: scale))
        let soft = small.clampedToExtent().applyingGaussianBlur(sigma: radius * scale * 2).cropped(to: small.extent)
        let context = CIContext(options: [.cacheIntermediates: false])
        return context.createCGImage(soft, from: soft.extent).map { UIImage(cgImage: $0) } ?? image
    }
}

/// 给一页铺上背景图。没设背景时和系统原来的样子完全一样
struct PageBackdrop: ViewModifier {
    let isOn: Bool
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        if isOn { framed(content) } else { content }
    }

    private func framed(_ content: Content) -> some View {
        let image = app.wallpaper.image
        return content
            .environment(\.hasBackdrop, true)
            .scrollContentBackground(image == nil ? .automatic : .hidden)
            .containerBackground(for: .navigation) {
                if let image {
                    Color(.systemBackground).overlay {
                        Image(uiImage: image).resizable().scaledToFill().opacity(app.settings.look.wallpaperOpacity)
                    }
                    .clipped()
                    .accessibilityHidden(true)
                } else {
                    Color(.systemBackground)
                }
            }
    }
}

extension EnvironmentValues {
    /// 音效页既在设置里，也会从播放页弹出来；弹出来的面板不铺背景图，再往里走的页面要跟着它
    @Entry var hasBackdrop = false
}

extension View {
    func pageBackdrop(_ isOn: Bool = true) -> some View { modifier(PageBackdrop(isOn: isOn)) }
}

/// 触感反馈，设置里能一起关掉
private struct Haptic<Trigger: Equatable>: ViewModifier {
    let feedback: SensoryFeedback
    let trigger: Trigger
    let condition: (Trigger, Trigger) -> Bool
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        content.sensoryFeedback(trigger: trigger) { old, new in app.settings.look.usesHaptics && condition(old, new) ? feedback : nil }
    }
}

extension View {
    func haptic<Trigger: Equatable>(_ feedback: SensoryFeedback, trigger: Trigger, when condition: @escaping (Trigger, Trigger) -> Bool = { _, _ in true }) -> some View {
        modifier(Haptic(feedback: feedback, trigger: trigger, condition: condition))
    }
}
