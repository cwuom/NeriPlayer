import CoreGraphics
import Foundation

/// 从封面里挑出播放页流体背景的颜色。取色和调色的每一步都和安卓一致，同一张封面两边颜色一样
nonisolated struct CoverPalette: Equatable, Sendable {
    /// 依次是底色、点缀、亮、暗和过渡
    var fields: [SIMD3<Float>]
    var light: Float
    var saturation: Float
    /// 流体下面垫着的一层纯色
    var backdrop: SIMD3<Float>

    /// 没有封面时的颜色
    static let neutral = CoverPalette(
        fields: [[0.07, 0.27, 0.42], [0.35, 0.24, 0.20], [0.34, 0.12, 0.26], [0.17, 0.14, 0.34], [0.18, 0.34, 0.36]],
        light: -0.1, saturation: 0.2, backdrop: SIMD3(repeating: 18.0 / 255)
    )

    init(fields: [SIMD3<Float>], light: Float, saturation: Float, backdrop: SIMD3<Float>) {
        (self.fields, self.light, self.saturation, self.backdrop) = (fields, light, saturation, backdrop)
    }

    init?(_ image: CGImage) {
        guard let found = ColorCut(image) else { return nil }
        self.init(found)
    }

    init(_ found: ColorCut) {
        func first(_ choices: ColorCut.Swatch?...) -> RGB? { choices.compactMap { $0?.color }.first }
        let base = first(found.muted, found.dominant, found.darkMuted, found.vibrant) ?? .gray
        let accent = Self.accent([found.vibrant, found.lightVibrant, found.darkVibrant, found.dominant, found.muted].compactMap { $0?.color }, fallback: base)
        let light = first(found.lightVibrant, found.lightMuted) ?? accent
        let dark = first(found.darkVibrant, found.darkMuted) ?? accent.darkened(to: 0.44)
        let bridge = accent.blended(with: light, 0.5).blended(with: base, 0.24)
        let soft = [
            Self.soften(base, toward: base, as: .base), Self.soften(accent, toward: base, as: .accent), Self.soften(light, toward: base, as: .light),
            Self.soften(dark, toward: base, as: .dark), Self.soften(bridge, toward: base, as: .bridge)
        ]
        self.init(
            fields: soft.map(\.unit), light: min(0.12, max(-0.12, -0.06 + 0.12 * (soft[0].luma - 0.5))), saturation: 0.24,
            backdrop: Self.calm(found.theme ?? found.vibrant?.color ?? found.muted?.color ?? found.dominant?.color ?? .gray).unit
        )
    }

    // MARK: 调色

    private enum Role { case base, accent, light, dark, bridge }

    static func accent(_ choices: [RGB], fallback: RGB) -> RGB {
        var best: RGB?
        for color in choices where color.colorfulness > best?.colorfulness ?? -1 { best = color }
        let chosen = best.flatMap { $0.colorfulness >= 0.10 ? $0 : nil } ?? fallback
        if chosen.isColorless, fallback.isColorless { return chosen }
        var hsl = chosen.hsl
        guard hsl.s < 0.24 else { return chosen }
        let other = fallback.hsl
        guard hsl.s > 0.04 || other.s > 0.04 else { return chosen }
        if hsl.s <= 0.04 { hsl.h = other.h }
        return RGB(HSL(h: hsl.h, s: 0.48, l: min(0.68, max(0.40, hsl.l))))
    }

    private static func soften(_ raw: RGB, toward anchor: RGB, as role: Role) -> RGB {
        let from = raw.hsl, to = anchor.hsl
        let turn = abs(from.h - to.h).truncatingRemainder(dividingBy: 360)
        let clashes = min(turn, 360 - turn) > 105 && from.s > 0.28 && to.s > 0.20
        let (blend, scale, goal, pull): (Float, Float, Float, Float) = switch role {
        case .base: (0.08, 0.94, 0.34, 0.18)
        case .accent: (clashes ? 0.18 : 0.04, 1.14, 0.48, 0.18)
        case .light: (clashes ? 0.24 : 0.08, 1.02, 0.62, 0.24)
        case .dark: (clashes ? 0.42 : 0.22, 0.76, 0.18, 0.34)
        case .bridge: (0.20, 0.96, 0.46, 0.20)
        }
        var hsl = raw.blended(with: anchor, blend).hsl
        // 接近黑色时饱和度只是噪声，按真实的鲜艳程度带到新的明度上
        let chroma = hsl.s * hsl.span
        let floor: Float = hsl.s < 0.05 || anchor.isColorless ? 0 : role == .dark ? 0.10 : role == .accent ? 0.30 : 0.14
        hsl.l = min(0.66, max(0.12, hsl.l + (goal - hsl.l) * pull))
        hsl.s = min(role == .accent ? 0.70 : 0.64, max(floor, chroma / max(0.05, hsl.span) * scale))
        return RGB(hsl)
    }

    /// 垫底的颜色又暗又淡，只带一点封面的色相
    private static func calm(_ color: RGB) -> RGB {
        let hsl = color.hsl
        return RGB(HSL(h: hsl.h, s: min(0.30, hsl.s * 0.38), l: min(0.26, max(0.18, hsl.l)))).blended(with: RGB(18, 18, 18), 0.22)
    }
}

nonisolated struct HSL { var h: Float, s: Float, l: Float; var span: Float { 1 - abs(2 * l - 1) } }

/// 八位的颜色。舍入方式和安卓的 ColorUtils 一致
nonisolated struct RGB: Hashable, Sendable {
    var r: Int, g: Int, b: Int

    static let gray = RGB(128, 128, 128)

    init(_ r: Int, _ g: Int, _ b: Int) { (self.r, self.g, self.b) = (r, g, b) }

    init(_ hsl: HSL) {
        let c = hsl.span * hsl.s, m = hsl.l - 0.5 * c
        let x = c * (1 - abs((hsl.h / 60).truncatingRemainder(dividingBy: 2) - 1))
        let (red, green, blue): (Float, Float, Float) = switch Int(hsl.h) / 60 {
        case 0: (c, x, 0)
        case 1: (x, c, 0)
        case 2: (0, c, x)
        case 3: (0, x, c)
        case 4: (x, 0, c)
        default: (c, 0, x)
        }
        func byte(_ part: Float) -> Int { min(255, max(0, Int((255 * (part + m) + 0.5).rounded(.down)))) }
        self.init(byte(red), byte(green), byte(blue))
    }

    var hex: UInt32 { UInt32(r << 16 | g << 8 | b) }
    var unit: SIMD3<Float> { SIMD3(Float(r), Float(g), Float(b)) / 255 }
    var luma: Float { 0.2126 * unit.x + 0.7152 * unit.y + 0.0722 * unit.z }

    var hsl: HSL {
        let (r, g, b) = (unit.x, unit.y, unit.z)
        let high = max(r, g, b), low = min(r, g, b), delta = high - low, l = (high + low) / 2
        guard delta > 0 else { return HSL(h: 0, s: 0, l: l) }
        let h: Float = high == r ? ((g - b) / delta).truncatingRemainder(dividingBy: 6) : high == g ? (b - r) / delta + 2 : (r - g) / delta + 4
        let turned = (h * 60).truncatingRemainder(dividingBy: 360)
        return HSL(h: turned < 0 ? turned + 360 : turned, s: min(1, max(0, delta / (1 - abs(2 * l - 1)))), l: min(1, max(0, l)))
    }

    var colorfulness: Float { let hsl = hsl; return hsl.s * (0.45 + min(0.5, abs(hsl.l - 0.5))) }
    var isColorless: Bool { let hsl = hsl; return hsl.s * hsl.span < 0.06 }

    func blended(with other: RGB, _ amount: Float) -> RGB {
        func mix(_ a: Int, _ b: Int) -> Int { Int(Float(a) * (1 - amount) + Float(b) * amount) }
        return RGB(mix(r, other.r), mix(g, other.g), mix(b, other.b))
    }

    func darkened(to lightness: Float) -> RGB {
        var hsl = hsl
        hsl.l = min(hsl.l, lightness)
        return RGB(hsl)
    }
}

/// 中位切分取主色，再按六种口味各挑一个。算法来自 AndroidX Palette，挑出的颜色与它逐一相同
nonisolated struct ColorCut {
    struct Swatch: Equatable { var color: RGB; var population: Int }

    private(set) var swatches: [Swatch]
    private(set) var dominant: Swatch?
    private(set) var lightVibrant: Swatch?
    private(set) var vibrant: Swatch?
    private(set) var darkVibrant: Swatch?
    private(set) var lightMuted: Swatch?
    private(set) var muted: Swatch?
    private(set) var darkMuted: Swatch?

    init?(_ image: CGImage) {
        guard let pixels = Self.pixels(image) else { return nil }
        self.init(pixels, limit: 16)
    }

    init(_ pixels: [RGB], limit: Int) {
        var histogram = [Int](repeating: 0, count: 1 << 15)
        for pixel in pixels { histogram[(pixel.r >> 3) << 10 | (pixel.g >> 3) << 5 | pixel.b >> 3] += 1 }
        var colors = histogram.indices.filter { histogram[$0] > 0 }
        if colors.count <= limit {
            swatches = colors.map { Swatch(color: Self.full($0 >> 10, $0 >> 5 & 31, $0 & 31), population: histogram[$0]) }
        } else {
            var queue = VolumeQueue()
            queue.add(Box(colors, histogram, from: 0, through: colors.count - 1))
            while queue.boxes.count < limit, var box = queue.poll(), box.count > 1 {
                let half = box.split(&colors, histogram)
                queue.add(half)
                queue.add(box)
            }
            swatches = queue.boxes.map { $0.average(colors, histogram) }
        }
        for swatch in swatches where swatch.population > dominant?.population ?? 0 { dominant = swatch }
        let most = Float(dominant?.population ?? 1), found = swatches
        var used: Set<RGB> = []
        func pick(_ s: (Float, Float, Float), _ l: (Float, Float, Float)) -> Swatch? {
            var best: (swatch: Swatch, score: Float)?
            for swatch in found where !used.contains(swatch.color) {
                let hsl = swatch.color.hsl
                guard hsl.s >= s.0, hsl.s <= s.2, hsl.l >= l.0, hsl.l <= l.2 else { continue }
                let score = 0.24 * (1 - abs(hsl.s - s.1)) + 0.52 * (1 - abs(hsl.l - l.1)) + 0.24 * (Float(swatch.population) / most)
                if best.map({ score > $0.score }) ?? true { best = (swatch, score) }
            }
            if let best { used.insert(best.swatch.color) }
            return best?.swatch
        }
        let vivid: (Float, Float, Float) = (0.35, 1, 1), soft: (Float, Float, Float) = (0, 0.3, 0.4)
        let bright: (Float, Float, Float) = (0.55, 0.74, 1), middle: (Float, Float, Float) = (0.3, 0.5, 0.7), dim: (Float, Float, Float) = (0, 0.26, 0.45)
        lightVibrant = pick(vivid, bright)
        vibrant = pick(vivid, middle)
        darkVibrant = pick(vivid, dim)
        lightMuted = pick(soft, bright)
        muted = pick(soft, middle)
        darkMuted = pick(soft, dim)
    }

    /// 占地方又不灰的那种颜色，邻近的色相算在一起。黑白灰的封面没有
    var theme: RGB? {
        let total = Float(max(1, swatches.reduce(0) { $0 + $1.population }))
        let known = swatches.map { swatch in
            let hsl = swatch.color.hsl
            return (swatch: swatch, hue: hsl.h, chroma: hsl.s * hsl.span * 100, share: Float(swatch.population) / total)
        }
        var best: (color: RGB, score: Float)?
        for item in known where item.chroma >= 8 {
            let share = known.filter { other in other.chroma >= 5 && min(abs(other.hue - item.hue), 360 - abs(other.hue - item.hue)) < 15 }.reduce(0) { $0 + $1.share }
            guard share > 0.01 else { continue }
            let score = share * 70 + (item.chroma - 48) * (item.chroma < 48 ? 0.1 : 0.3)
            if score > best?.score ?? -.infinity { best = (item.swatch.color, score) }
        }
        return best?.color
    }

    /// 和安卓的 Palette 一样先缩到一万两千个像素左右
    private static func pixels(_ image: CGImage) -> [RGB]? {
        let ratio = min(1, (12_544 / Double(image.width * image.height)).squareRoot())
        let width = Int((Double(image.width) * ratio).rounded(.up)), height = Int((Double(image.height) * ratio).rounded(.up))
        guard width > 0, height > 0 else { return nil }
        var bytes = [UInt8](repeating: 0, count: width * height * 4)
        let drawn = bytes.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ) else { return false }
            context.interpolationQuality = .medium
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        return drawn ? (0..<width * height).map { RGB(Int(bytes[$0 * 4]), Int(bytes[$0 * 4 + 1]), Int(bytes[$0 * 4 + 2])) } : nil
    }

    private static func full(_ r: Int, _ g: Int, _ b: Int) -> RGB { RGB(r << 3 & 255, g << 3 & 255, b << 3 & 255) }

    private struct Box {
        var from: Int, through: Int
        var population = 0
        var low = SIMD3<Int>(repeating: .max), high = SIMD3<Int>(repeating: .min)
        var count: Int { through - from + 1 }
        var volume: Int { let size = high &- low &+ 1; return size.x * size.y * size.z }

        init(_ colors: [Int], _ histogram: [Int], from: Int, through: Int) {
            (self.from, self.through) = (from, through)
            fit(colors, histogram)
        }

        private mutating func fit(_ colors: [Int], _ histogram: [Int]) {
            (population, low, high) = (0, SIMD3(repeating: .max), SIMD3(repeating: .min))
            for index in from...through {
                let color = SIMD3(colors[index] >> 10, colors[index] >> 5 & 31, colors[index] & 31)
                population += histogram[colors[index]]
                low = pointwiseMin(low, color)
                high = pointwiseMax(high, color)
            }
        }

        mutating func split(_ colors: inout [Int], _ histogram: [Int]) -> Box {
            let size = high &- low
            // 最长的那一边放到最高位再排序
            let key: (Int) -> Int = size.x >= size.y && size.x >= size.z ? { $0 }
                : size.y >= size.x && size.y >= size.z ? { ($0 >> 5 & 31) << 10 | ($0 >> 10) << 5 | $0 & 31 }
                : { ($0 & 31) << 10 | ($0 >> 5 & 31) << 5 | $0 >> 10 }
            colors[from...through].sort { key($0) < key($1) }
            var point = from, seen = 0
            for index in from...through {
                seen += histogram[colors[index]]
                if seen >= population / 2 { point = min(through - 1, index); break }
            }
            let other = Box(colors, histogram, from: point + 1, through: through)
            through = point
            fit(colors, histogram)
            return other
        }

        func average(_ colors: [Int], _ histogram: [Int]) -> Swatch {
            var sum = SIMD3<Int>.zero, total = 0
            for color in colors[from...through] {
                let count = histogram[color]
                total += count
                sum = sum &+ SIMD3(color >> 10, color >> 5 & 31, color & 31) &* SIMD3(repeating: count)
            }
            func mean(_ value: Int) -> Int { Int((Float(value) / Float(total) + 0.5).rounded(.down)) }
            return Swatch(color: ColorCut.full(mean(sum.x), mean(sum.y), mean(sum.z)), population: total)
        }
    }

    /// 体积相同的盒子谁先出来会影响结果，所以照搬 Java 的二叉堆
    private struct VolumeQueue {
        private(set) var boxes: [Box] = []

        mutating func add(_ box: Box) {
            boxes.append(box)
            var at = boxes.count - 1
            while at > 0 {
                let parent = (at - 1) / 2
                if box.volume <= boxes[parent].volume { break }
                boxes[at] = boxes[parent]
                at = parent
            }
            boxes[at] = box
        }

        mutating func poll() -> Box? {
            guard let first = boxes.first, let last = boxes.popLast() else { return nil }
            guard !boxes.isEmpty else { return first }
            var at = 0
            while at < boxes.count / 2 {
                var child = 2 * at + 1
                if child + 1 < boxes.count, boxes[child].volume < boxes[child + 1].volume { child += 1 }
                if last.volume >= boxes[child].volume { break }
                boxes[at] = boxes[child]
                at = child
            }
            boxes[at] = last
            return first
        }
    }
}
