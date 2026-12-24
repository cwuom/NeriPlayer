import MediaPlayer
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct NowPlayingTests {
    private let scratch = Scratch()

    /// 只改歌名和歌手，封面、进度和播放状态都没变，锁屏也要跟着换
    @Test func editedTitleReachesTheLockScreen() throws {
        let folder = scratch.folder
        let controller = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        ).player
        let song = Song(
            platform: .local, id: "1", title: "旧名字", artist: "旧歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
        controller.play(songs: [song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        let center = NowPlayingCenter(controller: controller)
        func shown() -> [String?] {
            center.update(controller.current, artwork: nil, lyric: nil)
            let info = MPNowPlayingInfoCenter.default().nowPlayingInfo
            return [info?[MPMediaItemPropertyTitle] as? String, info?[MPMediaItemPropertyArtist] as? String]
        }
        #expect(shown() == ["旧名字", "旧歌手"])
        controller.updateSong(song: Song(
            platform: .local, id: "1", title: "新名字", artist: "新歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        ))
        #expect(shown() == ["新名字", "新歌手"])
    }
}
