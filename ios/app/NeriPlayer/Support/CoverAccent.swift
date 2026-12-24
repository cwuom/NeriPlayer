import SwiftUI

/// 跟随封面的主题色。先和安卓一样挑出封面的颜色，再配成浅色、深色两档，上面的字都看得清
nonisolated enum CoverAccent {
    static func color(_ cut: ColorCut) -> Color {
        let pair = pair(seed(cut))
        return Color(light: pair.light, dark: pair.dark)
    }

    static func seed(_ cut: ColorCut) -> RGB { steadied(cut.theme ?? cut.vibrant?.color ?? cut.muted?.color ?? cut.dominant?.color ?? .gray) }

    static func pair(_ seed: RGB) -> (light: UInt32, dark: UInt32) {
        let hsl = seed.hsl
        // 太灰的颜色像是按不了，太艳的又刺眼
        let light = RGB(HSL(h: hsl.h, s: min(0.72, max(0.40, hsl.s)), l: min(0.46, max(0.34, hsl.l))))
        let dark = RGB(HSL(h: hsl.h, s: min(0.85, max(0.50, hsl.s)), l: min(0.80, max(0.70, hsl.l))))
        return AccentShade.pair(light: light.hex, dark: dark.hex)
    }

    /// 接近黑色和灰色的封面没有可信的色相，越黑越灰就越往蓝色靠
    private static func steadied(_ color: RGB) -> RGB {
        var hsl = color.hsl
        let weight = min(1, max(0, (0.28 - hsl.l) / 0.22, (0.12 - hsl.s * hsl.span) / 0.12))
        guard weight > 0 else { return color }
        let turn = (218 - hsl.h + 540).truncatingRemainder(dividingBy: 360) - 180
        hsl.h = (hsl.h + turn * weight + 360).truncatingRemainder(dividingBy: 360)
        hsl.s += (0.62 - hsl.s) * weight
        hsl.l += (0.52 - hsl.l) * weight
        return RGB(hsl)
    }
}
