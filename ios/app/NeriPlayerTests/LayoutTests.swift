import CoreGraphics
import Foundation
import NeriCore
import SwiftUI
import Testing
@testable import NeriPlayer

struct LayoutTests {
    /// 八张统计卡片：手机三列补满末行，平板四列或八列，都不留缺口
    @Test(arguments: [(3, 3), (4, 4), (7, 4), (8, 8), (12, 8), (2, 2), (0, 1)])
    func tilesFillTheirRows(most: Int, expected: Int) {
        #expect(EvenGrid.columns(for: 8, fitting: most) == expected)
    }

    /// 手机一列，竖着的平板两列，13 英寸横过来三列；每一列都完整，正好占满两边留白之间
    @Test(arguments: [(335.0, 1), (794, 2), (1046, 3)])
    func songColumnsAreShownWhole(room: CGFloat, columns: Int) {
        let layout = ColumnLayout(room: room, least: 300, spacing: 20, count: 7)
        #expect(layout.visible == columns)
        #expect(abs(layout.width * CGFloat(columns) + 20 * CGFloat(columns - 1) - room) < 0.01)
    }

    /// iPad 横着拿时歌单分左右两栏；竖着、开着侧栏或者分屏时地方不够，手机横过来也太矮，都不分
    @Test(arguments: [(1133.0, 744.0), (1210, 834), (1376, 1032), (1056, 1032)])
    func playlistsSplitWhenThereIsRoom(width: CGFloat, height: CGFloat) throws {
        guard case .split(let panel, let cover) = TrackListLayout(CGSize(width: width, height: height), isPad: true) else { throw NotSplit() }
        #expect(panel >= 300 && panel <= 370 && width - panel >= 600)
        // 封面两边各留 20，下面还放得下歌名、按钮和迷你播放器
        #expect(cover <= panel - 40 && height - cover >= 400)
    }

    private struct NotSplit: Error {}

    @Test(arguments: [(744.0, 1133.0, true), (1032, 1376, true), (813, 744, true), (956, 440, true), (890, 834, true), (402, 874, false), (375, 1032, false)])
    func playlistsStayInOneColumn(width: CGFloat, height: CGFloat, isWide: Bool) {
        #expect(TrackListLayout(CGSize(width: width, height: height), isPad: true) == (isWide ? .wide : .narrow))
        #expect(TrackListLayout(CGSize(width: 951, height: 669), isPad: false) == .wide, "展开的折叠屏 iPhone")
    }

    /// 撤销移除时回到原来的位置，这期间新加的、换过先后的都留着
    @Test func removedItemsComeBackWhereTheyWere() {
        let before = ["a", "b", "c", "d"]
        #expect(["a", "c", "d"].restoring(["b"], from: before) == before)
        #expect(["b", "c", "d"].restoring(["a"], from: before) == before)
        #expect(["a", "d"].restoring(["b", "c"], from: before) == before)
        #expect(["d", "c", "a", "new"].restoring(["b"], from: before) == ["d", "c", "a", "b", "new"])
        #expect([String]().restoring(["a", "b"], from: before) == ["a", "b"])
        #expect(before.restoring(["b"], from: before) == before)
    }

    /// 两个号码的验证码各等各的，换来换去也不能提前再发
    @Test func eachNumberWaitsForItsOwnCode() {
        let start = Date(timeIntervalSince1970: 1_000_000)
        var waits = CodeWaits()
        #expect(!waits.hasSent(to: "甲") && waits.left(for: "甲", at: start) == 0)
        waits.sent(to: "甲", at: start)
        #expect(waits.left(for: "甲", at: start) == 60 && waits.left(for: "乙", at: start) == 0)
        waits.sent(to: "乙", at: start.addingTimeInterval(20))
        #expect(waits.left(for: "甲", at: start.addingTimeInterval(20.4)) == 40 && waits.left(for: "乙", at: start.addingTimeInterval(20.4)) == 60)
        #expect(waits.left(for: "甲", at: start.addingTimeInterval(60)) == 0 && waits.isCounting(at: start.addingTimeInterval(60)))
        #expect(!waits.isCounting(at: start.addingTimeInterval(80)) && waits.hasSent(to: "乙") && !waits.hasSent(to: "丙"))
    }

    /// 页码点数的是能停下的位置，列数比一屏少时不翻页
    @Test func pagesFollowTheColumns() {
        let layout = ColumnLayout(room: 335, least: 150, spacing: 10, count: 5)
        #expect(layout.visible == 2 && layout.pages(5) == 4)
        #expect(layout.page(at: 0, of: 5) == 0)
        #expect(layout.page(at: layout.width + 10, of: 5) == 1)
        #expect(layout.page(at: 5000, of: 5) == 3)
        #expect(layout.page(at: -80, of: 5) == 0)
        let short = ColumnLayout(room: 335, least: 150, spacing: 10, count: 1)
        #expect(short.visible == 1 && short.pages(1) == 1 && short.width == 335)
    }

    /// 名次的位数越多，字放大到的上限越小，不会把歌名挤没
    @Test func longerRanksGrowLess() {
        #expect([1, 10, 100, 1_000].map(rankSize) == [.accessibility5, .accessibility1, .xxLarge, .xLarge])
        #expect(rankSize(9) == rankSize(1) && rankSize(99) == rankSize(10))
    }

    /// 横着的一排按最高的那张占地方，排在很后面的也算；还没有卡片时留给载入和重试的那一格
    @MainActor @Test func railsLeaveRoomForTheirTallestCard() {
        func height(_ view: some View) -> CGFloat { UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: 375, height: 10_000)).height }
        let cards = Array(0..<40)
        #expect(height(Rail(cards, id: \.self, words: { $0 == 33 ? 9 : 1 }) { Color.red.frame(width: 100, height: $0 == 33 ? 180 : 150) }) == 180)
        #expect(height(Rail(cards, id: \.self) { _ in Color.red.frame(width: 100, height: 150) }) == 150)
        #expect(height(Rail([Int](), id: \.self) { _ in Color.red } tail: { Color.blue.frame(width: 120, height: 72) }) == 72)
        #expect(cardWords("短", "有说明") > cardWords("没有说明的名字再长也没有它高"))
        #expect(cardWords("四个汉字") == cardWords("abcdefgh"))
    }

    /// 操作记录里的两个按钮在小屏手机上：英文并排一行放得下，别的语言放不下就上下排，字都不换行
    @MainActor @Test(arguments: ["en", "zh-Hans", "zh-Hant", "ja", "ko", "es", "pt", "fr", "de", "it", "ru", "tr", "id", "vi", "th"], ["重做", "撤销"])
    func sideBySideButtonsNeverWrap(language: String, first: String) {
        func height(_ keys: [String], width: CGFloat) -> CGFloat {
            let row = ButtonRow { ForEach(keys, id: \.self) { Button(LocalizedStringKey($0), systemImage: "arrow.uturn.backward") {} } }
                .buttonStyle(.bordered).buttonBorderShape(.capsule).controlSize(.small).environment(\.locale, Locale(identifier: language))
            return UIHostingController(rootView: row).sizeThatFits(in: CGSize(width: width, height: 10_000)).height
        }
        let keys = [first, "回退到这一步之前"], room: CGFloat = 375 - 32 - 46
        let one = keys.map { height([$0], width: 2_000) }.max() ?? 0, both = height(keys, width: room)
        #expect(both <= (["en", "zh-Hans", "zh-Hant"].contains(language) ? one : one * 2 + 8) + 1, "\(both) \(one)")
        #expect(height(keys, width: 150) <= one * 2 + 9)
    }

    /// 换了账号列表会从头来，前一张列表要的下一页不能接上去；取到一半离开不算失败
    @Test func aLatePageBelongsToTheListThatAskedForIt() {
        let first = SearchPage(songs: [], collections: [.make(platform: .netease, kind: .playlist, id: "1", title: "甲", coverUrl: nil)], hasMore: true, cursor: "50", episodes: [:])
        var asked = PagedResults(first)
        let list = asked.list
        #expect(asked.startNext()?.cursor == "50")
        #expect(asked.startNext() == nil)
        asked.pause()
        #expect(!asked.hasFailed)
        #expect(asked.startNext()?.cursor == "50")
        asked.append(first)
        #expect(asked.list == list && asked.collections.count == 1)
        #expect(PagedResults(first).list != list && PagedResults().list != list)
    }

    /// 列表改过以后悄悄重新取的那一份，只能换到它要换的那一张上；连着改两次时，先改的那次晚到了也不算
    @Test func aLateRefreshDoesNotUndoANewerOne() {
        func song(_ id: String) -> Song {
            Song(platform: .netease, id: id, title: id, artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
                 partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
        }
        var results = PagedResults(SearchPage(songs: [song("1")], collections: [], hasMore: false, cursor: nil, episodes: [:]))
        let list = results.list
        let second = results.refresh([song("1"), song("2"), song("3")], edits: 2, of: list)
        let first = results.refresh([song("1"), song("2")], edits: 1, of: list)
        #expect(second && !first && results.songs.map(\.id) == ["1", "2", "3"] && results.edits == 2 && results.list == list)
        var next = PagedResults()
        let other = next.refresh([song("1")], edits: 3, of: list)
        #expect(!other && next.songs.isEmpty)
    }

    /// 载入时占的地方和真的那一排一样高，不然到了以后会把下面的内容顶开
    @MainActor @Test(arguments: [375.0, 402, 834], [4, 6, 12]) func featuredPlaceholderIsAsTallAsTheRealShelf(width: CGFloat, count: Int) async throws {
        let lists = (0..<count).map { CollectionRef.make(platform: .netease, kind: .playlist, id: "\($0)", title: "名字很长很长很长很长的一张歌单", coverUrl: nil) }
        let placeholder = try await settledHeight(width: width) { _ in ShelfPlaceholder(look: .featured) }
        let shelf = try await settledHeight(width: width) { FeaturedPages(collections: lists, zoom: $0) }
        #expect(placeholder > 400 && abs(placeholder - shelf) < 1, "\(placeholder) \(shelf)")
    }

    /// 名字有长有短、有没有说明、榜单给没给前三名，载入前后都一样高；字调大了也是
    @MainActor @Test(arguments: [ShelfId.Look.artists, .cards, .charts, .playlists], [DynamicTypeSize.large, .accessibility2])
    func placeholdersAreAsTallAsTheirShelves(look: ShelfId.Look, type: DynamicTypeSize) async throws {
        func item(_ title: String, _ detail: String, _ highlights: [String] = []) -> CollectionRef {
            CollectionRef(platform: .netease, kind: look == .artists ? .artist : look == .charts ? .chart : .playlist, id: title, title: title, subtitle: detail, coverUrl: nil, trackCount: 0, playCount: 0, highlights: highlights, ownerId: "", isEditable: false, isPublic: false)
        }
        let long = item("名字特别特别特别特别特别特别特别长的一个", "说明也很长很长很长很长很长很长很长很长很长很长"), short = item("短", "")
        let mixed = [short, long, item("榜", "每天更新", ["第一名 - 甲", "第二名 - 乙", "第三名 - 丙"])]
        let placeholder = try await settledHeight(width: 375) { _ in ShelfPlaceholder(look: look).dynamicTypeSize(type) }
        for items in [mixed, [short], [long]] {
            let shelf = try await settledHeight(width: 375) { zoom in
                Group {
                    switch look {
                    case .artists: CardRail(collections: items, size: 88, spacing: 16, zoom: zoom)
                    case .cards: CardRail(collections: items, size: 148, spacing: 14, zoom: zoom)
                    case .charts: Rail(items, id: \.key, spacing: 12) { ChartCard(chart: $0, zoom: zoom) }
                    default: Rail(items, id: \.key, spacing: 12) { FeaturedCard(collection: $0, zoom: zoom).frame(width: 150) }
                    }
                }
                .dynamicTypeSize(type)
            }
            #expect(placeholder > 100 && abs(placeholder - shelf) < 1, "\(look) \(placeholder) \(shelf)")
        }
    }

    /// 平台回答之前又按过的，听后按的；没成就退回去
    @MainActor @Test func aLateAnswerDoesNotUndoASubscription() async throws {
        let podcasts = PodcastSubscriptions()
        let asked = podcasts.turn("7", for: "1")
        try await podcasts.change("7", for: "1", to: true) {
            #expect(podcasts.isWaiting("7", for: "1"))
            podcasts.learn(false, "7", for: "1", asked: podcasts.turn("7", for: "1"))
        }
        podcasts.learn(false, "7", for: "1", asked: asked)
        #expect(podcasts.isOn("7", for: "1") == true && podcasts.edits == 1 && !podcasts.isWaiting("7", for: "1"))
        #expect(podcasts.isOn("7", for: "2") == nil)
        await #expect(throws: CancellationError.self) { try await podcasts.change("7", for: "1", to: false) { throw CancellationError() } }
        // 没成的那次平台也可能已经改了，媒体库里的列表要再看一眼
        #expect(podcasts.isOn("7", for: "1") == true && podcasts.edits == 2)
        podcasts.learn(false, "7", for: "1", asked: podcasts.turn("7", for: "1"))
        #expect(podcasts.isOn("7", for: "1") == false && podcasts.edits == 3)
    }

    /// 列宽是排版以后才量出来的，要放进窗口里等它排完
    @MainActor private func settledHeight(width: CGFloat, @ViewBuilder of content: @escaping (Namespace.ID) -> some View) async throws -> CGFloat {
        let measured = Measured()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: width, height: 1_200))
        window.rootViewController = UIHostingController(rootView: Stage(measured: measured, content: content))
        window.isHidden = false
        defer { window.isHidden = true }
        var last: CGFloat = -1
        for _ in 0..<100 where last != measured.height || last <= 0 {
            last = measured.height
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(100))
        }
        return measured.height
    }

    @MainActor private final class Measured { var height: CGFloat = 0 }

    private struct Stage<Content: View>: View {
        let measured: Measured
        @ViewBuilder let content: (Namespace.ID) -> Content
        @Namespace private var zoom

        var body: some View {
            ScrollView { content(zoom).onGeometryChange(for: CGFloat.self) { $0.size.height } action: { measured.height = $0 } }
                .environment(AppModel.shared).environment(Router.shared)
        }
    }

    /// 滑到底露出来的那一行按页取：一页里一首新的都没有也要接着取，连着好几页都空才停下来等人点
    @MainActor @Test(arguments: [0, 0, 0, 40]) func theListKeepsReadingPagesWithoutNewSongs(delay: Int) async throws {
        let reading = Reading(delay: delay)
        // 列表里的行要在真的窗口里才会露出来
        let window = UIWindow(windowScene: try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first))
        window.rootViewController = UIHostingController(rootView: ReadingPage(reading: reading).environment(AppModel.shared).environment(Router.shared))
        window.isHidden = false
        defer { window.isHidden = true }
        for _ in 0..<200 where !reading.results.isBarren { try await Task.sleep(for: .milliseconds(100)) }
        #expect(reading.results.page == 4 && reading.asked == 4)
        try await Task.sleep(for: .milliseconds(500))
        #expect(reading.asked == 4)
    }

    @MainActor @Observable final class Reading {
        private static func page(_ songs: [Song]) -> SearchPage { SearchPage(songs: songs, collections: [], hasMore: true, cursor: "x", episodes: [:]) }
        var results = PagedResults(page([]))
        @ObservationIgnored var asked = 0
        private let delay: Int

        init(delay: Int) { self.delay = delay }

        /// 平台过 `delay` 毫秒才回答
        func load() {
            guard results.startNext() != nil else { return }
            asked += 1
            Task {
                if delay > 0 { try? await Task.sleep(for: .milliseconds(delay)) }
                results.append(Self.page([]))
            }
        }
    }

    private struct ReadingPage: View {
        let reading: Reading

        var body: some View {
            NavigationStack {
                TrackListPage(
                    header: .init(title: "夜航电台", songCount: 800, listsEpisodes: true), content: .ready(reading.results.songs),
                    more: .init(page: reading.results.page, isBarren: reading.results.isBarren, load: reading.load), retry: {}
                ) { EmptyView() } extra: { EmptyView() }
            }
        }
    }

    /// 早上六点（北京时间）换一批，前一秒还是昨天的
    @Test func recommendationsChangeAtSixInBeijing() throws {
        let six = try Date("2026-12-26T06:00:00+08:00", strategy: .iso8601)
        #expect(six.addingTimeInterval(-1).recommendationBatch + 1 == six.recommendationBatch)
        #expect(six.recommendationBatch == six.addingTimeInterval(86_399).recommendationBatch)
        #expect(six.addingTimeInterval(-10).untilNextRecommendations == 70)
        #expect(six.untilNextRecommendations == 86_460)
    }

    /// 一页新的都没有时接着取，连着好几页都这样就停下来等人点
    @Test func emptyPagesAreNotReadForever() {
        let empty = SearchPage(songs: [], collections: [], hasMore: true, cursor: "x", episodes: [:])
        var results = PagedResults(empty)
        #expect(results.goesOn && !results.isBarren)
        for _ in 0..<4 { results.append(empty) }
        #expect(!results.goesOn && results.isBarren && results.hasMore && results.page == 4)
        #expect(results.isWaiting, "后面还有，要能点一下接着找")
        #expect(results.startNext()?.page == 5 && !results.isWaiting)
        results.append(SearchPage(songs: [], collections: [.make(platform: .netease, kind: .playlist, id: "1", title: "甲", coverUrl: nil)], hasMore: true, cursor: "y", episodes: [:]))
        #expect(!results.isBarren)
    }

    /// 登录过期以后账号还留着，但已经不能发言，要给出登录的入口
    @Test func anExpiredAccountCannotComment() {
        func info(isExpired: Bool) -> AccountInfo { AccountInfo(userId: "1", name: "甲", avatarUrl: nil, savedAtMs: 0, isExpired: isExpired) }
        func song(_ platform: Platform) -> Song {
            Song(platform: platform, id: "1", title: "歌", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
                 partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
        }
        let state = AccountsState(netease: info(isExpired: false), bilibili: info(isExpired: true), youtube: nil, servers: [])
        #expect(state.canComment(on: song(.netease)) && !state.canComment(on: song(.bilibili)))
        #expect(!AccountsState(netease: nil, bilibili: nil, youtube: nil, servers: []).canComment(on: song(.netease)))
    }

    @Test func fewTilesStayOnOneRowWhenTheyFit() {
        #expect(EvenGrid.columns(for: 5, fitting: 6) == 5)
        #expect(EvenGrid.columns(for: 5, fitting: 3) == 3)
    }

    /// 字很大时一个标签就可能比屏幕还宽，要在里面换行，不能伸出去
    @MainActor @Test
    func aTagWiderThanTheScreenWraps() {
        func height(_ tags: [String]) -> CGFloat {
            UIHostingController(rootView: FlowLayout { ForEach(tags, id: \.self) { Text(verbatim: $0) } }).sizeThatFits(in: CGSize(width: 200, height: CGFloat.infinity)).height
        }
        let line = height(["短"])
        #expect(line > 0 && height(["短", "也短"]) == line)
        #expect(height([String(repeating: "很长的标签", count: 20)]) > line * 4)
        #expect(height([String(repeating: "很长的标签", count: 20), "短"]) > line * 5)
    }

    /// 引导里的歌词预览唱完要接着从头滚，暂停多久都停在原处
    @MainActor @Test
    func theSampleSongGoesRoundAndKeepsItsPlaceWhilePaused() {
        var clock = PlayerSample.Clock()
        let count = PlayerSample.lines.count, later = Date.now.addingTimeInterval(PlayerSample.lineSeconds * (Double(count) + 0.5))
        #expect(clock.turn(later) == count)
        #expect(PlayerSample.line(clock.turn(later)).id == 0)
        #expect(abs(clock.position(later) - PlayerSample.lineSeconds / 2) < 0.1)

        clock.toggle()
        #expect(!clock.isPlaying)
        #expect(clock.elapsed(later) == clock.elapsed(later.addingTimeInterval(100)))

        let held = clock.elapsed(.now)
        clock.toggle()
        #expect(clock.isPlaying)
        #expect(abs(clock.elapsed(.now) - held) < 0.1)
    }

    /// 长按图标点几次“播放历史”都只开着一页；从别的页面里点开的照常一层层叠
    @MainActor
    @Test func pagesOpenedFromOutsideDoNotPileUp() {
        let router = Router()
        router.tab = .library
        router.open(.localSongs)
        for _ in 0..<3 { router.reveal(.history) }
        #expect(router.libraryPath == [.localSongs, .history])
        router.reveal(.downloads)
        router.showsPlayer = true
        router.reveal(.history)
        #expect(router.libraryPath == [.localSongs, .history] && !router.showsPlayer)
        router.open(.history)
        #expect(router.libraryPath == [.localSongs, .history, .history])
        router.tab = .home
        router.reveal(.history)
        #expect(router.homePath == [.history] && router.libraryPath.count == 3)
        router.popToRoot()
        #expect(router.homePath.isEmpty && router.libraryPath.count == 3)
        // 从链接来的还不知道名字，也是同一张
        router.tab = .explore
        for title in ["夜里听", ""] { router.reveal(.collection(.make(platform: .netease, kind: .playlist, id: "1", title: title, coverUrl: nil))) }
        #expect(router.explorePath.count == 1)
    }

    /// 大图拖到哪里都不会整张离开屏幕；没放大时居中
    @Test func aZoomedPictureStaysOnTheScreen() {
        let room = CGSize(width: 400, height: 800), square = CGSize(width: 1000, height: 1000), far = CGSize(width: 900, height: -900)
        #expect(ZoomablePicture.bounded(far, image: square, scale: 1, in: room) == .zero)
        #expect(ZoomablePicture.bounded(far, image: square, scale: 2, in: room) == CGSize(width: 200, height: 0))
        #expect(ZoomablePicture.bounded(far, image: square, scale: 4, in: room) == CGSize(width: 600, height: -400))
        #expect(ZoomablePicture.bounded(CGSize(width: 10, height: 5), image: square, scale: 4, in: room) == CGSize(width: 10, height: 5))
        #expect(ZoomablePicture.bounded(far, image: .zero, scale: 3, in: room) == .zero)
    }
}
