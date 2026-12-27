import SwiftUI

/// 主题色。每种都备了浅色和深色两档，以及盖在上面的文字颜色
enum AccentChoice: String, CaseIterable, Identifiable {
    case neri, rose, amber, green, teal, violet, graphite, custom

    var id: Self { self }

    /// 现成的几种，自己挑的不在里面
    static let presets = allCases.filter { $0 != .custom }

    var color: Color {
        switch self {
        case .custom: .accentColor
        case .neri: Color(light: 0x3B5BA5, dark: 0x93AEF0)
        case .rose: Color(light: 0xC2335A, dark: 0xFF8FAB)
        case .amber: Color(light: 0xA85A12, dark: 0xF2B36B)
        case .green: Color(light: 0x2B7D4F, dark: 0x7FD3A0)
        case .teal: Color(light: 0x19768A, dark: 0x74CBDD)
        case .violet: Color(light: 0x7447B5, dark: 0xC2A4F5)
        case .graphite: Color(light: 0x3A3F47, dark: 0xD3D7DE)
        }
    }

    var onColor: Color { Color(light: 0xFFFFFF, dark: 0x14171D) }

    var title: LocalizedStringKey {
        switch self {
        case .neri: "黛蓝"
        case .rose: "玫红"
        case .amber: "琥珀"
        case .green: "松绿"
        case .teal: "湖青"
        case .violet: "堇紫"
        case .graphite: "石墨"
        case .custom: "自定义颜色"
        }
    }
}

extension AppSettings {
    var accentColor: Color {
        guard accent == .custom else { return accent.color }
        let pair = AccentShade.pair(look.customAccent)
        return Color(light: pair.light, dark: pair.dark)
    }
}

/// 自己挑的颜色可能太浅或太深，调到上面的字看得清为止
nonisolated enum AccentShade {
    static func pair(_ hex: UInt32) -> (light: UInt32, dark: UInt32) { pair(light: hex, dark: hex) }

    static func pair(light: UInt32, dark: UInt32) -> (light: UInt32, dark: UInt32) {
        var light = parts(light), dark = parts(dark)
        while contrast(light, SIMD3(1, 1, 1)) < 3.6 { light *= 0.94 }
        while contrast(dark, parts(0x14171D)) < 6 { dark += (SIMD3(1, 1, 1) - dark) * 0.08 }
        return (packed(light), packed(dark))
    }

    static func hex(_ color: UIColor) -> UInt32 {
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
        color.getRed(&red, green: &green, blue: &blue, alpha: nil)
        return packed(SIMD3(red, green, blue))
    }

    private static func parts(_ hex: UInt32) -> SIMD3<Double> { SIMD3(Double(hex >> 16 & 0xFF), Double(hex >> 8 & 0xFF), Double(hex & 0xFF)) / 255 }

    private static func packed(_ value: SIMD3<Double>) -> UInt32 {
        let bytes = (value.clamped(lowerBound: .zero, upperBound: SIMD3(1, 1, 1)) * 255).rounded(.toNearestOrAwayFromZero)
        return UInt32(bytes.x) << 16 | UInt32(bytes.y) << 8 | UInt32(bytes.z)
    }

    private static func contrast(_ a: SIMD3<Double>, _ b: SIMD3<Double>) -> Double {
        let high = max(luminance(a), luminance(b)), low = min(luminance(a), luminance(b))
        return (high + 0.05) / (low + 0.05)
    }

    private static func luminance(_ value: SIMD3<Double>) -> Double {
        func linear(_ part: Double) -> Double { part <= 0.04045 ? part / 12.92 : pow((part + 0.055) / 1.055, 2.4) }
        return linear(value.x) * 0.2126 + linear(value.y) * 0.7152 + linear(value.z) * 0.0722
    }
}

enum AppearanceChoice: String, CaseIterable, Identifiable {
    case system, light, dark

    var id: Self { self }

    /// 设在窗口上，盖在上面的引导页和面板也一起变。用 preferredColorScheme 的话，盖着别的页面时只有第一次切换有用
    func apply() {
        for scene in UIApplication.shared.windowScenes {
            switch self {
            case .system: scene.traitOverrides.remove(UITraitUserInterfaceStyle.self)
            case .light: scene.traitOverrides.userInterfaceStyle = .light
            case .dark: scene.traitOverrides.userInterfaceStyle = .dark
            }
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .system: "跟随系统"
        case .light: "浅色"
        case .dark: "深色"
        }
    }
}

extension UIApplication {
    /// 收起键盘。输入法里没选完的字会先落进输入框，要改输入框的话放在这之后
    func hideKeyboard() { sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }

    var windowScenes: [UIWindowScene] { connectedScenes.compactMap { $0 as? UIWindowScene } }
}

extension EnvironmentValues {
    /// 铺在主题色上的文字和图标用的颜色
    @Entry var onAccent: Color = .white
}

extension Color {
    nonisolated init(hex: UInt32) {
        self.init(red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }

    nonisolated init(light: UInt32, dark: UInt32) {
        // SwiftUI 会在后台线程取颜色，这个闭包不能归主线程
        let day = UIColor(Color(hex: light)), night = UIColor(Color(hex: dark))
        self.init(uiColor: UIColor { @Sendable traits in traits.userInterfaceStyle == .dark ? night : day })
    }
}

/// 纯色块卡片：左上图标、左下文字，右下角斜放一张封面。资料库入口和分类共用
struct ColorTile: View {
    let title: Text
    var detail: String?
    let symbol: String
    let color: Color
    var cover: String?
    var height: CGFloat = 92

    var body: some View {
        ZStack(alignment: .topLeading) {
            color
            Group {
                if let cover {
                    CoverImage(reference: cover, size: 62, cornerRadius: 8).shadow(color: .black.opacity(0.25), radius: 8, y: 3)
                } else {
                    Image(systemName: symbol).font(.system(size: 46, weight: .semibold)).foregroundStyle(.white.opacity(0.2)).frame(width: 62, height: 62)
                }
            }
            .rotationEffect(.degrees(16))
            .offset(x: 12, y: 10)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                if cover != nil { Image(systemName: symbol).font(.system(size: 15, weight: .bold)) }
                Spacer(minLength: 0)
                title.font(.subheadline.weight(.bold)).lineLimit(1)
                if let detail { Text(detail).font(.caption.weight(.medium).monospacedDigit()).opacity(0.8).contentTransition(.numericText()) }
            }
            .padding(12)
        }
        .foregroundStyle(.white)
        .frame(height: height)
        .clipShape(.rect(cornerRadius: 14, style: .continuous))
        .contentShape(.rect(cornerRadius: 14, style: .continuous))
    }
}

/// 歌单封面：够四张不同的就拼成田字格，不够就用第一张
struct MosaicCover: View {
    let covers: [String]
    let size: CGFloat
    var cornerRadius: CGFloat = 10
    var symbol = "music.note.list"

    var body: some View {
        if covers.count >= 4 {
            let half = size / 2
            VStack(spacing: 0) {
                HStack(spacing: 0) { piece(0, half); piece(1, half) }
                HStack(spacing: 0) { piece(2, half); piece(3, half) }
            }
            // 先拼成一张再裁圆角。不加的话系统给每一格各套一层遮罩，一页封面画一帧要多画两百多遍
            .compositingGroup()
            .clipShape(.rect(cornerRadius: cornerRadius, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: cornerRadius, style: .continuous).strokeBorder(.primary.opacity(0.08), lineWidth: 0.5) }
        } else {
            CoverImage(reference: covers.first, size: size, cornerRadius: cornerRadius, symbol: symbol)
        }
    }

    private func piece(_ index: Int, _ side: CGFloat) -> some View {
        CoverImage(reference: covers[index], size: side, cornerRadius: 0)
    }
}
