import NeriCore
import SwiftUI
import Testing
import UIKit
@testable import NeriPlayer

/// 从应用外面来的：小组件和灵动岛上的按键、分享链接
@MainActor
@Suite(.serialized)
struct OutsideTests {
    private let app = AppModel.shared

    private func song(_ id: String) -> Song {
        Song(
            platform: .local, id: id, title: "歌 \(id)", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    private func show(_ song: Song) async throws {
        await app.start()
        app.core.player.play(songs: [song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        app.core.player.pause()
        for _ in 0..<200 where app.player.song?.key != song.key { try await Task.sleep(for: .milliseconds(20)) }
        try #require(app.player.song?.key == song.key)
    }

    private func settles(_ song: Song, isLit: Bool) async throws -> Bool {
        for _ in 0..<100 where app.isFavorite(song) != isLit { try await Task.sleep(for: .milliseconds(20)) }
        return app.isFavorite(song) == isLit
    }

    // MARK: 红心

    /// 桌面上的红心可能还没跟上。按空心的只会收藏，按亮着的只会取消，按几次都一样
    @Test func aStaleHeartDoesWhatItShows() async throws {
        let song = song("outside-heart")
        try await show(song)
        defer { app.core.player.clear() }
        try await app.core.setFavorite(song: song, favorite: true)
        #expect(try await settles(song, isLit: true))
        for _ in 0..<2 {
            await app.run(.heart(isLit: false), song: song.key)
            #expect(try await app.core.localFavoriteKeys().contains(song.key), "刚收藏的不能被空心的按钮取消掉")
        }
        for _ in 0..<2 {
            await app.run(.heart(isLit: true), song: song.key)
            #expect(try await !app.core.localFavoriteKeys().contains(song.key))
        }
        #expect(try await settles(song, isLit: false))
        // 已经换了歌，按的是前一首的
        await app.run(.heart(isLit: false), song: "local:another")
        #expect(try await !app.core.localFavoriteKeys().contains(song.key))
    }

    /// 上个版本画好的小组件和快捷指令下的还是反过来的那种
    @Test func theOldCommandStillToggles() async throws {
        let song = song("outside-toggle"), old = try #require(PlaybackCommand(rawValue: "favorite"))
        try await show(song)
        defer { app.core.player.clear() }
        await app.run(old, song: song.key)
        #expect(try await settles(song, isLit: true))
        await app.run(old, song: song.key)
        #expect(try await settles(song, isLit: false))
    }

    /// 房间里别人设备上的歌收藏不了，外面也不画红心
    @Test func borrowedSongsHaveNoHeartOutside() async throws {
        let surfaces = try #require(app.surfaces)
        defer { app.core.player.clear() }
        for (id, isAllowed) in [("outside-own", true), ("lan-session:outside", false)] {
            let song = song(id)
            try await show(song)
            #expect(song.isBorrowed != isAllowed)
            let snapshot = try #require(surfaces.snapshot())
            #expect(snapshot.key == song.key && snapshot.canFavorite == isAllowed)
            #expect(surfaces.activityState(of: song).song == (isAllowed ? song.key : nil))
        }
    }

    /// 刚更新完，小组件读到的是上个版本写的那一份，灵动岛里也还是上个版本开的那张
    @Test func whatTheLastVersionWroteStillOpens() throws {
        let snapshot = try JSONDecoder().decode(NowPlayingSnapshot.self, from: Data(#"""
        {"key":"netease:1","title":"歌","artist":"歌手","isPlaying":true,"isMoving":true,"isFavorite":true,"position":1,"duration":2,"rate":1,"at":0,"hasCover":false,"next":[]}
        """#.utf8))
        #expect(snapshot.canFavorite != false && snapshot.isFavorite)
        let state = try JSONDecoder().decode(LyricActivityAttributes.ContentState.self, from: Data(#"""
        {"title":"歌","artist":"歌手","isPlaying":true,"cover":3,"song":"netease:1","isFavorite":false}
        """#.utf8))
        #expect(state.song == "netease:1")
        // 退回上个版本时，多出来的一项它不认识也不影响
        struct Old: Decodable { let key: String; let isFavorite: Bool }
        var next = snapshot
        next.canFavorite = false
        #expect(try JSONDecoder().decode(Old.self, from: JSONEncoder().encode(next)).key == "netease:1")
    }

    // MARK: 链接

    /// 等在半路的链接，放行以后才有结果
    private final class Gate {
        var isWaiting = false
        private var answer: CheckedContinuation<Void, Never>?

        func read(_: String) async throws -> LinkContent? {
            await withCheckedContinuation {
                answer = $0
                isWaiting = true
            }
            // 完整的歌单链接不用联网就认得出来
            return try await AppModel.shared.core.catalog.openLink(text: "https://music.163.com/playlist?id=123456")
        }

        func open() { answer?.resume() }
    }

    /// 短链接要联网才知道是什么。等的时候用户自己去了别处，就不能再把他拉走
    @Test(arguments: [true, false]) func aLateLinkDoesNotPullTheUserBack(moves: Bool) async throws {
        await app.start()
        let router = Router(), gate = Gate()
        DeepLink.handle(try #require(URL(string: "neriplayer://open?link=short")), app: app, router: router, read: gate.read)
        for _ in 0..<200 where !gate.isWaiting { try await Task.sleep(for: .milliseconds(20)) }
        try #require(gate.isWaiting)
        if moves {
            router.tab = .settings
            router.open(.sync)
        }
        gate.open()
        try await Task.sleep(for: .milliseconds(200))
        #expect(router.tab == (moves ? .settings : .explore))
        #expect(router.explorePath.count == (moves ? 0 : 1))
    }

    /// 等的时候 iPad 分屏变窄，侧栏里的歌单自动换到了媒体库，用户没动过，链接还要打开
    @Test func aNarrowerWindowKeepsTheLink() async throws {
        await app.start()
        let router = Router(), gate = Gate()
        router.tab = .playlist(1)
        router.playlistPath = [.sync]
        DeepLink.handle(try #require(URL(string: "neriplayer://open?link=short")), app: app, router: router, read: gate.read)
        for _ in 0..<200 where !gate.isWaiting { try await Task.sleep(for: .milliseconds(20)) }
        try #require(gate.isWaiting)
        router.leaveSidebar([])
        #expect(router.tab == .library)
        gate.open()
        try await Task.sleep(for: .milliseconds(200))
        #expect(router.tab == .explore && router.explorePath.count == 1)
    }

    /// 自动换过位置以后，用户又自己去了别处
    @Test func aNarrowerWindowDoesNotHideAMove() {
        let router = Router()
        router.tab = .playlist(1)
        let place = router.place
        router.leaveSidebar([])
        #expect(router.isStill(at: place))
        router.open(.sync)
        #expect(!router.isStill(at: place))
    }

    /// 以前自动挪过一次，后来的链接等着时用户自己走了同样的路，不能当成没动
    @Test func anOldMoveDoesNotCountForANewLink() {
        let router = Router()
        router.tab = .playlist(1)
        router.leaveSidebar([])
        router.tab = .playlist(1)
        let place = router.rememberPlace()
        router.tab = .library
        #expect(!router.isStill(at: place))
    }

    /// 只打开了播放页也算去了别处
    @Test func aLateLinkDoesNotCloseThePlayer() async throws {
        await app.start()
        let router = Router(), gate = Gate()
        DeepLink.handle(try #require(URL(string: "neriplayer://open?link=short")), app: app, router: router, read: gate.read)
        for _ in 0..<200 where !gate.isWaiting { try await Task.sleep(for: .milliseconds(20)) }
        router.showsPlayer = true
        gate.open()
        try await Task.sleep(for: .milliseconds(200))
        #expect(router.showsPlayer && router.explorePath.isEmpty)
    }

    /// 从小组件点歌词时播放页留着，盖在它上面的面板要收起来
    @Test func thePlayerIsClearedForTheLyrics() async throws {
        let settings = app.settings, before = (settings.hasOnboarded, settings.acceptedStatement)
        (settings.hasOnboarded, settings.acceptedStatement) = (true, Statement.version)
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first), usual = scene.keyWindow
        let window = UIWindow(windowScene: scene), root = UIViewController(), player = UIViewController()
        window.rootViewController = root
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            usual?.makeKey()
            (settings.hasOnboarded, settings.acceptedStatement) = before
        }
        player.modalPresentationStyle = .fullScreen
        await withCheckedContinuation { done in root.present(player, animated: false) { done.resume() } }
        await withCheckedContinuation { done in player.present(UIHostingController(rootView: SleepTimerSheet().environment(app)), animated: false) { done.resume() } }
        let router = Router()
        router.showsPlayer = true
        await router.closeSheets(keepsPlayer: true)
        #expect(player.presentedViewController == nil)
        #expect(root.presentedViewController === player && router.showsPlayer)
        // 上面没有东西时播放页自己不能被收掉
        await router.closeSheets(keepsPlayer: true)
        try await Task.sleep(for: .milliseconds(600))
        #expect(root.presentedViewController === player)
    }

    // MARK: 别的页面

    /// 选文件时系统说没拿到，要说一声；取消不算
    @Test func aFileThatCannotBePickedIsReported() {
        app.hear(.failure(CocoaError(.fileReadNoPermission)))
        #expect(app.toast != nil)
        #expect(app.recognition.state.trouble == nil && !app.recognition.state.isRunning)
    }

    @Test(arguments: [(120.0, true), (99, true), (320, true), (52, false)]) func onlyTheSmallHeaderCoverIsLeftPlain(size: Double, isDrawn: Bool) {
        #expect(ArtworkView.takesLayer(size) == isDrawn)
    }

    private static func feed(_ count: Int, next: String?) -> FeedPage {
        let item = CollectionRef.make(platform: .youtube, kind: .playlist, id: "a", title: "甲", coverUrl: nil)
        return FeedPage(sections: (0..<count).map { _ in DetailSection(kind: .other, collections: [item], songs: [], title: "推荐", more: nil) }, next: next, notice: nil)
    }

    /// 第一批一排能显示的都没有，后面还有，要接着取。一直没有就停下来，不能取个没完
    @Test(arguments: [true, false]) func anEmptyFirstPageIsNotTheEnd(hasMore: Bool) async throws {
        let window = UIWindow(windowScene: try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first))
        var asked: [String?] = []
        let page = FeedHost { cursor in
            asked.append(cursor)
            // 第三批才有内容，或者永远没有
            return hasMore && asked.count == 3 ? Self.feed(1, next: nil) : Self.feed(0, next: "\(asked.count)")
        }
        window.rootViewController = UIHostingController(rootView: page.environment(app).environment(Router.shared))
        window.isHidden = false
        defer { window.isHidden = true }
        let expected = hasMore ? 3 : 5
        for _ in 0..<150 where asked.count < expected { try await Task.sleep(for: .milliseconds(20)) }
        try await Task.sleep(for: .milliseconds(500))
        #expect(asked.count == expected)
        #expect(Array(asked.prefix(3)) == [nil, "1", "2"])
    }

    private struct FeedHost: View {
        let read: (String?) async throws -> FeedPage
        @Namespace private var zoom

        var body: some View { NavigationStack { YouTubeHomePage(zoom: zoom, read: read) } }
    }

    // MARK: 耳机校正

    private static func correction(_ gain: Int) -> String { "Preamp: -\(gain) dB\nFilter 1: ON PK Fc 100 Hz Gain \(gain) dB Q 1.0" }

    /// 前一个型号还在下载时又用了别的参数，迟到的那份不能盖上去
    @Test func aLateCorrectionDoesNotReplaceANewerOne() throws {
        let sound = app.sound, before = sound.settings
        defer { sound.settings = before }
        func arrive(_ request: SoundModel.CorrectionRequest, _ gain: Int) { if sound.isWanted(request) { _ = sound.importCorrection(Self.correction(gain), for: request.output) } }
        func gain() -> Float? { sound.shape.parametricBands.first?.gainDb }

        // 没有人动过，离开那一页以后到了也照样生效
        arrive(sound.requestCorrection(), 1)
        #expect(gain() == 1 && sound.shape.preampDb == -1)

        // 粘贴导入了另一份
        let pasted = sound.requestCorrection()
        #expect(sound.importCorrection(Self.correction(2)) != nil)
        arrive(pasted, 3)
        #expect(gain() == 2 && sound.shape.preampDb == -2)

        // 又选了一个型号，先选的先到、后到都不算
        let first = sound.requestCorrection(), second = sound.requestCorrection()
        arrive(first, 4)
        #expect(gain() == 2)
        arrive(second, 5)
        arrive(first, 4)
        #expect(gain() == 5)

        // 自己清空了频段
        let cleared = sound.requestCorrection()
        sound.shape.parametricBands = []
        arrive(cleared, 6)
        #expect(sound.shape.parametricBands.isEmpty)

        // 取的时候打开了“按设备分别保存”，写进的是新的那一份
        sound.settings.effects.perOutputEnabled = false
        sound.settings.effects.outputProfiles = [:]
        let shared = sound.requestCorrection()
        sound.savesPerOutput = true
        arrive(shared, 8)
        #expect(gain() == 8)

        // 又给新的那一份选了别的型号，先选的不能顶掉它
        sound.savesPerOutput = false
        sound.settings.effects.outputProfiles = [:]
        let old = sound.requestCorrection()
        sound.savesPerOutput = true
        let latest = sound.requestCorrection()
        arrive(old, 9)
        arrive(latest, 10)
        #expect(gain() == 10)

        // 开关切过去又切回来，存的是同一份，后选的还是要后选的
        sound.savesPerOutput = false
        sound.settings.effects.outputProfiles = [:]
        let early = sound.requestCorrection()
        sound.savesPerOutput = true
        let late = sound.requestCorrection()
        sound.savesPerOutput = false
        arrive(early, 11)
        arrive(late, 12)
        #expect(gain() == 12)

        // 只动了别的，校正照样要
        let other = sound.requestCorrection()
        sound.shape.bassDb = 3
        arrive(other, 7)
        #expect(gain() == 7 && sound.shape.bassDb == 3)
    }
}
