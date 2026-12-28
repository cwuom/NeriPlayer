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
