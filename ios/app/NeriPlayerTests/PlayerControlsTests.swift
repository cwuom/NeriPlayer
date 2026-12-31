import CoreGraphics
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct PlayerControlsTests {
    private let scratch = Scratch()

    private func song(_ id: Int, title: String? = nil) -> Song {
        Song(
            platform: .local, id: "\(id)", title: title ?? "歌 \(id)", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    /// 斜着划只看偏得多的那个方向：往上划歪了一点不能切歌，左右划歪了一点也不能打开播放页
    @Test(arguments: [
        (CGSize(width: -60, height: 5), CGSize(width: -160, height: 10), MiniSwipe.next),
        (CGSize(width: 60, height: -40), CGSize(width: 160, height: -120), .previous),
        (CGSize(width: 10, height: -40), CGSize(width: 30, height: -120), .open),
        (CGSize(width: -50, height: -60), CGSize(width: -150, height: -180), .open),
        (CGSize(width: -50, height: 60), CGSize(width: -150, height: 180), nil),
        (CGSize(width: -30, height: 5), CGSize(width: -40, height: 5), nil),
        (CGSize(width: 2, height: -20), CGSize(width: 3, height: -25), nil)
    ])
    func aSwipeOnTheMiniPlayerFollowsItsMainDirection(move: CGSize, heading: CGSize, expected: MiniSwipe?) {
        #expect(MiniSwipe(move, heading: heading) == expected)
    }

    @Test func theQueueKeepsUpWithThePlayer() async throws {
        let folder = scratch.folder
        let core = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
        let player = PlayerModel(controller: core.player)
        /// 核心的状态过一会儿才传到界面
        func shows(_ rows: [String], playing index: Int) async throws -> Bool {
            func isThere() -> Bool { player.queueRows.map { "\($0.index) \($0.id) \($0.song.title)" } == rows && player.queue.map(\.title) == player.queueRows.map(\.song.title) && player.queueIndex == index }
            for _ in 0..<200 where !isThere() { try await Task.sleep(for: .milliseconds(20)) }
            return isThere()
        }
        core.player.play(songs: [song(1), song(2), song(3)], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        #expect(try await shows(["0 local:1 歌 1", "1 local:2 歌 2", "2 local:3 歌 3"], playing: 0))
        core.player.next()
        #expect(try await shows(["0 local:1 歌 1", "1 local:2 歌 2", "2 local:3 歌 3"], playing: 1))
        #expect(player.upcoming(4).map(\.id) == ["3"])
        core.player.updateSong(song: song(3, title: "新名字"))
        #expect(try await shows(["0 local:1 歌 1", "1 local:2 歌 2", "2 local:3 新名字"], playing: 1))
        core.player.moveItem(from: 2, to: 0)
        #expect(try await shows(["0 local:3 新名字", "1 local:1 歌 1", "2 local:2 歌 2"], playing: 2))
        core.player.removeItems(keys: ["local:1"])
        #expect(try await shows(["0 local:3 新名字", "1 local:2 歌 2"], playing: 1))
        core.player.play(songs: [song(3, title: "新名字"), song(2)], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        #expect(try await shows(["0 local:3 新名字", "1 local:2 歌 2"], playing: 0))
        core.player.clear()
        #expect(try await shows([], playing: -1))
        #expect(!player.hasSong)
    }
}
