import Foundation
import NeriCore
import SwiftUI

/// 界面样子和手感的偏好，整份存成一个 JSON
struct LookSettings: Codable, Equatable {
    /// 主题色跟着正在放的那首歌的封面变，没有封面时才用选的颜色
    var followsCover = true
    /// 自己挑的主题色，0xRRGGBB
    var customAccent: UInt32 = 0x3B5BA5
    /// 存进取色盘的颜色，先存的在前
    var savedAccents: [UInt32] = []
    var wallpaperBlur = 0.0
    var wallpaperOpacity = 0.35
    var playerBackground = PlayerBackgroundStyle.flowing
    /// 流体背景跟着音量和鼓点起伏
    var followsMusic = true
    /// 用模糊的封面做背景时，糊到什么程度、压多暗
    var coverBlur = 24.0
    var coverShade = 0.2
    var usesHaptics = true
    /// 停在播放页时不熄屏；只看歌词时另有一个开关
    var keepsPlayerAwake = false
    var scrollsTitles = true
    /// 音质标记上写明实际的编码、位深和采样率
    var showsAudioDetails = false
    var startPage = StartPage.home
    var textSize = TextSize.system
    /// 播放页封面和歌词两种画面各自的按键大小
    var controlSize = PlayerControlSize.medium
    var lyricControlSize = PlayerControlSize.medium
    /// 播放页底栏垫一块圆角底板
    var docksTools = false

    static let savedAccentLimit = 12
    static let blurRange = 0.0...25.0
    static let opacityRange = 0.1...1.0
    static let coverBlurRange = 0.0...80.0
    static let coverShadeRange = 0.0...0.8
}

/// 应用里的文字大小。跟随系统时用“设置 → 辅助功能”里的
enum TextSize: String, Codable, CaseIterable, Identifiable {
    case system, small, medium, large, larger
    var id: Self { self }

    init(from decoder: any Decoder) throws {
        self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .system
    }

    var title: LocalizedStringKey {
        switch self {
        case .system: "跟随系统"
        case .small: "小"
        case .medium: "中"
        case .large: "大"
        case .larger: "特大"
        }
    }

    private var category: UIContentSizeCategory? {
        switch self {
        case .system: nil
        case .small: .small
        case .medium: .large
        case .large: .extraLarge
        case .larger: .extraExtraLarge
        }
    }

    /// 改在窗口上，弹出来的面板也一起变
    func apply() {
        for scene in UIApplication.shared.windowScenes {
            if let category { scene.traitOverrides.preferredContentSizeCategory = category } else { scene.traitOverrides.remove(UITraitPreferredContentSizeCategory.self) }
        }
    }
}

/// 播放页按键的大小，和安卓同样三档
enum PlayerControlSize: String, Codable, CaseIterable, Identifiable {
    case small, medium, large
    var id: Self { self }

    init(from decoder: any Decoder) throws {
        self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .medium
    }

    var title: LocalizedStringKey {
        switch self {
        case .small: "小"
        case .medium: "中"
        case .large: "大"
        }
    }

    var scale: CGFloat {
        switch self {
        case .small: 0.9
        case .medium: 1
        case .large: 1.2
        }
    }
}

/// 打开应用时停在哪一页
enum StartPage: String, Codable, CaseIterable, Identifiable {
    case home, explore, library
    var id: Self { self }

    init(from decoder: any Decoder) throws {
        self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .home
    }

    var title: LocalizedStringResource {
        switch self {
        case .home: "首页"
        case .explore: "探索"
        case .library: "媒体库"
        }
    }

    var tab: AppTab {
        switch self {
        case .home: .home
        case .explore: .explore
        case .library: .library
        }
    }
}

/// 播放页铺在后面的东西
enum PlayerBackgroundStyle: String, Codable, CaseIterable, Identifiable {
    case flowing, blurred, plain
    var id: Self { self }

    init(from decoder: any Decoder) throws {
        self = try Self(rawValue: decoder.singleValueContainer().decode(String.self)) ?? .flowing
    }
}

/// 首页的一块内容
enum HomeBlock: Hashable, Identifiable {
    case opened, recent, roaming, artists
    case shelf(ShelfId)
    /// 音源模组放进来的一排
    case added(id: String, title: String)

    var id: String {
        switch self {
        case .opened: "opened"
        case .recent: "recent"
        case .roaming: "roaming"
        case .artists: "artists"
        case .shelf(let id): id.name
        case .added(let id, _): id
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .opened: "继续播放"
        case .recent: "最近播放"
        case .roaming: "漫游"
        case .artists: "你常听的歌手"
        case .shelf(let id): id.title
        case .added(_, let title): LocalizedStringResource(String.LocalizationValue(title))
        }
    }

    static let addedPrefix = "mod:"

    /// 和安卓同样的先后：自己的和今天的在前，再是私人雷达、榜单、歌单，最后是别的平台
    static let standard: [HomeBlock] = [.opened, .shelf(.dailySongs), .roaming, .recent, .shelf(.privateRadar), .shelf(.radarPlaylists), .artists] + [
        ShelfId.soaringSongs, .latestSongs, .hotSongs, .theNewSongs, .charts, .recommendedPlaylists, .dailyPlaylists,
        .selectedPlaylists, .latestAlbums, .hotArtists, .podcasts, .hotPodcasts, .serverRecent, .serverRandom, .biliCharts, .biliHot, .youtubePicks
    ].map(HomeBlock.shelf)

    /// 海外用户先看 YouTube 的推荐
    static let international: [HomeBlock] = [.opened, .shelf(.youtubePicks), .recent] + standard.filter { ![.opened, .recent, .shelf(.youtubePicks)].contains($0) }
}

extension ShelfId {
    /// 有的要登录网易云才有，有的要先加服务器
    func isAvailable(_ accounts: AccountsState) -> Bool {
        switch self {
        case .dailySongs, .privateRadar, .dailyPlaylists: accounts.netease != nil
        case .serverRecent, .serverRandom: !accounts.servers.isEmpty
        default: true
        }
    }
}

/// 首页各块的先后和显示
struct HomeLayout: Codable, Equatable {
    /// 用户排过的顺序，没排过时为空
    var order: [String] = []
    var hidden: Set<String> = []

    /// 新版本多出来的块插在它默认的前一块后面。`added` 是模组现在放进来的，没排过时接在继续播放后面
    func blocks(isInternational: Bool, added: [HomeBlock] = []) -> [HomeBlock] {
        var standard = isInternational ? HomeBlock.international : HomeBlock.standard
        standard.insert(contentsOf: added, at: 1)
        var result = order.compactMap { id in standard.first { $0.id == id } }
        guard !result.isEmpty else { return standard }
        for (index, block) in standard.enumerated() where !result.contains(block) {
            let previous = index > 0 ? result.firstIndex(of: standard[index - 1]) : nil
            result.insert(block, at: previous.map { $0 + 1 } ?? 0)
        }
        return result
    }

    func visible(isInternational: Bool, added: [HomeBlock] = []) -> [HomeBlock] { blocks(isInternational: isInternational, added: added).filter { !hidden.contains($0.id) } }

    /// 用户拖过以后的顺序。暂时不在的模组那几排也记着，回来时还认得
    mutating func arrange(_ shown: [HomeBlock]) {
        let ids = shown.map(\.id)
        order = ids + order.filter { $0.hasPrefix(HomeBlock.addedPrefix) && !ids.contains($0) }.prefix(200)
    }
}
