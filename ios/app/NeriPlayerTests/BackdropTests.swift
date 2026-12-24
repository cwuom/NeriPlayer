import CoreGraphics
import Foundation
import Testing
@testable import NeriPlayer

@Suite("播放页背景")
struct BackdropTests {
    private func cover(_ width: Int, _ height: Int, _ paint: (CGContext) -> Void) -> CGImage {
        let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        )!
        paint(context)
        return context.makeImage()!
    }

    private func solid(_ red: CGFloat, _ green: CGFloat, _ blue: CGFloat) -> CGImage {
        cover(200, 200) { $0.setFillColor(red: red, green: green, blue: blue, alpha: 1); $0.fill([CGRect(x: 0, y: 0, width: 200, height: 200)]) }
    }

    private func pixels(_ image: CGImage) -> [SIMD4<Float>] {
        let bytes = [UInt8](image.dataProvider!.data! as Data)
        return (0..<bytes.count / 4).map { index -> SIMD4<Float> in
            let pixel = SIMD4<UInt8>(bytes[(index * 4)..<(index * 4 + 4)])
            return SIMD4<Float>(pixel) / 255
        }
    }

    /// 白字和背景的对比度，算法同 WCAG
    private func contrastWithWhite(_ pixel: SIMD4<Float>) -> Float {
        func linear(_ value: Float) -> Float { value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return 1.05 / (0.2126 * linear(pixel.x) + 0.7152 * linear(pixel.y) + 0.0722 * linear(pixel.z) + 0.05)
    }

    @Test("再亮的封面也看得清白字", arguments: [[1, 1, 1], [1, 0.95, 0.2], [0.5, 1, 0.6], [1, 0.6, 0.7]] as [[CGFloat]])
    func whiteTextStaysReadable(color: [CGFloat]) throws {
        let backdrop = try #require(Backdrop(solid(color[0], color[1], color[2])))
        // 播放页最上面还压着一成黑
        #expect(pixels(backdrop.base).map { contrastWithWhite($0 * 0.9) }.min()! >= 4.5)
    }

    @Test("鲜艳的封面不会糊成灰色")
    func colorsStayVivid() throws {
        let backdrop = try #require(Backdrop(cover(200, 200) {
            $0.setFillColor(red: 0.8, green: 0.1, blue: 0.15, alpha: 1); $0.fill([CGRect(x: 0, y: 0, width: 100, height: 200)])
            $0.setFillColor(red: 0.1, green: 0.2, blue: 0.8, alpha: 1); $0.fill([CGRect(x: 100, y: 0, width: 100, height: 200)])
        }))
        let row = pixels(backdrop.base)[(Backdrop.side * Backdrop.side / 2)...].prefix(Backdrop.side)
        #expect(row.first!.x > row.first!.z * 2)
        #expect(row.last!.z > row.last!.x * 2)
    }

    @Test("宽图按中间裁，不被两侧黑边带偏")
    func wideCoversUseTheMiddle() throws {
        let backdrop = try #require(Backdrop(cover(320, 180) {
            $0.setFillColor(red: 0, green: 0, blue: 0, alpha: 1); $0.fill([CGRect(x: 0, y: 0, width: 320, height: 180)])
            $0.setFillColor(red: 0.1, green: 0.7, blue: 0.3, alpha: 1); $0.fill([CGRect(x: 70, y: 0, width: 180, height: 180)])
        }))
        #expect(pixels(backdrop.base).allSatisfy { $0.y > 0.2 })
    }

    // 右边的结果来自安卓用的 androidx.palette 1.0.0 对同一批像素的输出
    @Test("取色和安卓逐个颜色相同", arguments: [
        (0, "d08068:120 989820:355 d0e008:414 402830:309 e8b090:2287 401830:1256 e88090:1084 d8f000:1519 889020:604 482838:155 482838:70 909820:610 f08078:236 889018:38 483038:33 989020:121",
         "e8b090:2287 e8b090:2287 d8f000:1519 401830:1256 - - 482838:155"),
        (7, "98b898:1097 200888:1419 a0a098:548 88a098:557 c03860:1167 2870e8:1109 2008a8:224 400890:517 2070e0:504 2868e0:222 2068e8:240 b84060:299 3018a8:2 2068e0:217 70f058:2213 b83860:826",
         "70f058:2213 70f058:2213 2870e8:1109 200888:1419 98b898:1097 88a098:557 -"),
        (199, "502088:331 c88810:2500 987840:697 b8a030:678 5008c0:683 508030:20 803080:1376 18c0d8:178 18c8e8:677 587030:100 18c0e0:340 18b8d8:41 10b8d8:20 989010:1497 583820:1537 580830:369",
         "c88810:2500 - c88810:2500 989010:1497 - 587030:100 -")
    ] as [(Int, String, String)])
    func colorsMatchAndroid(seed: Int, swatches: String, targets: String) {
        var state = seed * 7919 + 13
        func next(_ limit: Int) -> Int {
            state = (state * 1_103_515_245 + 12_345) & 0x7fff_ffff
            return (state >> 8) % limit
        }
        let clusters = (0..<1 + next(9)).map { _ in (next(256), next(256), next(256), 1 + next(60)) }
        let pixels = (0..<500 + next(12_000)).map { _ -> RGB in
            let (red, green, blue, spread) = clusters[next(clusters.count)]
            let shaken = { (value: Int) in min(255, max(0, value + next(spread) - spread / 2)) }
            return RGB(shaken(red), shaken(green), shaken(blue))
        }
        func text(_ swatch: ColorCut.Swatch?) -> String {
            swatch.map { String(format: "%02x%02x%02x:%d", $0.color.r, $0.color.g, $0.color.b, $0.population) } ?? "-"
        }
        let cut = ColorCut(pixels, limit: 16)
        #expect(cut.swatches.map(text).joined(separator: " ") == swatches)
        #expect([cut.dominant, cut.lightVibrant, cut.vibrant, cut.darkVibrant, cut.lightMuted, cut.muted, cut.darkMuted].map(text).joined(separator: " ") == targets)
    }

    @Test("流体的五团颜色留着封面的色调")
    func fluidKeepsTheHue() throws {
        let palette = try #require(CoverPalette(solid(0.85, 0.15, 0.2)))
        #expect(palette.fields.count == 5)
        #expect(palette.fields.allSatisfy { $0.x > $0.y && $0.x > $0.z })
        // 垫底的一层要暗，白字才看得清
        #expect(palette.backdrop.max() < 0.45)
    }

    /// 主题色跟随封面：色相跟着封面走，铺在上面和写在底色上的字都看得清
    @Test("主题色跟着封面走", arguments: [([0.85, 0.15, 0.2], 356), ([0.1, 0.6, 0.3], 144), ([0.98, 0.9, 0.2], 54), ([0.75, 0.85, 1], 216)] as [([CGFloat], Float)])
    func accentKeepsTheHue(color: [CGFloat], hue: Float) throws {
        let pair = CoverAccent.pair(CoverAccent.seed(try #require(ColorCut(solid(color[0], color[1], color[2])))))
        for hex in [pair.light, pair.dark] {
            let hsl = RGB(Int(hex >> 16), Int(hex >> 8 & 0xFF), Int(hex & 0xFF)).hsl, turn = abs(hsl.h - hue)
            #expect(min(turn, 360 - turn) < 8)
            #expect(hsl.s > 0.35)
        }
        #expect(AccentShade.pair(light: pair.light, dark: pair.dark) == pair)
    }

    @Test("黑白灰的封面用蓝色，不会挑出一个脏颜色", arguments: [0, 0.05, 0.5, 1] as [CGFloat])
    func greyCoversTurnBlue(level: CGFloat) throws {
        let seed = CoverAccent.seed(try #require(ColorCut(solid(level, level, level)))).hsl
        #expect(abs(seed.h - 218) < 2)
        #expect(seed.s > 0.5)
    }

    @Test("没有封面就没有跟随的颜色")
    func neutralHasNoAccent() throws {
        #expect(Backdrop.neutral.accent == nil)
        #expect(try #require(Backdrop(solid(0.85, 0.15, 0.2))).accent != nil)
    }
}
