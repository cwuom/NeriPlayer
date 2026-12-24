import Testing
import UIKit
@testable import NeriPlayer

struct LyricCardTests {
    private let content = LyricCardContent(title: "一半一半", artist: "陈奕迅", lines: [
        .init(text: "我们一半清醒一半醉", translation: "Half awake and half drunk"),
        .init(text: "I could be the one to make you feel that way", translation: "让你有那种感觉的人也许就是我"),
        .init(text: "谁都没有错", translation: nil)
    ])

    private var cover: UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 600, height: 600)).image { context in
            UIColor(red: 0.95, green: 0.55, blue: 0.3, alpha: 1).setFill()
            context.fill(CGRect(x: 0, y: 0, width: 600, height: 600))
            UIColor(red: 0.2, green: 0.35, blue: 0.6, alpha: 1).setFill()
            context.cgContext.fillEllipse(in: CGRect(x: 140, y: 180, width: 320, height: 320))
        }
    }

    @Test(arguments: LyricCardStyle.Theme.allCases, LyricCardStyle.Ratio.allCases)
    func everyThemeKeepsTheChosenShape(theme: LyricCardStyle.Theme, ratio: LyricCardStyle.Ratio) async throws {
        var style = LyricCardStyle()
        style.apply(theme)
        style.ratio = ratio
        let output = await LyricCardRenderer(content: content, style: style, cover: cover, seed: CardColor(hex: 0xD98A4E)).render(pixels: 540)
        let size = output.image.size
        #expect(size.width == 1080)
        if let wanted = ratio.heightPerWidth, !output.isGrown { #expect(abs(size.height / size.width - wanted) < 0.01) }
        if let folder = ProcessInfo.processInfo.environment["NERI_CARD_OUT"] {
            try output.image.pngData()?.write(to: URL(filePath: folder).appending(path: "\(theme.rawValue)-\(ratio.rawValue).png"))
        }
    }

    @Test
    func longTextGrowsInsteadOfBeingCut() async {
        var long = content
        long.lines = (0..<40).map { .init(text: "第 \($0) 句很长很长的歌词，长到一行放不下还要换行", translation: "line \($0)") }
        var style = LyricCardStyle()
        style.ratio = .square
        let output = await LyricCardRenderer(content: long, style: style, cover: nil, seed: .dark).render(pixels: 270)
        #expect(output.isGrown)
        #expect(output.image.size.height > 1080 * 2)
    }

    @Test
    func newSettingsKeepTheirDefaultsWhenOldDataIsRead() throws {
        let old = Data(#"{"showsTranslation":false,"scale":1.2}"#.utf8)
        let settings = SettingsCoder.decode(old, fallback: LyricSettings())
        #expect(!settings.showsTranslation)
        #expect(settings.scale == 1.2)
        #expect(settings.prefersWordTimed)
        #expect(SettingsCoder.decode(Data("?".utf8), fallback: LyricSettings()) == LyricSettings())
        #expect(settings.offset(.netease) == 1_000)
        #expect(settings.offset(nil) == 0)
    }
}

struct LyricPickTests {
    /// 第 3 行是间奏
    private let rows = (0..<10).map { LyricRow(id: $0, text: "第 \($0) 句", translation: $0 == 2 ? "two" : nil, romanized: nil, words: [], startMs: 0, endMs: 0, isInterlude: $0 == 3) }

    @Test func draggingTakesEveryLineOnTheWay() {
        var pick = LyricPick(startingAt: 2, in: rows)
        #expect(pick.chosen == [2])
        pick.move(to: 5, in: rows)
        #expect(pick.chosen == [2, 4, 5])
        // 往回拖，多选的要退掉
        pick.move(to: 1, in: rows)
        #expect(pick.chosen == [1, 2])
        pick.lift()
        pick.move(to: 9, in: rows)
        #expect(pick.chosen == [1, 2])
        pick.toggle(1)
        pick.toggle(7)
        #expect(pick.chosen == [2, 7])
        #expect(rows.filter { pick.chosen.contains($0.id) }.lyricText(withTranslation: true) == "第 2 句\ntwo\n第 7 句")
        #expect(rows.filter { pick.chosen.contains($0.id) }.lyricText(withTranslation: false) == "第 2 句\n第 7 句")
    }

    /// 已经选了几句，再长按远处的一句，中间的一起选上
    @Test func aSecondHoldFillsTheGap() {
        let pick = LyricPick(startingAt: 6, in: rows, extending: LyricPick(startingAt: 1, in: rows))
        #expect(pick.chosen == [1, 2, 4, 5, 6])
    }

    @Test func theNearestLineIsUnderTheFinger() {
        let places = LyricPlaces()
        places.frames = [0: CGRect(x: 0, y: 40, width: 300, height: 30), 1: CGRect(x: 0, y: 100, width: 300, height: 60)]
        #expect(places.row(at: CGPoint(x: 200, y: 90)) == 1)
        #expect(places.row(at: CGPoint(x: 10, y: 0)) == 0)
        #expect(LyricPlaces().row(at: .zero) == nil)
    }
}
