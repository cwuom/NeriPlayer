package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot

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
    fun restore(playerHost: LanPlayerHost = PlayerManagerLanHostPort) {
        playerHost.restoreQueueSession(queueSession)
        playerHost.updateRepeatModeSetting(repeatMode)
        playerHost.publishRepeatMode(repeatMode)
        if (playerHost.isPlayerInitialized()) {
            playerHost.syncLocalRepeatMode()
            playerHost.setLocalShuffleMode(queueSession.shuffleEnabled)
        }
        playerHost.bumpCurrentQueueDisplayRevision()
        playerHost.bindLocalPlaylistSource(localPlaylistSource)
        playerHost.restorePlaybackMedia(mediaUrl, mediaUrlResolvedAtMs, audioInfo)
        playerHost.setCurrentSongForPlayback(song)
        playerHost.publishRoomPosition(positionMs)
    }

    companion object {
        fun capture(playerHost: LanPlayerHost = PlayerManagerLanHostPort): LanGuestPlaybackSnapshot =
            LanGuestPlaybackSnapshot(
                queueSession = playerHost.captureQueueSession(),
                song = playerHost.currentSongFlow.value,
                positionMs = playerHost.playbackPositionFlow.value,
                mediaUrl = playerHost.currentMediaUrlFlow.value,
                mediaUrlResolvedAtMs = playerHost.mediaUrlResolvedAtMs,
                audioInfo = playerHost.currentPlaybackAudioInfoFlow.value,
                localPlaylistSource = playerHost.localPlaylistSource,
                repeatMode = playerHost.repeatModeSetting,
            )
    }
}
