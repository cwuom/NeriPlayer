import NeriCore
import SwiftUI
import Testing
import UIKit
@testable import NeriPlayer

/// 输入一句歌词找歌：列表里多出来的那几行、写出来的那一句，以及从媒体库过去时滑到哪里
@MainActor
@Suite(.serialized)
struct LyricSearchTests {
    private static func song(_ id: String, _ title: String, by artist: String = "某人") -> Song {
        Song(platform: .netease, id: "lyric-test-\(id)", title: title, artist: artist, album: "", durationMs: 200_000, coverUrl: nil, artists: [], albumId: nil,
             partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil)
    }

    private static let songs = (0..<300).map { song("\($0)", "第 \($0) 首") }

    private static func finding(_ song: Song, line: String = "", start: Int32 = 0, length: Int32 = 0, spots: [LyricSpot] = []) -> LyricFinding {
        LyricFinding(song: song, line: line, matchStart: start, matchLength: length, isSameSong: true, spots: spots)
    }

    private struct Page: View {
        let songs: [Song]

        var body: some View {
            NavigationStack { TrackListPage(header: .init(title: "歌单"), content: .ready(songs), retry: {}) }
                .environment(AppModel.shared)
                .environment(Router.shared)
        }
    }

    private func show(_ songs: [Song]) async throws -> (window: UIWindow, list: UICollectionView) {
        let window = UIWindow(windowScene: try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first))
        window.rootViewController = UIHostingController(rootView: Page(songs: songs))
        window.isHidden = false
        for _ in 0..<100 where find(in: window)?.visibleCells.isEmpty != false { try await Task.sleep(for: .milliseconds(50)) }
        return (window, try #require(find(in: window)))
    }

    private func find(in view: UIView) -> UICollectionView? { view as? UICollectionView ?? view.subviews.lazy.compactMap { find(in: $0) }.first }

    private func close(_ window: UIWindow) {
        window.isHidden = true
        window.rootViewController = nil
    }

    private func wait(for finder: LyricFinder, until isDone: (LyricFindings) -> Bool) async throws -> LyricFindings {
        for _ in 0..<200 where !isDone(finder.findings) { try await Task.sleep(for: .milliseconds(50)) }
        return finder.findings
    }

    @Test func aLineFindsItsSongInTheList() async throws {
        let app = AppModel.shared, boat = Self.songs[150]
        _ = try await app.core.lyrics.save(song: boat, texts: LyricTexts(lyric: "[00:01.00]纸船漂过清晨的河\n[00:05.00]Paper boats"), opened: nil)
        let finder = LyricFinder(), version = UUID()
        finder.find("漂过清晨", in: Self.songs, version: version, isComplete: true, app: app, hasOthers: true)
        let found = try await wait(for: finder) { $0.words == "漂过清晨" && $0.stage != .reading }
        #expect(found.songs.map(\.song.key) == [boat.key])
        #expect(found.songs.first?.line == "纸船漂过清晨的河")
        #expect(!finder.hasNothing(for: "漂过清晨"))

        finder.find("没有", in: Self.songs, version: version, isComplete: true, app: app, hasOthers: false)
        #expect(!finder.hasNothing(for: "没有"), "还没轮到它时不能说没有")
        _ = try await wait(for: finder) { $0.words == "没有" && $0.stage == .done }
        #expect(finder.hasNothing(for: "没有"))
        finder.clear()
        #expect(finder.findings.words.isEmpty && finder.findings.songs.isEmpty)
        try await app.core.lyrics.reset(song: boat)
    }

    /// 搜着的时候改了歌词，列着的结果马上跟着变，不用清空了再搜
    @Test func editingLyricsUpdatesTheResultsOnThePage() async throws {
        let lyrics = AppModel.shared.core.lyrics, edited = Array(Self.songs[20..<22])
        for song in edited { _ = try await lyrics.save(song: song, texts: LyricTexts(lyric: "[00:01.00]山那边有一盏灯"), opened: nil) }
        let (window, list) = try await show(Self.songs)
        defer { close(window) }
        let top = list.numberOfItems(inSection: 0) - Self.songs.count
        func settles(at songs: Int) async throws -> Bool {
            for _ in 0..<100 where list.numberOfItems(inSection: 0) != songs + top { try await Task.sleep(for: .milliseconds(50)) }
            return list.numberOfItems(inSection: 0) == songs + top
        }
        // 三个字不会去联网
        try await window.search("一盏灯")
        #expect(try await settles(at: 2))
        try await lyrics.reset(song: edited[0])
        #expect(try await settles(at: 1))
        try await lyrics.reset(song: edited[1])
    }

    /// 歌单都空着时，下载的、听过的歌也能按歌词找到，所以搜索框一直都在
    @Test func anEmptyLibraryStillHasItsSearchField() async throws {
        let window = UIWindow(windowScene: try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first))
        window.rootViewController = UIHostingController(rootView: NavigationStack { ScrollView { LocalShelf() } }.environment(AppModel.shared).environment(Router.shared))
        window.isHidden = false
        defer { close(window) }
        func field(in view: UIView) -> UITextField? { view as? UITextField ?? view.subviews.lazy.compactMap { field(in: $0) }.first }
        for _ in 0..<60 where field(in: window) == nil { try await Task.sleep(for: .milliseconds(50)) }
        #expect(field(in: window) != nil)
    }

    /// 最后一页没有新歌时列表没变，也要告诉核心已经载入完了，同一句话才会接着往下找
    @Test func reachingTheEndSearchesAgain() async throws {
        let app = AppModel.shared, finder = LyricFinder(), version = UUID()
        // 两个字不会去联网
        func find(isComplete: Bool) { finder.find("孤帆", in: Self.songs, version: version, isComplete: isComplete, app: app, hasOthers: false) }
        find(isComplete: false)
        #expect(try await wait(for: finder) { $0.words == "孤帆" && $0.stage == .done }.stage == .done)
        find(isComplete: true)
        #expect(try await wait(for: finder) { $0.stage == .reading }.stage == .reading)
        #expect(try await wait(for: finder) { $0.stage == .done }.stage == .done)
        finder.clear()
    }

    /// 前面有表情和少见的汉字时，标出来的位置也不能错
    @Test func theMatchIsMarkedInsideTheLine() {
        func marked(_ finding: LyricFinding) -> String {
            let text = finding.marked(.red)
            return text.runs.filter { $0.foregroundColor != nil }.map { String(text[$0.range].characters) }.joined()
        }
        let line = "👨‍👩‍👧 𠮷野的清晨", start = Int32(("👨‍👩‍👧 𠮷野的" as NSString).length)
        #expect(marked(Self.finding(Self.songs[0], line: line, start: start, length: 2)) == "清晨")
        #expect(String(Self.finding(Self.songs[0], line: line, start: start, length: 2).marked(.red).characters) == line)
        #expect(marked(Self.finding(Self.songs[0], line: "短", start: 3, length: 9)).isEmpty)
    }

    /// 从媒体库过来，打开就停在那首歌上，只滑这一次。歌单里放的是别的版本时按歌名和歌手认
    @Test(arguments: [false, true])
    func openingAPlaceScrollsToTheSong(isAnotherVersion: Bool) async throws {
        let wanted = isAnotherVersion ? Self.song("elsewhere", "第 200 首") : Self.songs[200]
        Router.shared.locating = Self.finding(wanted, line: "清晨的河")
        defer { Router.shared.locating = nil }
        let (window, list) = try await show(Self.songs)
        defer { close(window) }
        let top = list.numberOfItems(inSection: 0) - Self.songs.count
        func isSeen() -> Bool { list.indexPathsForVisibleItems.contains { $0.item == 200 + top } }
        for _ in 0..<60 where !isSeen() { try await Task.sleep(for: .milliseconds(50)) }
        #expect(isSeen())
        #expect(Router.shared.locating == nil, "下次打开别的歌单不能再滑")
    }

    @Test func everyPlaceOpensItsOwnPage() {
        let router = Router(), finding = Self.finding(Self.songs[0])
        let saved = CollectionRef.make(platform: .netease, kind: .playlist, id: "9", title: "收藏的", coverUrl: nil)
        func spot(_ kind: LyricSpotKind, id: Int64 = 0, _ ref: CollectionRef? = nil) -> LyricSpot { LyricSpot(kind: kind, name: "睡前", playlistId: id, collection: ref) }
        for spot in [spot(.playlist, id: 7), spot(.playlist, id: LocalPlaylist.filesId), spot(.collection, saved), spot(.downloads), spot(.history)] {
            router.open(spot, locating: finding)
            #expect(router.locating == finding)
        }
        #expect(router.homePath == [.playlist(id: 7, name: "睡前"), .localSongs, .collection(saved), .downloads, .history])
    }

    /// 没有话要说时不留空行
    @Test func theStatusRowOnlyShowsWhenItHasSomethingToSay() {
        func isShown(_ stage: LyricStage, title: String? = nil, noMore: Bool = false, hasOthers: Bool = true) -> Bool {
            LyricSearchStatus.isShown(LyricFindings(words: "", stage: stage, songs: [], elsewhereTitle: title, elsewhereArtist: "", foundNoMore: noMore), hasOthers: hasOthers)
        }
        #expect(!isShown(.idle) && !isShown(.done))
        #expect(isShown(.reading) && isShown(.offering) && isShown(.asking) && isShown(.failed))
        #expect(isShown(.done, title: "远方的列车") && isShown(.done, noMore: true))
        // 页面上什么都没有时只留“未找到”那一句
        #expect(!isShown(.done, noMore: true, hasOthers: false) && isShown(.done, title: "远方的列车", hasOthers: false))
    }
}
