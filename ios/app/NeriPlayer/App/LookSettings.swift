import Foundation
import NeriCore

/// 界面样子和手感的偏好，整份存成一个 JSON
struct LookSettings: Codable, Equatable {
    /// 自己挑的主题色，0xRRGGBB
    var customAccent: UInt32 = 0x3B5BA5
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

    static let blurRange = 0.0...25.0
    static let opacityRange = 0.1...1.0
    static let coverBlurRange = 0.0...80.0
    static let coverShadeRange = 0.0...0.8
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

    var id: String {
        switch self {
        case .opened: "opened"
        case .recent: "recent"
        case .roaming: "roaming"
        case .artists: "artists"
        case .shelf(let id): id.name
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .opened: "继续播放"
        case .recent: "最近播放"
        case .roaming: "漫游"
        case .artists: "你常听的歌手"
        case .shelf(let id): id.title
        }
    }

    static let standard: [HomeBlock] = [.opened, .recent, .shelf(.dailySongs), .roaming, .artists] + [
        ShelfId.privateRadar, .dailyPlaylists, .latestSongs, .soaringSongs, .hotSongs, .theNewSongs, .charts, .radarPlaylists, .recommendedPlaylists,
        .selectedPlaylists, .latestAlbums, .hotArtists, .serverRecent, .serverRandom, .biliHot, .biliCharts, .youtubePicks
    ].map(HomeBlock.shelf)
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

    /// 新版本多出来的块插在它默认的前一块后面
    var blocks: [HomeBlock] {
        var result = order.compactMap { id in HomeBlock.standard.first { $0.id == id } }
        guard !result.isEmpty else { return HomeBlock.standard }
        for (index, block) in HomeBlock.standard.enumerated() where !result.contains(block) {
            let previous = index > 0 ? result.firstIndex(of: HomeBlock.standard[index - 1]) : nil
            result.insert(block, at: previous.map { $0 + 1 } ?? 0)
        }
        return result
    }

    var visible: [HomeBlock] { blocks.filter { !hidden.contains($0.id) } }
}
