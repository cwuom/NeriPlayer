import MediaPlayer
import NeriCore
import UIKit

/// 应用外面的收藏键：问它亮不亮，按下去交给它存
struct OutsideHeart {
    let isLit: (Song) -> Bool
    let set: (Song, Bool) -> Void
}

/// 锁屏、控制中心、灵动岛和耳机按键
final class NowPlayingCenter {
    private let controller: PlayerController
    /// 整首歌都比，歌名和歌手也可能被用户改掉
    private var shownSong: Song?
    private var shownArtwork: UIImage?
    private var shownPlaying: Bool?
    private var shownDuration: Int64 = -1
    private var shownRate: Float = 0
    private var shownSeeks: Int32 = -1
    private var shownLyric: String?
    private var shownOwn: ModShownText?
    /// 模组写的字，只对它说的那首歌有效，比歌词优先
    var own: ModShownText?
    var heart: OutsideHeart? { didSet { refreshHeart() } }

    init(controller: PlayerController) {
        self.controller = controller
        registerCommands()
    }

    func update(_ state: PlayerState, artwork: UIImage?, lyric: String?) {
        guard let song = state.queue.current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            MPNowPlayingInfoCenter.default().playbackState = .stopped
            shownSong = nil
            refreshHeart()
            return
        }
        let playing = state.status == .playing
        guard shownSong != song || shownArtwork !== artwork || shownPlaying != playing
            || shownDuration != state.durationMs || shownRate != state.rate || shownSeeks != state.seeks || shownLyric != lyric || shownOwn != own
        else { return }
        shownOwn = own
        let own = own?.songKey == song.key ? own : nil
        if shownSong != song {
            shownSong = song
            refreshHeart()
        }
        MPRemoteCommandCenter.shared().changePlaybackPositionCommand.isEnabled = !song.isStation
        shownArtwork = artwork
        shownPlaying = playing
        shownDuration = state.durationMs
        shownRate = state.rate
        shownSeeks = state.seeks
        shownLyric = lyric
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: own?.title ?? lyric ?? song.title,
            MPMediaItemPropertyArtist: own?.subtitle ?? (lyric == nil ? song.artist : [song.title, song.artist].filter { !$0.isEmpty }.joined(separator: " - ")),
            MPMediaItemPropertyAlbumTitle: song.album,
            MPMediaItemPropertyPlaybackDuration: Double(state.durationMs) / 1000,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(controller.positionMs()) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? Double(state.rate) : 0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: Double(state.rate),
            MPNowPlayingInfoPropertyPlaybackQueueIndex: Int(state.queue.index),
            MPNowPlayingInfoPropertyPlaybackQueueCount: state.queue.songs.count
        ]
        if song.isStation {
            info[MPNowPlayingInfoPropertyIsLiveStream] = true
            info[MPMediaItemPropertyPlaybackDuration] = nil
        }
        if let artwork { info[MPMediaItemPropertyArtwork] = Self.artwork(artwork) }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        // 真机按音频会话判断是否在放，模拟器和 Mac 上要自己说
        MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
    }

    /// 换了歌，或者红心变了。只动这一个键，播放信息不重写，锁屏上的进度才不会跟着跳
    func refreshHeart() {
        let command = MPRemoteCommandCenter.shared().likeCommand
        guard let heart, let song = shownSong, !song.isBorrowed else {
            command.isEnabled = false
            command.isActive = false
            return
        }
        let isLit = heart.isLit(song)
        command.isEnabled = true
        command.isActive = isLit
        command.localizedTitle = isLit ? String(localized: "取消喜欢") : String(localized: "喜欢")
    }

    /// 按的是上面显示的那首，正好换了歌也不会收藏错。`isNegative` 是系统说明了要取消，没说就按现在的反过来
    func heartPressed(isNegative: Bool) -> MPRemoteCommandHandlerStatus {
        guard let heart, let song = shownSong, !song.isBorrowed else { return .noActionableNowPlayingItem }
        let isLit = heart.isLit(song), wanted = !isNegative && !isLit
        if wanted != isLit { heart.set(song, wanted) }
        return .success
    }

    /// 在锁屏上拖动后立刻写回去，否则进度会先弹回原处
    private func refreshPosition(_ ms: Int64, playing: Bool, rate: Float) {
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo?[MPNowPlayingInfoPropertyElapsedPlaybackTime] = Double(ms) / 1000
        center.nowPlayingInfo?[MPNowPlayingInfoPropertyPlaybackRate] = playing ? Double(rate) : 0
    }

    /// 系统会在自己的线程上要图，闭包不能带主线程隔离
    private nonisolated static func artwork(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }

    private func registerCommands() {
        let commands = MPRemoteCommandCenter.shared()
        on(commands.playCommand) { $0.resume() }
        on(commands.pauseCommand) { $0.pause() }
        on(commands.togglePlayPauseCommand) { $0.togglePlay() }
        on(commands.nextTrackCommand) { $0.next() }
        on(commands.previousTrackCommand) { $0.previous() }
        commands.changePlaybackPositionCommand.addTarget { @Sendable [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let target = Int64(event.positionTime * 1000)
            return onMain {
                guard let self, self.controller.current.song != nil else { return .noActionableNowPlayingItem }
                let canSeek = self.controller.canSeek
                self.controller.seekTo(positionMs: target)
                // 房主不让控制时没有动，锁屏上的进度要退回去
                self.refreshPosition(canSeek ? target : self.controller.positionMs(), playing: self.controller.current.status == .playing, rate: self.controller.current.rate)
                return canSeek ? .success : .commandFailed
            }
        }
        // 系统把它画成上一首左边的一颗星，收藏了就是实心的
        commands.likeCommand.addTarget { @Sendable [weak self] event in
            let isNegative = (event as? MPFeedbackCommandEvent)?.isNegative ?? false
            return onMain { self?.heartPressed(isNegative: isNegative) ?? .commandFailed }
        }
        refreshHeart()
        commands.skipForwardCommand.isEnabled = false
        commands.skipBackwardCommand.isEnabled = false
    }

    private func on(_ command: MPRemoteCommand, _ action: @escaping @MainActor (PlayerController) -> Void) {
        command.addTarget { @Sendable [weak self] _ in
            onMain {
                guard let self, self.controller.current.song != nil else { return .noActionableNowPlayingItem }
                action(self.controller)
                return .success
            }
        }
    }
}

/// 锁屏、耳机和车机的按键不保证从主线程过来，系统又要当场拿到结果
private nonisolated func onMain(_ work: @MainActor () -> MPRemoteCommandHandlerStatus) -> MPRemoteCommandHandlerStatus {
    Thread.isMainThread ? MainActor.assumeIsolated(work) : DispatchQueue.main.sync { MainActor.assumeIsolated(work) }
}
