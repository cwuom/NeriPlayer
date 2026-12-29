import MediaPlayer
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct NowPlayingTests {
    private let scratch = Scratch()

    private func controller() -> PlayerController {
        let folder = scratch.folder
        return MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        ).player
    }

    /// 重读上次的列表时又点了别的歌、按了暂停，先前那一下“继续播放”就不算了
    @Test func aNewerChoiceWinsWhileTheLastQueueIsRead() async {
        let controller = controller(), player = PlayerModel(controller: controller)
        #expect(controller.hasUnreadSession)
        let old = Task { await player.recallQueue() }
        await Task.yield()
        player.play([Song(
            platform: .local, id: "1", title: "歌", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )])
        player.set(isPlaying: false)
        #expect(await !old.value)
        // 之后再来的命令照常
        #expect(await player.recallQueue())
        #expect(controller.current.song?.id == "1")
    }

    /// 只改歌名和歌手，封面、进度和播放状态都没变，锁屏也要跟着换
    @Test func editedTitleReachesTheLockScreen() throws {
        let controller = controller()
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
