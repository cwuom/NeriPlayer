import SwiftUI
import UIKit

/// 一张封面的颜色和模糊过的底图。卡片拿它们做底，来回滚动不重复算
nonisolated final class CoverTone: Sendable {
    let palette: Palette
    /// 亮的地方已经压过，上面放白字看得清
    let base: CGImage?

    private init(palette: Palette, base: CGImage?) { (self.palette, self.base) = (palette, base) }

    private nonisolated(unsafe) static let memory: NSCache<NSString, CoverTone> = {
        let cache = NSCache<NSString, CoverTone>()
        // 一份大约 40 KB
        cache.countLimit = 160
        return cache
    }()

    static func cached(_ reference: String) -> CoverTone? { memory.object(forKey: reference as NSString) }

    static func load(_ reference: String) async -> CoverTone? {
        if let known = cached(reference) { return known }
        guard let picture = await ImagePipeline.shared.image(reference, pixels: 160), let image = picture.cgImage else { return nil }
        async let palette = Palette.extract(from: picture)
        async let base = Backdrop.card(from: image)
        let tone = await CoverTone(palette: palette, base: base)
        memory.setObject(tone, forKey: reference as NSString)
        return tone
    }
}

extension Fetched where Value == CoverTone {
    func tone(of reference: String?) -> CoverTone? { value(for: reference, ready: { CoverTone.cached($0) }) { await CoverTone.load($0) } }
}

extension Color {
    /// 铺在大卡片下面的淡色，`turn` 是在色环上转过去多少。浅色时近乎白，深色时近乎黑，上面的字两种都看得清
    static func wash(_ color: Color, turn: CGFloat = 0) -> Color {
        Color(uiColor: UIColor { @Sendable [base = UIColor(color)] traits in
            var (hue, saturation, brightness, alpha) = (CGFloat(0), CGFloat(0), CGFloat(0), CGFloat(0))
            base.resolvedColor(with: traits).getHue(&hue, saturation: &saturation, brightness: &brightness, alpha: &alpha)
            let isDark = traits.userInterfaceStyle == .dark
            // 灰的主题色转出来也要是灰的
            let depth = min(1, saturation * 1.6)
            return UIColor(hue: (hue + turn).truncatingRemainder(dividingBy: 1), saturation: depth * (isDark ? 0.46 : 0.17), brightness: isDark ? 0.27 : 0.985, alpha: 1)
        })
    }
}
