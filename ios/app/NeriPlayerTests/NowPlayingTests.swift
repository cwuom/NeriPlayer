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
        let old = Task { await player.recallQueue {} }
        await Task.yield()
        player.play([Song(
            platform: .local, id: "1", title: "歌", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )])
        player.set(isPlaying: false)
        #expect(await !old.value)
        // 之后再来的命令照常
        #expect(await player.recallQueue {})
        #expect(controller.current.song?.id == "1")
    }

    /// 从小组件冷启动，还没启动完就在锁屏上按了暂停、拔了耳机，那一下“继续播放”就不算了
    @Test func whatHappensDuringLaunchCallsOffTheCommand() async {
        let controller = controller(), player = PlayerModel(controller: controller)
        controller.append(songs: ["1", "2", "3"].map(song))
        for change in [{ player.set(isPlaying: false) }, { controller.onOutputDisconnected() }, { controller.onInterrupted() }] {
            #expect(await !player.recallQueue(after: change))
        }
        // 启动时连按两下“下一首”，两下都要算
        let launch = Task { try? await Task.sleep(for: .milliseconds(50)) }
        var skips = 0
        let presses = (0..<2).map { _ in
            Task {
                guard await player.recallQueue(after: { await launch.value }) else { return }
                player.obey(player.next)
                skips += 1
            }
        }
        for press in presses { await press.value }
        #expect(skips == 2 && controller.current.song?.id == "3")
    }

    /// 先按播放再按暂停，播放那一下等得久也要先做完，不然停下以后又会响起来
    @Test func commandsFromOutsideAreCarriedOutInTheirOrder() async {
        let player = PlayerModel(controller: controller())
        var order: [Int] = []
        let slow = Task {
            _ = await player.recallQueue { try? await Task.sleep(for: .milliseconds(80)) }
            order.append(1)
        }
        await Task.yield()
        let quick = Task {
            _ = await player.recallQueue {}
            order.append(2)
        }
        await slow.value
        await quick.value
        #expect(order == [1, 2])
    }

    private func song(_ id: String) -> Song {
        Song(
            platform: .local, id: id, title: "歌 \(id)", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    /// 灵动岛和锁屏上的星：亮不亮跟着正在放的那首，在别处点了红心也要变，收藏不了的歌没有它
    @Test func theStarFollowsTheSongAndItsHeart() {
        let controller = controller(), center = NowPlayingCenter(controller: controller), star = MPRemoteCommandCenter.shared().likeCommand
        var lit: Set<String> = ["2"]
        func show(_ song: Song) {
            controller.play(songs: [song], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
            center.update(controller.current, artwork: nil, lyric: nil)
        }
        #expect(!star.isEnabled, "还没有歌")
        show(song("1"))
        #expect(!star.isEnabled, "还不知道收藏了哪些")
        center.heart = OutsideHeart { lit.contains($0.id) } set: { _, _ in }
        #expect(star.isEnabled && !star.isActive)
        let position = MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Double
        lit.insert("1")
        center.refreshHeart()
        #expect(star.isActive)
        #expect(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Double == position)
        show(song("3"))
        #expect(star.isEnabled && !star.isActive)
        show(song("2"))
        #expect(star.isEnabled && star.isActive)
        // 房间里别人设备上的歌收藏不了
        let borrowed = song("lan-session:2")
        lit.insert(borrowed.id)
        show(borrowed)
        #expect(borrowed.isBorrowed && !star.isEnabled && !star.isActive)
    }

    /// 按一下收藏，再按一下取消。系统说了要取消的，本来就没收藏时什么都不做
    @Test func pressingTheStarTogglesTheSongOnScreen() {
        let controller = controller(), center = NowPlayingCenter(controller: controller)
        var lit: Set<String> = [], presses: [String] = []
        center.heart = OutsideHeart { lit.contains($0.id) } set: { song, wanted in
            presses.append("\(song.id) \(wanted)")
            if wanted { lit.insert(song.id) } else { lit.remove(song.id) }
        }
        #expect(center.heartPressed(isNegative: false) == .noActionableNowPlayingItem)
        controller.play(songs: [song("1"), song("2")], startIndex: 0, shuffle: false, playlistId: 0, source: nil, positionMs: 0)
        center.update(controller.current, artwork: nil, lyric: nil)
        #expect(center.heartPressed(isNegative: false) == .success)
        #expect(center.heartPressed(isNegative: false) == .success)
        #expect(presses == ["1 true", "1 false"])
        #expect(center.heartPressed(isNegative: true) == .success)
        #expect(presses.count == 2)
        lit = ["1"]
        #expect(center.heartPressed(isNegative: true) == .success)
        #expect(presses.last == "1 false")
        // 已经切到下一首，锁屏上还没换过来
        controller.next()
        #expect(center.heartPressed(isNegative: false) == .success)
        #expect(presses.last == "1 true")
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
