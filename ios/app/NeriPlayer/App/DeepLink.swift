import Foundation
import NeriCore

/// 从小组件、快捷指令或别的应用打开某个页面，例如 `neriplayer://page/history`、`neriplayer://open?link=…`
enum DeepLink {
    static let scheme = "neriplayer"

    static func page(_ name: String) -> URL { URL(string: "\(scheme)://page/\(name)")! }

    /// 第几次点链接。刚启动时要等一会儿才能跳，这中间又点了别的，就只去最后那个
    private static var turn = 0

    typealias Read = (String) async throws -> LinkContent?

    /// 只负责跳转，不会自己开始播放，免得网页上的链接弄出声音。`read` 认出链接里是什么，测试时换掉
    static func handle(_ url: URL, app: AppModel, router: Router, read: Read? = nil) {
        guard url.scheme == scheme else { return app.open(file: url) }
        turn += 1
        let turn = turn
        Task {
            await router.closeSheets(keepsPlayer: url.host() == "page" && ["player", "lyrics"].contains(url.lastPathComponent))
            // 收面板的这会儿又点了别的，前一个不能再往下走，不然后一个会以为自己过时了
            guard turn == self.turn else { return }
            await follow(url, turn, app: app, router: router, read: read)
        }
    }

    private static func follow(_ url: URL, _ turn: Int, app: AppModel, router: Router, read: Read?) async {
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        switch url.host() {
        case "page":
            // 刚启动时上次的歌还没读出来，要等一等才知道有没有播放页可开
            if ["player", "lyrics"].contains(url.lastPathComponent) { await app.start() }
            guard turn == self.turn else { return }
            open(page: url.lastPathComponent, app: app, router: router)
        case "open":
            guard let link = query.first(where: { $0.name == "link" })?.value else { return }
            router.arrivals += 1
            let arrival = router.arrivals, place = router.rememberPlace()
            // 又点了别的链接，或者自己去了别的页面，都不再跳了
            let isWanted = { turn == self.turn && arrival == router.arrivals && router.isStill(at: place) }
            app.perform {
                await app.start()
                let content: LinkContent?
                do { content = if let read { try await read(link) } else { try await app.core.catalog.openLink(text: link) } } catch {
                    // 已经去了别处，前一个链接没打开就不用再说了
                    guard isWanted() else { return }
                    throw error
                }
                guard isWanted() else { return }
                guard let content else { return app.show("认不出这个链接", symbol: "link") }
                if let page = content.collection {
                    router.tab = .explore
                    router.reveal(.collection(page))
                } else if let song = content.song {
                    router.songSheet = SongSheetRequest(kind: .info, song: song)
                }
            }
        case "listen-together":
            router.arrivals += 1
            app.perform {
                await app.start()
                guard turn == self.turn else { return }
                app.together.read(url.absoluteString)
                router.showsTogether = true
            }
        default: break
        }
    }

    private static func open(page: String, app: AppModel, router: Router) {
        router.arrivals += 1
        let tabs: [String: AppTab] = ["home": .home, "explore": .explore, "library": .library, "settings": .settings]
        let routes: [String: Route] = [
            "history": .history, "downloads": .downloads, "listening": .listening, "local": .localSongs, "songs": .songs, "daily": .shelf(.dailySongs),
            "hot": .hot(monthly: false), "categories": .categories, "sync": .sync, "dislikes": .dislikes
        ]
        if page.hasPrefix("settings-"), let setting = SettingsPage(rawValue: String(page.dropFirst(9))) {
            router.showsPlayer = false
            router.tab = .settings
            router.settingsPath = [.setting(setting)]
        } else if page == "lyrics" {
            router.showsPlayer = app.player.hasSong
            router.opensLyrics = app.player.hasSong
        } else if page == "player" {
            router.showsPlayer = app.player.hasSong
        } else if page == "together" {
            router.showsTogether = true
        } else if let tab = tabs[page] {
            router.showsPlayer = false
            router.tab = tab
            router.popToRoot()
        } else if let route = routes[page] {
            router.tab = .library
            router.reveal(route)
        }
    }
}
