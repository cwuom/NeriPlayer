import NeriCore
import SwiftUI

/// 十七种情绪，名字和颜色与安卓相同；`rawValue` 是数据里存的名字
nonisolated enum Mood: String, CaseIterable {
    case happy, energetic, euphoric, passionate, confident, sweet, romantic, healing, relaxed
    case calm, dreamy, longing, lonely, sad, heartbroken, melancholy, tense

    var title: LocalizedStringResource {
        switch self {
        case .happy: "欢快"
        case .energetic: "动感"
        case .euphoric: "亢奋"
        case .passionate: "激昂"
        case .confident: "自信"
        case .sweet: "甜蜜"
        case .romantic: "浪漫"
        case .healing: "治愈"
        case .relaxed: "放松"
        case .calm: "安静"
        case .dreamy: "梦幻"
        case .longing: "思念"
        case .lonely: "孤独"
        case .sad: "伤感"
        case .heartbroken: "心碎"
        case .melancholy: "忧郁"
        case .tense: "紧张"
        }
    }

    /// 色相、鲜艳程度、明度微调。同一明度下各情绪看上去一样重，没有哪种天生更抢眼
    private var tone: (hue: Double, chroma: Double, shift: Double) {
        switch self {
        case .happy: (88, 0.155, 0.05)
        case .energetic: (55, 0.165, 0)
        case .euphoric: (338, 0.185, 0)
        case .passionate: (28, 0.18, -0.04)
        case .confident: (303, 0.17, 0)
        case .sweet: (2, 0.12, 0.03)
        case .romantic: (12, 0.16, 0)
        case .healing: (150, 0.125, 0)
        case .relaxed: (180, 0.105, 0)
        case .calm: (215, 0.09, 0)
        case .dreamy: (292, 0.12, 0.02)
        case .longing: (320, 0.105, 0)
        case .lonely: (268, 0.105, 0)
        case .sad: (248, 0.125, 0)
        case .heartbroken: (356, 0.135, -0.06)
        case .melancholy: (276, 0.06, 0)
        case .tense: (112, 0.135, 0)
        }
    }

    /// 画在播放页的暗背景上，色相向封面的颜色靠拢一小步，免得撞在一起
    func onDark(near anchor: SIMD3<Float>) -> UIColor {
        var hue = tone.hue
        let lab = Self.oklab(anchor)
        // 近灰的颜色没有可靠的色相
        if hypot(lab.a, lab.b) >= 0.03 {
            let gap = (atan2(lab.b, lab.a) * 180 / .pi - hue + 540).truncatingRemainder(dividingBy: 360) - 180
            hue += min(14, max(-14, gap)) * (1 - abs(gap) / 360)
        }
        return UIColor(oklch: 0.80 + tone.shift, chroma: tone.chroma, hue: hue)
    }

    private static func oklab(_ color: SIMD3<Float>) -> (a: Double, b: Double) {
        func linear(_ value: Float) -> Double { value <= 0.04045 ? Double(value) / 12.92 : pow((Double(value) + 0.055) / 1.055, 2.4) }
        let r = linear(color.x), g = linear(color.y), b = linear(color.z)
        let l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        let m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        let s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
    }

    var color: Color {
        let tone = tone
        func shade(_ lightness: Double) -> UIColor { UIColor(oklch: lightness + tone.shift, chroma: tone.chroma, hue: tone.hue) }
        let dark = shade(0.80), light = shade(0.65)
        // SwiftUI 会在后台线程取颜色，这个闭包不能归主线程
        return Color(uiColor: UIColor { @Sendable traits in traits.userInterfaceStyle == .dark ? dark : light })
    }
}

extension UIColor {
    /// OKLCH 换算到 sRGB；广色域屏幕上超出 sRGB 的部分也能显示
    nonisolated convenience init(oklch lightness: Double, chroma: Double, hue: Double) {
        let angle = hue * .pi / 180, a = chroma * cos(angle), b = chroma * sin(angle)
        let l = pow(lightness + 0.3963377774 * a + 0.2158037573 * b, 3)
        let m = pow(lightness - 0.1055613458 * a - 0.0638541728 * b, 3)
        let s = pow(lightness - 0.0894841775 * a - 1.2914855480 * b, 3)
        func encode(_ value: Double) -> Double {
            let size = abs(value)
            return (value < 0 ? -1 : 1) * (size <= 0.0031308 ? 12.92 * size : 1.055 * pow(size, 1 / 2.4) - 0.055)
        }
        self.init(
            red: encode(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
            green: encode(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
            blue: encode(-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s),
            alpha: 1
        )
    }
}

struct TagChip: View {
    let text: String
    var count: Int?

    var body: some View {
        HStack(spacing: 6) {
            Text(verbatim: text)
            if let count { Text(count, format: .number).foregroundStyle(.secondary).monospacedDigit() }
        }
        .font(.footnote.weight(.medium))
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(.fill.tertiary, in: .capsule)
    }
}
