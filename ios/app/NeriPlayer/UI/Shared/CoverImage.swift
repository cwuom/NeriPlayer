import SwiftUI

/// 方形封面。先显示占位，图到了淡入；内存里有的直接显示，不闪
struct CoverImage: View {
    let reference: String?
    let size: CGFloat
    var cornerRadius: CGFloat = 8
    var symbol = "music.note"
    /// 大卡片用不着满分辨率，少占内存
    var maxPixels = 1080

    @Environment(\.displayScale) private var displayScale
    @Environment(\.isMeasuring) private var isMeasuring
    @State private var picture = Fetched<UIImage>()

    private var image: UIImage? {
        let pixels = min(maxPixels, Int(size * displayScale))
        return picture.value(for: reference, ready: { ImagePipeline.shared.cached($0, pixels: pixels) }) {
            await ImagePipeline.shared.image($0, pixels: pixels)
        } ?? reference.flatMap { ImagePipeline.shared.smaller($0, than: pixels) }
    }

    var body: some View {
        if isMeasuring { Color.clear.frame(width: size, height: size) } else { cover }
    }

    private var cover: some View {
        let image = image
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        return ZStack {
            Rectangle().fill(.fill.tertiary)
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)
                    .transition(.opacity)
            } else {
                Image(systemName: symbol)
                    .font(.system(size: size * (size < 40 ? 0.46 : 0.3), weight: .medium))
                    .foregroundStyle(.tertiary)
            }
        }
        .frame(width: size, height: size)
        .clipShape(shape)
        .overlay { shape.strokeBorder(.primary.opacity(0.08), lineWidth: 0.5) }
        .accessibilityHidden(true)
        // 断网时没取到的，再次出现时重试
        .onAppear { _ = self.image }
    }
}

/// 任意比例的网络图片，填满给它的地方。[symbol] 为空时没有载入就什么也不画，露出垫在下面的内容
struct WebPicture: View {
    let reference: String?
    let size: CGSize
    var cornerRadius: CGFloat = 0
    var symbol: String?

    @Environment(\.displayScale) private var displayScale
    @Environment(\.isMeasuring) private var isMeasuring
    @State private var picture = Fetched<UIImage>()

    var body: some View {
        if isMeasuring { Color.clear.frame(width: size.width, height: size.height) } else { content }
    }

    @ViewBuilder
    private var content: some View {
        // 按长边解码，窄的那边裁掉以后也还清楚
        let pixels = min(1080, Int(max(size.width, size.height) * displayScale)), shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let image = picture.value(for: reference, ready: { ImagePipeline.shared.cached($0, pixels: pixels) }) { await ImagePipeline.shared.image($0, pixels: pixels) }
        ZStack {
            if let image {
                Image(uiImage: image).resizable().aspectRatio(contentMode: .fill).transition(.opacity)
            } else if let symbol {
                Rectangle().fill(.fill.tertiary)
                Image(systemName: symbol).font(.title).foregroundStyle(.tertiary)
            } else {
                Color.clear
            }
        }
        .frame(width: size.width, height: size.height)
        .clipShape(shape)
        .overlay { shape.strokeBorder(.primary.opacity(0.08), lineWidth: 0.5) }
        .accessibilityHidden(true)
    }
}

/// 一个标识对应一份要异步取的东西。从 `body` 里发起，不靠 `task`：
/// 页面被别的页面盖住时插进来的视图，系统不会补发出现事件，图会一直空着
@Observable
final class Fetched<Value> {
    private var fetched: (key: String, value: Value)?
    /// 本来就在内存里的也要自己留着：进后台时缓存会被系统清掉，回来得还在。留住它不会让界面多刷新一次
    @ObservationIgnored private var held: (key: String, value: Value)?
    @ObservationIgnored private var requested: String?
    /// 试完几次还是没取到的那一个。只有大图页会看它，别处照旧留着占位
    private var failed: String?
    /// 没取到时隔一会儿再试，次数用完就算了
    private static var waits: [Duration] { [.seconds(2), .seconds(6), .seconds(20)] }

    func value(for key: String?, ready: (String) -> Value? = { _ in nil }, fetch: @escaping (String) async -> Value?) -> Value? {
        guard let key else { return nil }
        if let fetched, fetched.key == key { return fetched.value }
        if let held, held.key == key { return held.value }
        if let value = ready(key) {
            held = (key, value)
            return value
        }
        guard requested != key else { return nil }
        requested = key
        Task { [weak self] in
            var value = await fetch(key)
            for wait in Self.waits where value == nil {
                try? await Task.sleep(for: wait)
                guard self?.requested == key else { return }
                value = await fetch(key)
            }
            guard let self, requested == key else { return }
            requested = nil
            guard let value else { return failed = key }
            withAnimation(.easeOut(duration: 0.22)) { self.fetched = (key, value) }
        }
        return nil
    }

    func hasFailed(_ key: String) -> Bool { failed == key }

    /// 放开以后，下一次来要就会重新取
    func retry() { failed = nil }
}
