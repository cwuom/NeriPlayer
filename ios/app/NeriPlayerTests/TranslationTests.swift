import Foundation
import Testing
@testable import NeriPlayer

/// 文案以中文为键，译文少一条、占位符对不上，用到时才看得出来
struct TranslationTests {
    nonisolated static let languages = ["en", "de", "es", "fr", "id", "it", "ja", "ko", "pt", "ru", "th", "tr", "vi", "zh-Hant"]

    /// 每条文案的每一种说法。不分单复数的只有 other 一种
    private func forms(_ language: String) throws -> [String: [String: String]] {
        let bundle = Bundle(for: AppModel.self)
        func table(_ kind: String) throws -> [String: Any] {
            guard let url = bundle.url(forResource: "Localizable", withExtension: kind, subdirectory: nil, localization: language) else { return [:] }
            return try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        }
        var found = try table("strings").compactMapValues { ($0 as? String).map { ["other": $0] } }
        // 分单复数的在另一张表里，每个语言至少有 other 这一种
        for (key, value) in try table("stringsdict") {
            let kinds = (value as? [String: Any])?.values.compactMap { $0 as? [String: String] }.first?.filter { !$0.key.hasPrefix("NSString") }
            found[key] = try #require(kinds, "\(language) \(key)")
            #expect(found[key]?["other"] != nil, "\(language) \(key)")
        }
        return found
    }

    private func texts(_ language: String) throws -> [String: String] { try forms(language).compactMapValues { $0["other"] } }

    /// 第几个参数当成什么类型用，用了几次就记几次。词序不同时会写成 `%2$@`，没写的按出现的先后数。对不上就会读错内存
    /// 认不出来的百分号记在 0 下面，数目也要一样，免得 `%s` 这样的混过去
    private func holes(_ text: String) -> [Int: [String]] {
        let hole = /%(?:(\d+)\$)?[-+0 #]*\d*(?:\.\d+)?(@|l{0,2}[dufx]|arg)/, plain = text.replacing("%%", with: "")
        let others = plain.replacing(hole, with: "").count { $0 == "%" }
        return plain.matches(of: hole).enumerated().reduce(into: others == 0 ? [:] : [0: ["\(others)"]]) {
            $0[$1.element.output.1.flatMap { Int($0) } ?? $1.offset + 1, default: []].append(String($1.element.output.2))
        }
    }

    /// 只有一个时可以写成“一首歌”，数字不写出来；别的参数一个都不能少，位置也不能变
    private func fits(_ text: String, _ kind: String, _ key: String) -> Bool {
        let given = holes(key), used = holes(text), dropped = given.filter { used[$0.key] == nil }
        guard used.allSatisfy({ given[$0.key] == $0.value }) else { return false }
        return dropped.isEmpty || kind == "one" && dropped.count == 1 && dropped.values.allSatisfy { $0.allSatisfy { $0.hasSuffix("d") } }
    }

    @Test func everyLanguageHasEveryText() throws {
        let known = Set(try texts("en").keys)
        #expect(known.count > 2_000)
        for language in Self.languages {
            let missing = known.symmetricDifference(try texts(language).keys)
            #expect(missing.isEmpty, "\(language): \(missing.sorted().prefix(5))")
        }
    }

    @Test(arguments: languages) func placeholdersMatchTheChineseText(language: String) throws {
        for (key, forms) in try forms(language) {
            for (kind, text) in forms { #expect(fits(text, kind, key), "\(language) \(kind): \(key) → \(text)") }
        }
    }

    @Test func aLostPlaceholderIsNoticedInEveryForm() {
        let key = "%d 次 · %@"
        #expect(fits("%d play · %@", "one", key) && fits("%2$@: %1$d plays", "other", key) && fits("One play · %2$@", "one", key))
        #expect(!fits("%d play", "one", key) && !fits("One play · %@", "one", key) && !fits("Plays · %2$@", "other", key))
        #expect(!fits("%@ · %d", "other", key) && !fits("%d plays · %@ · %@", "few", key))
        #expect(!fits("%2$d play · %2$@", "one", key) && !fits("%1$d plays · %2$@ · %2$@", "other", key))
        #expect(fits("One song", "one", "%lld 首") && !fits("Songs", "many", "%lld 首") && !fits("%s song", "one", "%lld 首"))
        #expect(fits("100 % wide", "other", "100% 宽") && fits("%lld%% done", "other", "完成 %lld%%"))
    }

    /// 旧版本存的键可能已经换了用处，更新以后不能照着换，等模组重新说
    @Test func wordingSavedByAnotherVersionIsNotUsed() throws {
        let name = "test.replaced.\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        ReplacedTexts.remember(["经典": "老"], defaults, by: "1")
        #expect(ReplacedTexts.remembered(defaults, by: "1") == ["经典": "老"])
        #expect(ReplacedTexts.remembered(defaults, by: "2").isEmpty)
        ReplacedTexts.remember([:], defaults, by: "1")
        #expect(ReplacedTexts.remembered(defaults, by: "1").isEmpty)
        // 以前的版本没有记是谁存的
        defaults.set(["经典": "老"], forKey: "mod.texts")
        #expect(ReplacedTexts.remembered(defaults, by: "1").isEmpty)
    }

    /// 中文是同一个词、别的语言是两个词的，各有各的键，并回去就又有一处说错
    @Test func wordsWithTwoMeaningsStayApart() throws {
        let german = try texts("de"), japanese = try texts("ja")
        for (one, other) in [("经典图标", "经典"), ("再导入一个", "继续导入"), ("提前 %lld 秒", "往后 %lld 秒")] {
            let first = try #require(german[one], "\(one)"), second = try #require(german[other], "\(other)")
            #expect(first != second)
            #expect(japanese[one] != japanese[other])
        }
        // 界面上仍然只写“经典”
        #expect(try texts("zh-Hans")["经典图标"] == "经典")
    }
}
