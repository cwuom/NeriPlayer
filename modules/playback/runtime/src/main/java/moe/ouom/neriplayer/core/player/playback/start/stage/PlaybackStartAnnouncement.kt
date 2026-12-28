package moe.ouom.neriplayer.core.player.playback.start.stage

import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.PlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

/** 地址还没找到，界面、通知和存档就先换成这首歌 */
internal class PlaybackStartAnnouncement(
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val statePersistence: PlayerStatePersistence,
    private val lifecycle: PlaybackLifecyclePort,
    private val songPublication: PlaybackSongPublicationPort,
) {
    fun announce(song: SongItem, commandSource: PlaybackCommandSource, positionMs: Long, startPaused: Boolean) {
        playbackVolume.cancelPendingPauseRequest()
        val retainCurrentAudioInfo = commandSource == PlaybackCommandSource.REMOTE_SYNC &&
            nowPlaying.currentSong.value?.sameIdentityAs(song) == true
        songPublication.setCurrentSongForPlayback(song, syncLyricon = false)
        currentMedia.publishMediaUrl(null)
        if (!retainCurrentAudioInfo) currentMedia.publishAudioInfo(null)
        currentMedia.clearResolvedAt()
        playbackResume.updateResumeRequested(!startPaused)
        lifecycle.clearUsbExclusiveInterruptedPlaybackIntent("play_at_index")
        playbackResume.clearRestored()
        statePersistence.scheduleStatePersist(positionMs = positionMs, shouldResumePlayback = !startPaused)
        songPublication.bumpCurrentQueueDisplayRevision()
    }
}
