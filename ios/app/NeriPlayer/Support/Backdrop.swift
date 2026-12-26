import SwiftUI

/// 播放页背景的原料：流体用的颜色，和一张模糊过的小封面。
///
/// 模糊在 96 像素的小图上一次做完，显示时只是放大，不需要实时模糊
nonisolated final class Backdrop: Sendable, Equatable {
    let palette: CoverPalette
    /// 小组件和桌面上的卡片拿它铺底，亮的地方已经压到白字看得清
    let base: CGImage
    /// 主题色跟随封面时用的颜色，没有封面就没有
    let accent: Color?

    static let side = 96
    static let neutral: Backdrop = {
        let tones: [SIMD3<Float>] = [[0.20, 0.22, 0.34], [0.30, 0.24, 0.40], [0.14, 0.24, 0.34], [0.16, 0.16, 0.24]]
        let pixels = (0..<side * side).map { index -> SIMD3<Float> in
            let x = Float(index % side) / Float(side - 1), y = Float(index / side) / Float(side - 1)
            return (tones[0] * (1 - x) + tones[1] * x) * (1 - y) + (tones[2] * (1 - x) + tones[3] * x) * y
        }
        return Backdrop(pixels: pixels, palette: .neutral, accent: nil)
    }()

    convenience init?(_ image: CGImage) {
        guard let pixels = Self.sample(image), let colors = ColorCut(image) else { return nil }
        // 模糊会把颜色搅灰，前后各提一次饱和度
        self.init(pixels: pixels.map { Self.saturate($0, by: 2) }, palette: CoverPalette(colors), accent: CoverAccent.color(colors))
    }

    private init(pixels: [SIMD3<Float>], palette: CoverPalette, accent: Color?) {
        (self.palette, self.accent) = (palette, accent)
        base = Self.blur(pixels, vividness: 1.35)
    }

    private static func blur(_ pixels: [SIMD3<Float>], vividness: Float) -> CGImage {
        var soft = pixels
        for _ in 0..<3 { soft = boxBlur(soft, radius: 8) }
        return image(soft.map { tone(saturate($0, by: vividness)) })
    }

    /// 卡片用的底图。一屏里有好几张，颜色比播放页收着些
    @concurrent
    static func card(from image: CGImage) async -> CGImage? { sample(image).map { blur($0.map { saturate($0, by: 1.35) }, vividness: 1.05) } }

    static func == (left: Backdrop, right: Backdrop) -> Bool { left === right }

    @concurrent
    static func make(from image: CGImage) async -> Backdrop { Backdrop(image) ?? .neutral }

    // MARK: 颜色

    static func luma(_ color: SIMD3<Float>) -> Float { color.x * 0.2126 + color.y * 0.7152 + color.z * 0.0722 }

    /// 人眼感到的明暗。同样的亮度值，绿色比红蓝亮得多，直接按通道平均会低估
    private static func brightness(_ color: SIMD3<Float>) -> Float { luma(color * color).squareRoot() }

    private static func saturate(_ color: SIMD3<Float>, by amount: Float) -> SIMD3<Float> {
        let gray = SIMD3(repeating: luma(color))
        return (gray + (color - gray) * amount).clamped(lowerBound: .zero, upperBound: .one)
    }

    /// 亮的地方柔和地压到上限以下，纯白封面上的白字也看得清；暗部原样保留
    static func tone(_ color: SIMD3<Float>) -> SIMD3<Float> {
        let bright = brightness(color), knee: Float = 0.28, ceiling: Float = 0.48
        guard bright > knee else { return color + (knee - bright) * 0.06 }
        let target = knee + (ceiling - knee) * (1 - exp(-(bright - knee) / (ceiling - knee)))
        return color * (target / bright)
    }

    // MARK: 像素

    private static func sample(_ image: CGImage) -> [SIMD3<Float>]? {
        var bytes = [UInt8](repeating: 0, count: side * side * 4)
        let drawn = bytes.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ) else { return false }
            context.interpolationQuality = .medium
            // 视频封面不是方的，按短边裁中间，和播放页的大封面一致
            let scale = CGFloat(side) / CGFloat(min(image.width, image.height))
            let size = CGSize(width: CGFloat(image.width) * scale, height: CGFloat(image.height) * scale)
            context.draw(image, in: CGRect(
                x: (CGFloat(side) - size.width) / 2, y: (CGFloat(side) - size.height) / 2, width: size.width, height: size.height
            ))
            return true
        }
        guard drawn else { return nil }
        return (0..<side * side).map { SIMD3(Float(bytes[$0 * 4]), Float(bytes[$0 * 4 + 1]), Float(bytes[$0 * 4 + 2])) / 255 }
    }

    private static func boxBlur(_ pixels: [SIMD3<Float>], radius: Int) -> [SIMD3<Float>] {
        // 横着糊一遍并转置，做两次就是横竖都糊
        func pass(_ input: [SIMD3<Float>]) -> [SIMD3<Float>] {
            var output = input
            let weight = 1 / Float(radius * 2 + 1)
            for row in 0..<side {
                func at(_ column: Int) -> SIMD3<Float> { input[row * side + min(max(column, 0), side - 1)] }
                var sum = (-radius...radius).reduce(SIMD3<Float>.zero) { $0 + at($1) }
                for column in 0..<side {
                    output[column * side + row] = sum * weight
                    sum += at(column + radius + 1) - at(column - radius)
                }
            }
            return output
        }
        return pass(pass(pixels))
    }

    private static func image(_ pixels: [SIMD3<Float>]) -> CGImage {
        var bytes = [UInt8](repeating: 255, count: side * side * 4)
        for index in pixels.indices {
            let value = (pixels[index] * 255).clamped(lowerBound: .zero, upperBound: .init(repeating: 255))
            bytes[index * 4] = UInt8(value.x.rounded())
            bytes[index * 4 + 1] = UInt8(value.y.rounded())
            bytes[index * 4 + 2] = UInt8(value.z.rounded())
        }
        return CGImage(
            width: side, height: side, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: side * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
            provider: CGDataProvider(data: Data(bytes) as CFData)!, decode: nil, shouldInterpolate: true, intent: .defaultIntent
        )!
    }
}
