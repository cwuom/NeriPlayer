package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

internal data class LanGuestPlaybackSnapshot(
    val queueSession: PlayerQueueSessionSnapshot,
    val song: SongItem?,
    val positionMs: Long,
    val mediaUrl: String?,
    val mediaUrlResolvedAtMs: Long,
    val audioInfo: PlaybackAudioInfo?,
    val localPlaylistSource: LocalPlaylistPlaybackSource?,
    val repeatMode: Int,
) {
    fun restore() = with(PlayerManager) {
        queueStore.restoreSession(queueSession.queue, queueSession.shuffleEnabled, queueSession.shuffleRestore)
        nowPlaying.updateRepeatModeSetting(repeatMode)
        nowPlaying.publishRepeatMode(repeatMode)
        if (isPlayerInitialized()) {
            syncExoRepeatMode()
            player.shuffleModeEnabled = queueSession.shuffleEnabled
        }
        bumpCurrentQueueDisplayRevision()
        nowPlaying.bindLocalPlaylistSource(localPlaylistSource)
        currentMedia.restore(mediaUrl, mediaUrlResolvedAtMs, audioInfo)
        setCurrentSongForPlayback(song)
        playbackStatus.publishPosition(PlaybackStatusWriter.LAN, positionMs)
    }

    companion object {
        fun capture(): LanGuestPlaybackSnapshot = with(PlayerManager) {
            LanGuestPlaybackSnapshot(
                queueSession = queueStore.sessionSnapshot(),
                song = currentSongFlow.value,
                positionMs = playbackPositionFlow.value,
                mediaUrl = currentMediaUrlFlow.value,
                mediaUrlResolvedAtMs = currentMedia.resolvedAtMs,
                audioInfo = currentPlaybackAudioInfoFlow.value,
                localPlaylistSource = nowPlaying.localPlaylistSource,
                repeatMode = repeatModeSetting,
            )
        }
    }
}
