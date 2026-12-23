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
