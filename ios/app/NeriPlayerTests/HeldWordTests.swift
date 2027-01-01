import SwiftUI
import Testing
import UIKit
@testable import NeriPlayer

/// 拖长音的词怎么挑、怎么动。规则要和安卓端一致
struct HeldWordTests {
    private func words(_ texts: [String], each: Double = 1_200) -> [LyricRow.Word] {
        texts.enumerated().map { LyricRow.Word(text: $1, start: 10_000 + Double($0) * each, end: 10_000 + Double($0 + 1) * each) }
    }

    private func held(_ texts: [String], each: Double = 1_200) -> [HeldWord?] { HeldWord.find(in: words(texts, each: each)) }

    @Test func onlyLongWordsAreHeld() {
        #expect(held(["love "])[0] != nil)
        // 不到一秒，或者字多、分到每个字上很短
        #expect(held(["love "], each: 900)[0] == nil)
        #expect(held(["wonderful "], each: 1_900)[0] == nil)
        #expect(held([]).isEmpty)
    }

    @Test func textOfJoinedOrChineseLettersStaysCalm() {
        #expect(held(["昨", "夜、", "小楼"]).allSatisfy { $0 == nil })
        #expect(held(["مرحبا "])[0] == nil)
        #expect(held(["…", " "]).allSatisfy { $0 == nil })
    }

    @Test func syllablesOfOneWordMoveTogether() {
        let parts = held(["won", "der", "ful ", "day"], each: 800)
        #expect(Set(parts.prefix(3).map { $0?.id }).count == 1)
        #expect(parts.prefix(3).map { $0?.offset } == [0, 3, 6])
        #expect(parts[0]?.length == 10)
        #expect(parts[3] == nil)
    }

    /// “dear運命は” 中间没有空格，不能当成一个一直到句尾的词
    @Test func japaneseAfterAWordIsNotPartOfIt() {
        let parts = held(["dear", "運", "命、", "は"])
        #expect(parts.allSatisfy { $0 != nil })
        #expect(Set(parts.map { $0?.id }).count == 4)
        #expect(parts[0]?.length == 4)
        #expect(parts[0]?.end == 11_200)
    }

    @Test func movesOnlyWhileItIsSung() throws {
        let word = try #require(held(["love"], each: 2_000)[0])
        for index in 0..<4 {
            #expect(word.motion(of: Double(index), at: 9_000) == .init(swell: 0, drop: 1, glow: 0))
            let after = word.motion(of: Double(index), at: 12_000)
            #expect(after.swell == 0 && after.drop == 0 && after.glow == 0)
        }
        let middle = word.motion(of: 0, at: 10_800)
        #expect(abs(middle.swell - 0.1) < 0.001)
        #expect(middle.glow > 1)
        // 前面的字先动
        #expect(word.motion(of: 0, at: 10_200).glow > word.motion(of: 3, at: 10_200).glow)
    }

    @Test func wideWordsStayInsideTheLine() {
        #expect(HeldWord.swellFactor(width: 120, peak: 0.1, maximum: 6.4) == 1)
        #expect(abs(320 / 2 * 0.1 * HeldWord.swellFactor(width: 320, peak: 0.1, maximum: 6.4) - 6.4) < 0.001)
    }

    // MARK: 一般的字

    /// 中文一个字常常不到 0.2 秒，抬起来不能跟着这么快
    @Test func shortWordsRiseAsGentlyAsLongOnes() {
        func rise(_ length: Double, at time: Double) -> Double { WordHighlighter(time: time).rise(of: WordTime(index: 0, start: 1_000, end: 1_000 + length)) }
        for time in stride(from: 900.0, through: 1_800, by: 16) { #expect(rise(120, at: time) == rise(900, at: time)) }
        #expect(rise(120, at: 1_000) == 0)
        #expect(rise(120, at: 1_700) == 1)
        let frames = stride(from: 1_000.0, through: 1_750, by: 1_000 / 60).map { rise(120, at: $0) }
        let steps = zip(frames, frames.dropFirst()).map { $1 - $0 }
        #expect(steps.allSatisfy { $0 >= 0 && $0 < 0.08 }, "\(steps.max() ?? 0)")
        // 唱到下一个字时，前一个还在往上走
        #expect((0.1...0.9).contains(rise(120, at: 1_120)))
    }

    // MARK: 画出来

    @MainActor private func picture(_ texts: [String], at time: Double, width: CGFloat = 340) throws -> CGImage {
        try picture(words(texts), at: time, width: width)
    }

    @MainActor private func picture(_ words: [LyricRow.Word], at time: Double, width: CGFloat) throws -> CGImage {
        let held = HeldWord.find(in: words)
        let text = words.enumerated().reduce(Text(verbatim: "")) { result, item in
            let (index, word) = item
            return Text("\(result)\(Text(verbatim: word.text).customAttribute(WordTime(index: index, start: word.start, end: word.end, held: held[index])))")
        }
        let view = text.font(.system(size: 27, weight: .bold)).foregroundStyle(.white)
            .textRenderer(WordHighlighter(time: time))
            .frame(width: width, alignment: .leading).padding(30).background(.black)
        let renderer = ImageRenderer(content: view)
        renderer.scale = 2
        let image = try #require(renderer.cgImage)
        if let folder = ProcessInfo.processInfo.environment["HELD_WORD_PICTURES"] {
            try UIImage(cgImage: image).pngData()?.write(to: URL(filePath: folder).appending(path: "\(words.map(\.text).joined())-\(Int(time)).png"))
        }
        return image
    }

    /// 每个点的亮度
    private func luma(_ image: CGImage) -> (values: [UInt8], width: Int) {
        var values = [UInt8](repeating: 0, count: image.width * image.height)
        let context = CGContext(data: &values, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)
        context?.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        return (values, image.width)
    }

    private func faint(_ image: CGImage) -> Int { luma(image).values.count { $0 > 12 && $0 < 90 } }

    @Test @MainActor func aHeldWordGlowsAndThenRests() throws {
        let singing = try picture(["dear "], at: 10_700), over = try picture(["dear "], at: 20_000)
        #expect(faint(singing) > faint(over) * 2, "\(faint(singing)) vs \(faint(over))")
        #expect(luma(try picture(["dear "], at: 11_200)).values == luma(over).values)
    }

    /// 上下两排里最亮的点
    private func brightest(_ image: CGImage) -> (top: UInt8, bottom: UInt8) {
        let values = luma(image).values
        return (values[..<(values.count / 2)].max() ?? 0, values[(values.count / 2)...].max() ?? 0)
    }

    /// 时间写得一样的两个音节一起亮，不能当成一个音节折成的两排
    @Test @MainActor func syllablesWithTheSameTimeLightUpTogether() throws {
        let words = ["今夜月", "色真美"].map { LyricRow.Word(text: $0, start: 10_000, end: 11_200) }
        let singing = brightest(try picture(words, at: 10_420, width: 100))
        #expect(singing.top > 200 && singing.bottom > 200, "\(singing)")
    }

    /// 一个音节折成两排时，第二排要等第一排唱完
    @Test(arguments: ["wonderful", "今夜月色真美"]) @MainActor func aSyllableOnTwoRowsLightsUpInOrder(_ text: String) throws {
        let early = brightest(try picture([text], at: 10_420, width: 100)), over = brightest(try picture([text], at: 20_000, width: 100))
        #expect(early.top > 200 && early.bottom < 120, "\(early)")
        #expect(early.bottom > 60 && over.bottom > 200, "\(early) \(over)")
    }

    @Test @MainActor func nothingLeavesTheEdgeOfTheLine() throws {
        for time in stride(from: 10_000.0, through: 18_400, by: 400) {
            let (values, width) = luma(try picture(["dear", "運", "命", "は", "不", "条", "理"], at: time))
            // 行首离图片左边 30 点，即 60 像素，光晕最多伸出一半
            let outside = values.indices.count { $0 % width < 30 && values[$0] > 12 }
            #expect(outside == 0, "\(time)")
        }
    }
}
