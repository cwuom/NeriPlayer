import Foundation
import NeriCore

/// 平台内容按哪类用户安排、向 YouTube 要什么
struct ContentSettings: Codable, Equatable {
    enum Region: String, Codable, CaseIterable, Identifiable {
        case automatic, mainland, international
        var id: Self { self }

        init(from decoder: any Decoder) throws {
            self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .automatic
        }
    }

    /// 取 YouTube 音频时先用哪个客户端，值是核心里的名字
    enum YouTubePlayer: String, Codable, CaseIterable, Identifiable {
        case automatic = "", visionOS = "VISIONOS", androidVR = "ANDROID_VR"
        var id: Self { self }

        init(from decoder: any Decoder) throws {
            self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .automatic
        }
    }

    var region = Region.automatic
    var usesYouTube = true
    /// 留空时跟着系统走
    var youtubeLanguage = ""
    var youtubeCountry = ""
    var hidesExplicit = false
    var hidesMusicVideos = false
    var youtubePlayer = YouTubePlayer.automatic
    /// 搜索里各平台的先后，存 [Platform.name]。没排过时为空
    var platformOrder: [String] = []
    /// 模组音源的先后，存来源的标识。没排过时按安装的顺序
    var modOrder: [String] = []

    static let detectedInternational = SyncCatalogRules.companion.isInternational()
    static let languages = SyncCatalogRules.companion.languageTags
    static let countries = SyncCatalogRules.companion.countryCodes

    /// 海外用户先看 YouTube，国内用户先看网易云和哔哩哔哩
    var isInternational: Bool {
        switch region {
        case .automatic: Self.detectedInternational
        case .mainland: false
        case .international: true
        }
    }

    /// 关掉 YouTube 后，它在哪里都不出现
    var streamingPlatforms: [Platform] {
        let youtube = usesYouTube ? [Platform.youtube] : []
        return isInternational ? youtube + [.netease, .bilibili] : [.netease, .bilibili] + youtube
    }

    func searchPlatforms(hasServer: Bool, hasMods: Bool) -> [Platform] {
        let standard = streamingPlatforms + (hasMods ? [.mod] : []) + (hasServer ? [.subsonic] : []) + [.local]
        let chosen = platformOrder.compactMap { name in standard.first { $0.name == name } }
        return chosen + standard.filter { !chosen.contains($0) }
    }

    /// 排好顺序存起来。眼下看不到的平台（没加服务器、没装模组、关了 YouTube）留在原来的位置
    mutating func setSearchOrder(_ shown: [Platform]) { platformOrder = merged(shown.map(\.name), into: platformOrder) }
    mutating func setModOrder(_ shown: [String]) { modOrder = merged(shown, into: modOrder) }

    private func merged(_ shown: [String], into order: [String]) -> [String] {
        var next = shown.makeIterator()
        let kept = order.map { shown.contains($0) ? next.next() ?? $0 : $0 }
        return kept + shown.filter { !kept.contains($0) }
    }

    var choices: ContentChoices {
        ContentChoices(
            usesYouTube: usesYouTube,
            youtube: SyncCatalogRules(languageTag: youtubeLanguage, countryCode: youtubeCountry, hideExplicit: hidesExplicit, hideMusicVideos: hidesMusicVideos),
            player: youtubePlayer.rawValue
        )
    }

    /// 变了就要重新取内容
    var feedKey: String { "\(usesYouTube)-\(youtubeLanguage)-\(youtubeCountry)-\(hidesExplicit)-\(hidesMusicVideos)" }
}
