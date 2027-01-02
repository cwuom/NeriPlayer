import NeriCore
import SwiftUI
import Testing
import UIKit
@testable import NeriPlayer

/// 歌曲列表的一行：滑动时少建东西，停下来该有的都要有
@MainActor
@Suite(.serialized)
struct SongListTests {
    private struct Host<Content: View>: View {
        @ViewBuilder let content: Content
        var body: some View { NavigationStack { content }.environment(AppModel.shared).environment(Router.shared) }
    }

    private static let songs = (0..<200).map { n in
        Song(platform: .netease, id: "\(n)", title: "第 \(n) 首", artist: "歌手", album: "专辑", durationMs: 200_000, coverUrl: nil, artists: [], albumId: "1",
             partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
    }

    private func show(_ view: some View) async throws -> (window: UIWindow, list: UICollectionView) {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: Host { view })
        window.isHidden = false
        for _ in 0..<100 where find(UICollectionView.self, in: window).first?.visibleCells.isEmpty != false { try await Task.sleep(for: .milliseconds(50)) }
        return (window, try #require(find(UICollectionView.self, in: window).first))
    }

    /// 排在页面上哪个位置，要靠一个认得出来的视图
    private struct Marker: UIViewRepresentable {
        final class Mark: UIView {}
        func makeUIView(context: Context) -> Mark { Mark() }
        func updateUIView(_ view: Mark, context: Context) {}
        func sizeThatFits(_ size: ProposedViewSize, uiView: Mark, context: Context) -> CGSize? { CGSize(width: 40, height: 40) }
    }

    private func search(_ text: String, in window: UIWindow) async throws {
        // 搜索框没拉下来时不在画面里，从导航栏上找
        var owners = [try #require(window.rootViewController)], pages: [UINavigationController] = []
        while let next = owners.popLast() {
            if let page = next as? UINavigationController { pages.append(page) }
            owners += next.children
        }
        let search = pages.compactMap { $0.topViewController?.navigationItem.searchController }.first
        let field = try #require(search).searchBar.searchTextField
        field.text = text
        field.sendActions(for: .editingChanged)
        try await Task.sleep(for: .milliseconds(100))
    }

    /// 找到歌以后先列歌，下载进度这些排到后面，不能就此不见；没找到时留在原处
    @Test func theRestOfThePageStaysReachableWhileSearching() async throws {
        let (window, list) = try await show(
            TrackListPage(
                header: .init(title: "下载", songCount: Self.songs.count), content: .ready(Self.songs), more: .init(page: 1, isBarren: true) {}, retry: {}
            ) { EmptyView() } extra: { Marker() }
        )
        defer { close(window) }
        // iPad 横着时封面和按钮在左边单独一栏，列表里没有最上面那一行
        let top = if case .split = TrackListLayout(window.bounds.size, isPad: UIDevice.current.userInterfaceIdiom == .pad) { 0 } else { 1 }
        /// 标记排在第几行，一共几行。最上面是按钮，最下面是“继续往后找”
        func place() -> [Int]? {
            let marks = list.visibleCells.filter { !find(Marker.Mark.self, in: $0).isEmpty }
            guard marks.count == 1, let path = list.indexPath(for: marks[0]) else { return nil }
            return [path.item, list.numberOfItems(inSection: 0)]
        }
        func settles(at wanted: [Int]) async throws -> Bool {
            for _ in 0..<60 where place() != wanted { try await Task.sleep(for: .milliseconds(50)) }
            return place() == wanted
        }
        #expect(try await settles(at: [top, Self.songs.count + 2 + top]))
        // “没有这首”够长，歌后面多一行“联网查找这句歌词”；“第 199 首”太短，没有
        try await search("第 199 首", in: window)
        #expect(try await settles(at: [2 + top, 3 + top]))
        try await search("没有这首", in: window)
        #expect(try await settles(at: [top, 2 + top + offers("没有这首")]))
        try await search("", in: window)
        #expect(try await settles(at: [top, Self.songs.count + 2 + top]))
    }

    @Observable
    final class Shelf {
        var songs: [Song]
        init(_ songs: [Song]) { self.songs = songs }
    }

    private struct ShelfPage: View {
        let shelf: Shelf
        var body: some View { TrackListPage(header: .init(title: "歌单"), content: .ready(shelf.songs), retry: {}) }
    }

    private static func named(_ title: String, by artist: String) -> Song {
        Song(platform: .netease, id: "\(title)-\(artist)", title: title, artist: artist, album: "", durationMs: 200_000, coverUrl: nil, artists: [], albumId: "1",
             partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
    }

    /// 打拼音、首字母，或者漏了字母都找得到。搜着的时候列表变了，结果也要跟着变。
    /// 没找到时也有一行提示，和找到一首一样多，所以每次都至少找两首
    @Test func aListIsSearchedByPinyinAndKeepsUpWithItsSongs() async throws {
        let shelf = Shelf([
            ("晴天", "周杰伦"), ("晴天", "某人"), ("夜曲", "周杰伦"), ("夜的第七章", "周杰伦"), ("夜航", "某人"), ("Quiet", "某人"), ("Quietly", "某人")
        ].map { Self.named($0, by: $1) })
        let (window, list) = try await show(ShelfPage(shelf: shelf))
        defer { close(window) }
        let top = if case .split = TrackListLayout(window.bounds.size, isPad: UIDevice.current.userInterfaceIdiom == .pad) { 0 } else { 1 }
        func settles(at songs: Int) async throws -> Bool {
            for _ in 0..<60 where list.numberOfItems(inSection: 0) != songs + top { try await Task.sleep(for: .milliseconds(50)) }
            return list.numberOfItems(inSection: 0) == songs + top
        }
        #expect(try await settles(at: 7))
        for (text, count) in [("qingtian", 2), ("zjl", 3), ("zjl ye", 2), ("ye", 3), ("quet", 2), ("", 7), ("zhoujielun", 3)] {
            try await search(text, in: window)
            #expect(try await settles(at: count + offers(text)), "\(text)")
        }
        shelf.songs.removeFirst()
        #expect(try await settles(at: 2 + offers("zhoujielun")))
        shelf.songs += [Self.named("彩虹", by: "周杰伦"), Self.named("稻香", by: "周杰伦")]
        #expect(try await settles(at: 4 + offers("zhoujielun")))
    }

    /// 搜的字够一句歌词时，结果后面有一行可以联网查找。没有网就没有这一行
    private func offers(_ text: String) -> Int {
        let isLong = text.reduce(0) { $0 + ($1 == " " ? 0 : $1.isASCII ? 1 : 2) } >= 8
        return isLong && !AppModel.shared.isOffline ? 1 : 0
    }

    /// 在线歌曲的信息只在本地歌单里一次补全；存在本机的文件在哪张列表里都能补
    @Test func onlyLocalPlaylistsOfferToCompleteOnlineSongs() {
        let file = Song(platform: .local, id: "a", title: "A", artist: "", album: "", durationMs: 1, coverUrl: nil, artists: [], albumId: nil,
                        partId: 0, relativePath: "a.mp3", subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
        let online = Array(Self.songs.prefix(2))
        #expect(CurableSongs(online, inPlaylist: false).isEmpty)
        #expect(CurableSongs(online + [file], inPlaylist: false).onlyKind == .files)
        let playlist = CurableSongs(online + [file], inPlaylist: true)
        #expect(playlist.online.count == 2 && playlist.files.count == 1)
    }

    /// 等结果时又多选了一首、或者已经重新选过，都不能替用户收起来
    @Test func selectingEndsOnlyWhenEverythingChosenIsDone() {
        let songs = Array(Self.songs.prefix(3)), keys = songs.map(\.key)
        #expect(songs.include(Set(keys)) && songs.include([keys[0]]))
        #expect(!Array(songs.prefix(2)).include(Set(keys)))
        #expect(!songs.include([]))
    }

    /// 最窄的手机上八个按钮排成两行，平板上还是一行
    @Test func manyButtonsBreakIntoTwoEvenRows() {
        #expect(BatchLayout.columns(5, width: 323) == 5 && BatchLayout.columns(6, width: 323) == 3)
        #expect(BatchLayout.columns(7, width: 323) == 4 && BatchLayout.columns(8, width: 488) == 8)
        func height(_ count: Int) -> CGFloat {
            let bar = BatchLayout { ForEach(0..<count, id: \.self) { _ in Color.clear.frame(height: 40) } }
            return UIHostingController(rootView: bar).sizeThatFits(in: CGSize(width: 323, height: 1_000)).height
        }
        #expect(height(5) == 40 && height(8) == 90)
    }

    /// 本机的歌要和音频文件同名，文件名里不能有的字符换掉
    @Test func anLrcFileIsNamedAfterItsSong() {
        func name(_ title: String, _ path: String? = nil) -> String {
            Song(platform: path == nil ? .netease : .local, id: "1", title: title, artist: "", album: "", durationMs: 1, coverUrl: nil, artists: [], albumId: nil,
                 partId: 0, relativePath: path, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil).lrcFileName
        }
        #expect(name("晴天") == "晴天.lrc" && name("别的名字", "专辑/01. 晴天.flac") == "01. 晴天.lrc")
        #expect(name("AC/DC: Live?") == "AC-DC- Live.lrc" && name("...") == "lyrics.lrc")
    }

    /// 字很大时时长写在第二行，放不了的歌也要看得到
    @Test func aLockedSongStillShowsItsLength() {
        let locked = Song(platform: .netease, id: "1", title: "歌", artist: "歌手", album: "专辑", durationMs: 200_000, coverUrl: nil, artists: [], albumId: "1",
                          partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: "没有版权")
        func width(showsDuration: Bool) -> CGFloat {
            let row = SongRow(song: locked, showsCover: false, showsDuration: showsDuration, isSelecting: true) {}.fixedSize()
                .environment(AppModel.shared).environment(Router.shared).environment(\.dynamicTypeSize, .accessibility1)
            return UIHostingController(rootView: row).sizeThatFits(in: CGSize(width: CGFloat.infinity, height: .infinity)).width
        }
        #expect(width(showsDuration: true) > width(showsDuration: false) + 20)
    }

    private func close(_ window: UIWindow) {
        window.isHidden = true
        window.rootViewController = nil
    }

    private func find<V: UIView>(_ type: V.Type, in view: UIView) -> [V] { ([view as? V].compactMap { $0 }) + view.subviews.flatMap { find(type, in: $0) } }

    /// 露在屏幕上的行里，有“更多”菜单的有几行
    private func menus(_ list: UICollectionView) -> Int { list.visibleCells.count { !find(UIButton.self, in: $0).isEmpty } }

    @Test(arguments: [false, true])
    func holdingARowOpensItsMenuOnlyWhenNotSelecting(isSelecting: Bool) async throws {
        let (window, list) = try await show(List { ForEach(Self.songs, id: \.key) { SongRow(song: $0, isSelecting: isSelecting) {} } }.listStyle(.plain))
        defer { close(window) }
        let path = IndexPath(item: 2, section: 0), cell = try #require(list.cellForItem(at: path))
        let menu = list.delegate?.collectionView?(list, contextMenuConfigurationForItemsAt: [path], point: CGPoint(x: cell.frame.midX, y: cell.frame.midY))
        #expect((menu != nil) == !isSelecting)
    }

    @Test func rowsPassedWhileScrollingGetTheirMenusOnceTheListRests() async throws {
        let (window, list) = try await show(TrackListPage(header: .init(title: "测试歌单", songCount: Self.songs.count), content: .ready(Self.songs), retry: {}))
        defer { close(window) }
        list.delegate?.scrollViewWillBeginDragging?(list)
        try await Task.sleep(for: .milliseconds(100))
        list.contentOffset.y += 4000
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(100))
        #expect(!list.visibleCells.isEmpty)
        #expect(menus(list) == 0)
        list.delegate?.scrollViewDidEndDragging?(list, willDecelerate: false)
        for _ in 0..<40 where menus(list) < list.visibleCells.count { try await Task.sleep(for: .milliseconds(50)) }
        #expect(menus(list) == list.visibleCells.count)
    }
}
