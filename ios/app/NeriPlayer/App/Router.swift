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
    /// 听歌识曲
    case recognition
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
    /// 真的加进去了才调用，取消和没加成都不算
    var onAdded: () -> Void = {}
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
    var preparing: PrepareRequest?
    var showsTogether = false
    /// 评论、百科、歌曲信息这些围绕一首歌的面板
    var songSheet: SongSheetRequest?
    /// 从提示里的按钮打开的模组登录
    var signingIn: ModSignInRequest?
    /// 从歌词结果过去时要滑到的那首歌，页面打开后取走
    @ObservationIgnored var locating: LyricFinding?
    /// 从外面打开过几次。短链接要联网才知道是什么，等的时候又点了别的，就不用再跳过去
    @ObservationIgnored var arrivals = 0

    /// 现在停在哪里、上面盖着什么。等网络的时候用户自己去了别处，前后就不一样
    var place: [AnyHashable] {
        [tab, homePath, explorePath, libraryPath, settingsPath, playlistPath, showsPlayer, showsTogether, addingToPlaylist?.id, songSheet?.id, signingIn?.id]
    }

    /// 屏幕变窄时自动挪了位置，挪之前和之后其实是同一页
    @ObservationIgnored private var carried: (from: [AnyHashable], to: [AnyHashable])?

    /// 开始等网络之前记下现在在哪里。之前自动挪过的不算，不然等的时候自己走了同样的路，也会当成没动
    func rememberPlace() -> [AnyHashable] {
        carried = nil
        return place
    }

    /// 用户还停在 [earlier] 那里，没有自己去别处
    func isStill(at earlier: [AnyHashable]) -> Bool {
        let place = place
        return place == earlier || carried.map { $0.from == earlier && $0.to == place } == true
    }

    /// 现在这个标签里一层层打开的页面
    private var path: [Route] {
        get {
            switch tab {
            case .home: homePath
            case .explore: explorePath
            case .library: libraryPath
            case .settings: settingsPath
            case .playlist: playlistPath
            }
        }
        set {
            switch tab {
            case .home: homePath = newValue
            case .explore: explorePath = newValue
            case .library: libraryPath = newValue
            case .settings: settingsPath = newValue
            case .playlist: playlistPath = newValue
            }
        }
    }

    func open(_ route: Route) {
        showsPlayer = false
        path.append(route)
    }

    /// 从应用外面点进来的。这个标签里已经开着它就回到它，不然点几次就叠几层，要按几次返回才退得完
    func reveal(_ route: Route) {
        guard let index = path.lastIndex(where: { Self.isSame($0, route) }) else { return open(route) }
        showsPlayer = false
        if index < path.count - 1 { path = Array(path[...index]) }
    }

    /// 链接里的歌单还不知道名字和封面，只比是不是同一张
    private static func isSame(_ one: Route, _ other: Route) -> Bool {
        if case .collection(let one) = one, case .collection(let other) = other { one.key == other.key } else { one == other }
    }

    func openPlayer(at spot: ModPlayerSpot) {
        guard AppModel.shared.player.hasSong else { return }
        playerSpot = spot
        showsPlayer = true
    }

    /// 从外面打开页面时，先收起正盖在上面的面板。面板还没收完就换页，新的一页会是空白的
    func closeSheets(keepsPlayer: Bool) async {
        addingToPlaylist = nil
        preparing = nil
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
            // 播放页留着，定时、音效这些盖在它上面的收起来，不然翻到了歌词也看不见
            guard let player = bottom.presentedViewController, player.presentedViewController != nil else { return }
            player.dismiss(animated: true)
            return await Self.waitUntilClear(player)
        } else {
            showsPlayer = false
        }
        await Self.waitUntilClear(bottom)
    }

    /// 正常半秒就收完了
    private static func waitUntilClear(_ page: UIViewController) async {
        for _ in 0..<30 where page.presentedViewController != nil { try? await Task.sleep(for: .milliseconds(50)) }
    }

    func findSongs() {
        showsPlayer = false
        tab = .explore
    }

    func popToRoot() { path = [] }

    /// 屏幕合上后没有侧栏了，停在侧栏歌单里的人要换到媒体库的同一张歌单
    func leaveSidebar(_ playlists: [LocalPlaylist]) {
        guard case .playlist(let id) = tab else { return }
        let earlier = place
        defer { carried = (earlier, place) }
        let playlist = playlists.first { $0.id == id }
        libraryPath = playlist.map { [$0.isLocalFiles ? .localSongs : .playlist(id: id, name: $0.displayName)] + playlistPath } ?? []
        playlistPath = []
        tab = .library
    }
}
