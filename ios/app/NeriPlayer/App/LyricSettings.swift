import Foundation
import NeriCore

/// 歌词的显示和来源偏好
nonisolated struct LyricSettings: Codable, Equatable, Sendable {
    var showsTranslation = true
    var showsRomanized = false
    var scale = 1.0
    var translationScale = 1.0
    /// 句子之间、折行之间隔多开
    var lineSpacing = 1.0
    /// 离当前句越远越虚，这是最远处的虚化程度，0 是不虚化
    var blur = 3.2
    var showsOnCover = true
    /// 锁屏和控制中心的歌名换成正在唱的这一句
    var showsInSystemPlayer = false
    /// 锁屏和灵动岛上单独一张歌词卡片
    var showsLiveActivity = false
    /// 空的表示跟着歌曲所在的平台走
    var source: String?
    var prefersWordTimed = true
    var usesAmll = false
    var usesSubtitles = true
    /// 视频字幕想要哪种语言，空着是自动，中文优先
    var subtitleLanguage = ""
    /// 没有人工字幕时用自动生成的
    var usesAiSubtitles = true
    /// 没有逐字时间的歌词，在本机听一遍补上。要先下载模型
    var alignsWords = false
    /// 自带逐字时间的也听一遍再校准
    var alwaysCalibrates = false
    /// 各家来源默认提前多少，只记改过的
    var offsets: [String: Int64] = [:]

    static let scales = 0.5...1.6
    static let spacings = 0.5...2.0
    static let blurs = 0.0...8.0
    static let offsetLimit: Int64 = 5_000
    static let offsetStep: Int64 = 50

    /// 和安卓端的默认值一致，这样单曲偏移同步过来效果相同
    static func defaultOffset(_ source: LyricSource) -> Int64 {
        switch source {
        case .netease: 1_000
        case .qq: 500
        default: 0
        }
    }

    func offset(_ source: LyricSource?) -> Int64 {
        guard let source else { return 0 }
        // 房间传歌词时已经换算成网易云的提前量，安卓也是这么显示的
        if source == .room { return offset(.netease) }
        return offsets[source.name] ?? Self.defaultOffset(source)
    }

    var preferences: LyricPreferences {
        LyricPreferences(source: LyricSource.selectable.first { $0.name == source }, prefersWordTimed: prefersWordTimed, usesAmll: usesAmll, usesSubtitles: usesSubtitles, subtitleLanguage: subtitleLanguage, usesAiSubtitles: usesAiSubtitles)
    }
}

extension LyricSource {
    /// 能主动去搜的几家
    nonisolated static let selectable: [LyricSource] = [.netease, .kugou, .qq, .lrclib, .amll]

    var displayName: LocalizedStringResource {
        switch self {
        case .netease: "网易云音乐"
        case .kugou: "酷狗音乐"
        case .qq: "QQ 音乐"
        case .lrclib: "LRCLIB"
        case .amll: "AMLL"
        case .subtitle: "视频字幕"
        case .server: "音乐服务器"
        case .room: "房主"
        case .mod: "模组"
        default: "歌曲文件"
        }
    }
}

/// 视频字幕的语言，写法和平台一致
nonisolated enum SubtitleLanguage {
    static let options = ["", "zh-Hans", "zh-Hant", "ai-zh", "en-US", "ja", "ko"]

    static func name(_ code: String) -> String? {
        let lower = code.lowercased()
        if lower.isEmpty { return String(localized: "自动（中文优先）") }
        if lower.hasPrefix("ai-zh") { return String(localized: "中文（自动生成）") }
        if lower.hasPrefix("zh") { return ["hant", "tw", "hk", "mo"].contains { lower.contains($0) } ? String(localized: "中文（繁体）") : String(localized: "中文（简体）") }
        return Locale.current.localizedString(forLanguageCode: lower)
    }
}

/// 存成 JSON 的一组设置。以后加了新的项，旧数据里没有的用默认值补上
nonisolated enum SettingsCoder {
    static func decode<Value: Codable>(_ data: Data?, fallback: Value) -> Value {
        guard let data, let standard = object(try? JSONEncoder().encode(fallback)), let saved = object(data) else { return fallback }
        let merged = merge(standard, saved)
        guard let result = try? JSONSerialization.data(withJSONObject: merged) else { return fallback }
        return (try? JSONDecoder().decode(Value.self, from: result)) ?? fallback
    }

    private static func merge(_ standard: [String: Any], _ saved: [String: Any]) -> [String: Any] {
        standard.merging(saved) { old, new in
            guard let old = old as? [String: Any], let new = new as? [String: Any] else { return new }
            return merge(old, new)
        }
    }

    private static func object(_ data: Data?) -> [String: Any]? {
        data.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any]
    }
}
