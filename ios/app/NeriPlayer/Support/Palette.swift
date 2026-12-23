import SwiftUI
import UIKit

/// 从封面里取出的主色，用作歌单页顶部的淡色
nonisolated struct Palette: Equatable, Sendable {
    var accent: Color
    /// 压暗后的同一种颜色，上面放白字
    var deep: Color

    static let neutral = Palette(accent: Color(red: 0.55, green: 0.58, blue: 0.72), deep: Color(red: 0.25, green: 0.28, blue: 0.38))

    @concurrent
    static func extract(from image: UIImage) async -> Palette {
        guard let pixels = image.cgImage.flatMap(sample) else { return .neutral }
        let main = dominant(pixels)
        return Palette(accent: color(brighten(main)), deep: color(darken(main)))
    }

    private static let side = 24

    private static func sample(_ image: CGImage) -> [SIMD3<Double>]? {
        var bytes = [UInt8](repeating: 0, count: side * side * 4)
        let drawn = bytes.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ) else { return false }
            context.interpolationQuality = .medium
            context.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard drawn else { return nil }
        return (0..<side * side).map { index in
            SIMD3(Double(bytes[index * 4]), Double(bytes[index * 4 + 1]), Double(bytes[index * 4 + 2])) / 255
        }
    }

    /// 按色相分桶，挑面积和鲜艳程度都高的那一桶
    private static func dominant(_ pixels: [SIMD3<Double>]) -> SIMD3<Double> {
        var sums = [SIMD3<Double>](repeating: .zero, count: 12)
        var weights = [Double](repeating: 0, count: 12)
        for pixel in pixels {
            let high = pixel.max(), low = pixel.min(), chroma = high - low
            guard chroma > 0.08, high > 0.15 else { continue }
            var hue: Double
            if high == pixel.x { hue = (pixel.y - pixel.z) / chroma } else if high == pixel.y { hue = 2 + (pixel.z - pixel.x) / chroma } else { hue = 4 + (pixel.x - pixel.y) / chroma }
            if hue < 0 { hue += 6 }
            let bucket = min(11, Int(hue * 2))
            let weight = chroma * chroma
            sums[bucket] += pixel * weight
            weights[bucket] += weight
        }
        guard let best = weights.indices.max(by: { weights[$0] < weights[$1] }), weights[best] > 0.4 else {
            return pixels.reduce(.zero, +) / Double(pixels.count)
        }
        return sums[best] / weights[best]
    }

    private static func luminance(_ value: SIMD3<Double>) -> Double {
        value.x * 0.2126 + value.y * 0.7152 + value.z * 0.0722
    }

    private static func brighten(_ value: SIMD3<Double>) -> SIMD3<Double> {
        let bright = max(luminance(value), 0.02)
        let scaled = bright < 0.45 ? value * (0.45 / bright) : value
        return scaled.clamped(lowerBound: .init(repeating: 0.2), upperBound: .init(repeating: 0.95))
    }

    private static func darken(_ value: SIMD3<Double>) -> SIMD3<Double> {
        let bright = luminance(value)
        return bright > 0.34 ? value * (0.34 / bright) : value
    }

    private static func color(_ value: SIMD3<Double>) -> Color {
        Color(red: value.x, green: value.y, blue: value.z)
    }
}
