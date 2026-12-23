import SwiftUI
import UIKit

/// 歌词图片的样子。七种版式和安卓一致，坐标都按 1080 宽来排
nonisolated struct LyricCardStyle: Codable, Equatable, Sendable {
    enum Theme: String, Codable, CaseIterable, Identifiable, Sendable {
        case cover, poster, instant, vinyl, letter, solid, ticket
        var id: Self { self }
        var isSerif: Bool { self == .instant || self == .letter }
        var isCentered: Bool { self == .instant || self == .vinyl || self == .letter }

        var title: LocalizedStringResource {
            switch self {
            case .cover: "封面"
            case .poster: "海报"
            case .instant: "拍立得"
            case .vinyl: "唱片"
            case .letter: "信笺"
            case .solid: "纯色"
            case .ticket: "票根"
            }
        }
    }

    enum Ratio: String, Codable, CaseIterable, Identifiable, Sendable {
        case auto, square, portrait, story
        var id: Self { self }
        var heightPerWidth: CGFloat? { switch self { case .auto: nil; case .square: 1; case .portrait: 4.0 / 3; case .story: 16.0 / 9 } }
        var title: LocalizedStringResource {
            switch self {
            case .auto: "自适应"
            case .square: "1:1"
            case .portrait: "3:4"
            case .story: "9:16"
            }
        }
    }

    var theme = Theme.cover
    var ratio = Ratio.auto
    /// 0xRRGGBB，空的从封面取色
    var color: UInt32?
    var serif: Bool?
    var centered: Bool?
    var textScale = 1.0
    var blur = 0.6
    var showsTranslation = true
    var showsSong = true
    var showsBrand = true

    var isSerif: Bool { serif ?? theme.isSerif }
    var isCentered: Bool { centered ?? theme.isCentered }

    /// 换版式时，字体和对齐跟着新版式走
    mutating func apply(_ next: Theme) { (theme, serif, centered) = (next, nil, nil) }
}

nonisolated struct LyricCardContent: Equatable, Sendable {
    struct Line: Equatable, Sendable {
        var text: String
        var translation: String?
    }

    var title: String
    var artist: String
    var lines: [Line]
}

/// 用于排版和取色的一个颜色
nonisolated struct CardColor: Equatable, Sendable {
    var red: CGFloat, green: CGFloat, blue: CGFloat
    static let white = CardColor(red: 1, green: 1, blue: 1)
    static let dark = CardColor(red: 0.114, green: 0.11, blue: 0.13)

    init(red: CGFloat, green: CGFloat, blue: CGFloat) { (self.red, self.green, self.blue) = (red, green, blue) }

    init(hex: UInt32) { self.init(red: CGFloat(hex >> 16 & 255) / 255, green: CGFloat(hex >> 8 & 255) / 255, blue: CGFloat(hex & 255) / 255) }

    init(_ color: UIColor) {
        var (r, g, b, a) = (CGFloat.zero, CGFloat.zero, CGFloat.zero, CGFloat.zero)
        color.getRed(&r, green: &g, blue: &b, alpha: &a)
        self.init(red: min(1, max(0, r)), green: min(1, max(0, g)), blue: min(1, max(0, b)))
    }

    func ui(_ alpha: CGFloat = 1) -> UIColor { UIColor(red: red, green: green, blue: blue, alpha: alpha) }
    var brightness: CGFloat { red * 0.299 + green * 0.587 + blue * 0.114 }
    /// 在这个底色上看得清的字
    var ink: CardColor {
        func linear(_ value: CGFloat) -> CGFloat { value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return linear(red) * 0.2126 + linear(green) * 0.7152 + linear(blue) * 0.0722 > 0.42 ? .dark : .white
    }

    /// 同一个色相换明暗。灰色不强加饱和度，否则会凭空变红
    func toned(_ lightness: CGFloat, _ saturation: ClosedRange<CGFloat>) -> CardColor {
        let high = max(red, green, blue), low = min(red, green, blue), middle = (high + low) / 2, chroma = high - low
        var sat = chroma == 0 ? 0 : chroma / (1 - abs(2 * middle - 1))
        guard sat > 0.08 else { return CardColor(red: lightness, green: lightness, blue: lightness) }
        sat = min(saturation.upperBound, max(saturation.lowerBound, sat))
        var hue = high == red ? (green - blue) / chroma : high == green ? 2 + (blue - red) / chroma : 4 + (red - green) / chroma
        if hue < 0 { hue += 6 }
        let c = (1 - abs(2 * lightness - 1)) * sat, x = c * (1 - abs(hue.truncatingRemainder(dividingBy: 2) - 1)), m = lightness - c / 2
        let (r, g, b): (CGFloat, CGFloat, CGFloat) = switch Int(hue) {
        case 0: (c, x, 0)
        case 1: (x, c, 0)
        case 2: (0, c, x)
        case 3: (0, x, c)
        case 4: (x, 0, c)
        default: (c, 0, x)
        }
        return CardColor(red: r + m, green: g + m, blue: b + m)
    }
}
