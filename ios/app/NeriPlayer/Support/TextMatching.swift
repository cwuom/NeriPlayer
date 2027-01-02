import Foundation
import NeriCore

extension Array {
    /// 设置项、名单这类不多的条目，越像的越靠前。每一项的几段文字，写在前面的更要紧
    func ranked(by query: String, texts: (Element) -> [String]) -> [Element] {
        TextSearchKt.rankRows(query: query, rows: map(texts)).map { self[$0.intValue] }
    }
}

extension LocalizedStringResource {
    private static let englishTexts = Bundle.main.path(forResource: "en", ofType: "lproj").flatMap(Bundle.init(path:))

    /// 界面上显示的那一句在前。界面是别的语言时，用中文名和英文名也要搜得到
    var everyName: [String] {
        let shown = String(localized: self), english = Self.englishTexts?.localizedString(forKey: key, value: key, table: nil) ?? key
        return [shown] + Set([key, english]).subtracting([shown]).sorted()
    }
}
