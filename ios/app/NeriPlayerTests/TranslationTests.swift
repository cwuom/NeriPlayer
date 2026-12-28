import Foundation
import Testing
@testable import NeriPlayer

/// 文案以中文为键，译文少一条、占位符对不上，用到时才看得出来
struct TranslationTests {
    nonisolated static let languages = ["en", "de", "es", "fr", "id", "it", "ja", "ko", "pt", "ru", "th", "tr", "vi", "zh-Hant"]

    private func texts(_ language: String) throws -> [String: String] {
        let bundle = Bundle(for: AppModel.self)
        func table(_ kind: String) throws -> [String: Any] {
            guard let url = bundle.url(forResource: "Localizable", withExtension: kind, subdirectory: nil, localization: language) else { return [:] }
            return try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        }
        var found = try table("strings").compactMapValues { $0 as? String }
        // 分单复数的在另一张表里，每个语言至少有 other 这一种
        for (key, value) in try table("stringsdict") {
            let forms = (value as? [String: Any])?.values.compactMap { ($0 as? [String: Any])?["other"] as? String } ?? []
            found[key] = try #require(forms.first, "\(language) \(key)")
        }
        return found
    }

    /// 词序不同时会写成 `%2$@`，比较时不看先后，只看各有几个、是什么类型。多一个少一个都会读错内存
    private func holes(_ text: String) -> [String] {
        text.replacing("%%", with: "").matches(of: /%(?:\d+\$)?[-+0 #]*\d*(?:\.\d+)?(@|l{0,2}[dufx]|arg)/).map { String($0.output.1) }.sorted()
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
        for (key, text) in try texts(language) {
            #expect(holes(key) == holes(text), "\(language): \(key) → \(text)")
        }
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
