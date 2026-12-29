import NeriCore
import Observation
import SwiftUI

enum AppTab: Hashable {
    case home, explore, library, settings
    /// 大屏侧栏里直接列出来的歌单
    case playlist(Int64)
}

enum Route: Hashable {
    case collection(CollectionRef)
    case playlist(id: Int64, name: String)
    case localSongs
    case downloads
    case history
    case server(id: String, name: String)
    case shelf(ShelfId)
    case youtubeHome
    case songs
    case group(kind: CollectionKind, name: String, artist: String, key: String = "", includesHeard: Bool = false)
    case folder(path: String, name: String)
    case hot(monthly: Bool)
    case listening
    case mood(String, range: ListeningRange?)
    case categories
    case category(MusicCategory)
    case similar(Song)
    case sync
    case dislikes
    case setting(SettingsPage)
    case mod(String)
    /// 模组自己的一页
    case modPage(ModPageLink)
}

struct AddRequest: Identifiable {
    let id = UUID()
    let songs: [Song]
}

/// 页面跳转的唯一出处。播放页里点歌手，也是先收起播放页再在当前标签里打开
@Observable
final class Router {
    /// 桌面图标的快捷操作从场景代理里来，拿不到界面的环境
    static let shared = Router()

    var tab = AppTab.home
    var homePath: [Route] = []
    var explorePath: [Route] = []
    var libraryPath: [Route] = []
    var settingsPath: [Route] = []
    var playlistPath: [Route] = []
    var showsPlayer = false { didSet { if !showsPlayer { (opensLyrics, playerSpot) = (false, nil) } } }
    /// 打开播放页时直接翻到歌词
    var opensLyrics = false
    /// 模组要看播放页的哪一处，翻过去以后清掉
    var playerSpot: ModPlayerSpot?
    var addingToPlaylist: AddRequest?
    var showsTogether = false
    /// 评论、百科、歌曲信息这些围绕一首歌的面板
    var songSheet: SongSheetRequest?
    /// 从提示里的按钮打开的模组登录
    var signingIn: ModSignInRequest?

    func open(_ route: Route) {
        showsPlayer = false
        switch tab {
        case .home: homePath.append(route)
        case .explore: explorePath.append(route)
        case .library: libraryPath.append(route)
        case .settings: settingsPath.append(route)
        case .playlist: playlistPath.append(route)
        }
    }

    func openPlayer(at spot: ModPlayerSpot) {
        guard AppModel.shared.player.hasSong else { return }
        playerSpot = spot
        showsPlayer = true
    }

    /// 从外面打开页面时，先收起正盖在上面的面板。面板还没收完就换页，新的一页会是空白的
    func closeSheets(keepsPlayer: Bool) async {
        addingToPlaylist = nil
        songSheet = nil
        signingIn = nil
        showsTogether = false
        // 页面自己弹的面板这里不认识，从最底下一起收，不然新页面会在它后面打开。引导页和播放页有自己的开关
        let settings = AppModel.shared.settings
        guard settings.hasOnboarded, settings.hasConsented else { return }
        let scene = UIApplication.shared.windowScenes.first { $0.activationState != .background }
        guard let bottom = scene?.keyWindow?.rootViewController else { return }
        if !showsPlayer {
            bottom.dismiss(animated: true)
        } else if keepsPlayer {
            return
        } else {
            showsPlayer = false
        }
        // 正常半秒就收完了
        for _ in 0..<30 where bottom.presentedViewController != nil { try? await Task.sleep(for: .milliseconds(50)) }
    }

    func findSongs() {
        showsPlayer = false
        tab = .explore
    }

    func popToRoot() {
        switch tab {
        case .home: homePath = []
        case .explore: explorePath = []
        case .library: libraryPath = []
        case .settings: settingsPath = []
        case .playlist: playlistPath = []
        }
    }

    /// 屏幕合上后没有侧栏了，停在侧栏歌单里的人要换到媒体库的同一张歌单
    func leaveSidebar(_ playlists: [LocalPlaylist]) {
        guard case .playlist(let id) = tab else { return }
        let playlist = playlists.first { $0.id == id }
        libraryPath = playlist.map { [$0.isLocalFiles ? .localSongs : .playlist(id: id, name: $0.displayName)] + playlistPath } ?? []
        playlistPath = []
        tab = .library
    }
}
