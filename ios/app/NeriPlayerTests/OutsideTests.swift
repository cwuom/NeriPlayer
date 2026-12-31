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
}
