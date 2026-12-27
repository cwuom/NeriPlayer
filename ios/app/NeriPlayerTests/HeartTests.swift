import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct HeartTests {
    private let scratch = Scratch()

    private func song(_ id: String, artist: String, album: String) -> Song {
        Song(
            platform: .netease, id: id, title: "歌 \(id)", artist: artist, album: album, durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    /// 界面靠收到的名单决定亮不亮，单集和普通歌曲都要点得亮、灭得掉
    @Test func tappedHeartsReachTheApp() async throws {
        let folder = scratch.folder
        let core = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
        var hearts: Hearts?
        let watching = core.observeFavorites { shown in MainActor.assumeIsolated { hearts = shown } }
        defer { watching.cancel() }
        func waitFor(_ song: Song, isLit: Bool) async throws -> Bool {
            for _ in 0..<200 where hearts?.contains(song: song) != isLit { try await Task.sleep(for: .milliseconds(20)) }
            return hearts?.contains(song: song) == isLit
        }
        for song in [song("1", artist: "歌手", album: "专辑"), song("2", artist: "夜航电台", album: "夜航电台")] {
            try await core.setFavorite(song: song, favorite: true)
            #expect(try await waitFor(song, isLit: true))
            #expect(try await core.localFavoriteKeys().contains(song.key))
            try await core.setFavorite(song: song, favorite: false)
            #expect(try await waitFor(song, isLit: false))
        }
    }
}
