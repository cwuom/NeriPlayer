import Foundation
import Testing
@testable import NeriPlayer

struct SupportTests {
    /// 译文里的占位要和原文的类型一一对应。把数字当成文字去读，那个界面一打开就会闪退
    @Test(arguments: ["en", "zh-Hant", "ja", "ko", "es", "pt", "fr", "de", "it", "ru", "tr", "id", "vi", "th"])
    func translationsUseTheSamePlaceholders(language: String) throws {
        func placeholders(_ text: String) -> [Int: String] {
            var found: [Int: String] = [:]
            for match in text.replacing("%%", with: "").matches(of: /%(?:(\d+)\$)?[-+ 0-9.]*(lld|llu|lf|d|f|@)/) {
                found[match.1.flatMap { Int($0) } ?? found.count + 1] = String(match.2)
            }
            return found
        }
        let translated = try #require(Bundle.main.path(forResource: language, ofType: "lproj").flatMap(Bundle.init(path:)))
        let plain = try #require(translated.url(forResource: "Localizable", withExtension: "strings").flatMap { NSDictionary(contentsOf: $0) as? [String: String] })
        let plural = try #require(translated.url(forResource: "Localizable", withExtension: "stringsdict").flatMap { NSDictionary(contentsOf: $0) as? [String: [String: Any]] })
        #expect(plain.count + plural.count > 1_800)
        var pairs = plain.map { ($0.key, $0.value) }
        for (key, rule) in plural {
            for case let forms as [String: String] in rule.values {
                pairs += forms.filter { !$0.key.hasPrefix("NSString") }.map { (key, $0.value) }
            }
        }
        for (key, value) in pairs {
            let wanted = placeholders(key)
            for (index, kind) in placeholders(value) { #expect(wanted[index] == kind, "\(key) → \(value)") }
        }
    }

    @Test func trafficIsSplitByPurposeAndNetworkAndSurvivesARestart() throws {
        let scratch = Scratch()
        let file = scratch.folder.appending(path: "traffic.json")
        let meter = TrafficMeter(file: file)
        meter.add(1_000, .playback)
        meter.isOnCellular = true
        meter.add(200, .playback)
        meter.add(30, .cover)
        meter.add(-5, .content)
        meter.addSaved(400)
        meter.save()

        let day = try #require(TrafficMeter(file: file).snapshot().first)
        #expect(day.id == TrafficMeter.name(of: .now))
        #expect(day.bytes(.playback) == 1_200 && day.bytes(.cover) == 30 && day.bytes(.content) == 0)
        #expect(day.wifiBytes == 1_000 && day.cellularBytes == 230 && day.saved == 400)

        meter.clear()
        #expect(TrafficMeter(file: file).snapshot().isEmpty)
    }

    @Test func trafficIgnoresABrokenFile() throws {
        let scratch = Scratch()
        let file = scratch.folder.appending(path: "traffic.json")
        try Data("{".utf8).write(to: file)
        #expect(TrafficMeter(file: file).snapshot().isEmpty)
    }

    /// 白、黑和几种很亮很暗的颜色，调整之后都要在各自的底色上看得清
    @Test(arguments: [0xFFFFFF, 0x000000, 0xFFFF00, 0x00FF00, 0x0000FF, 0xFF0000, 0x808080, 0xF8D0E0] as [UInt32])
    func anyAccentStaysReadable(_ picked: UInt32) {
        let pair = AccentShade.pair(picked)
        #expect(contrast(pair.light, 0xFFFFFF) >= 3.5)
        #expect(contrast(pair.dark, 0x14171D) >= 5.9)
    }

    @Test func aGoodAccentIsLeftAlone() {
        #expect(AccentShade.pair(0x3C5BA8).light == 0x3C5BA8)
    }

    private func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        func luminance(_ hex: UInt32) -> Double {
            zip([16, 8, 0] as [UInt32], [0.2126, 0.7152, 0.0722]).reduce(0) { sum, item in
                let part = Double(hex >> item.0 & 0xFF) / 255
                return sum + item.1 * (part <= 0.04045 ? part / 12.92 : pow((part + 0.055) / 1.055, 2.4))
            }
        }
        let values = [luminance(a), luminance(b)].sorted()
        return (values[1] + 0.05) / (values[0] + 0.05)
    }

    /// 在后台同步时才发现的事，回到前台要说一回；说过了不再说，没看清就被盖掉的再说一次
    @Test func aNoticeWaitsUntilSomeoneCanSeeIt() {
        var notice = OnceNotice()
        // 宏里不能直接调会改自己的方法
        func take(isSeen: Bool, isTrue: Bool) -> Bool { notice.take(isSeen: isSeen, isTrue: isTrue) }
        #expect(!take(isSeen: true, isTrue: true), "没有要说的")
        notice.owe()
        #expect(!take(isSeen: false, isTrue: true))
        #expect(take(isSeen: true, isTrue: true))
        notice.owe()
        #expect(!take(isSeen: true, isTrue: true), "这次打开已经说过")
        notice.missed()
        #expect(take(isSeen: true, isTrue: true))
        // 回来之前已经处理好了，以后再出现仍然要说
        notice = OnceNotice()
        notice.owe()
        #expect(!take(isSeen: true, isTrue: false))
        #expect(!take(isSeen: true, isTrue: true))
        notice.owe()
        #expect(take(isSeen: true, isTrue: true))
    }

    @Test func clearingTheVaultRemovesOnlyItsOwnItems() {
        let vault = KeychainVault(service: "test-\(UUID())"), other = KeychainVault(service: "test-\(UUID())")
        defer { other.clear() }
        vault.write(name: "a", value: "旧")
        vault.write(name: "a", value: "新")
        vault.write(name: "b", value: "乙")
        other.write(name: "a", value: "别人的")
        #expect(vault.read(name: "a") == "新")
        vault.write(name: "b", value: nil)
        #expect(vault.read(name: "b") == nil)
        vault.write(name: "b", value: "乙")
        vault.clear()
        #expect(vault.read(name: "a") == nil && vault.read(name: "b") == nil)
        #expect(other.read(name: "a") == "别人的")
    }
}
