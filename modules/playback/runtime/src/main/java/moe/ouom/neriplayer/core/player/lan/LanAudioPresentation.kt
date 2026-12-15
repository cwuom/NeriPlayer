package moe.ouom.neriplayer.core.player.lan

import androidx.media3.common.Player
import moe.ouom.neriplayer.lanltw.audio.LanAudioState
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

/** Publish room playback state through the flows consumed by UI and the media service */
internal class LanAudioPresentation(
    private val setLyriconPlaying: (Boolean) -> Unit = LyriconManager::setPlaybackState,
    private val updateLyriconProgress: (Long, Long, Float) -> Unit = LyriconManager::updatePlaybackProgress,
    private val playerHost: LanPlayerHost = PlayerManagerLanHostPort,
) {
    private var lastPlaying: Boolean? = null
    fun update(
        state: LanAudioState,
        playbackState: Int = if (state.durationSeconds > 0) Player.STATE_READY else Player.STATE_BUFFERING,
        playbackRequested: Boolean = state.playing,
    ) {
        if (!LanPlaybackBinding.externalAudio) return
        playerHost.stopProgressUpdates()
        val positionMs = (state.positionSeconds * 1000).toLong()
        val positionChanged = playerHost.playbackPositionFlow.value != positionMs
        playerHost.publishRoomPosition(positionMs)
        playerHost.publishRoomPlaying(state.playing)
        playerHost.publishPlaybackControlPlaying(playbackRequested)
        playerHost.publishPlayWhenReady(playbackRequested)
        if (state.durationSeconds > 0) playerHost.setPlaybackDuration((state.durationSeconds * 1000).toLong())
        playerHost.publishPlayerPlaybackState(playbackState)
        val playingChanged = lastPlaying != state.playing
        if ((lastPlaying ?: false) != state.playing) {
            playerHost.syncPlaybackStatsPlayingState(state.playing, reason = "lan_media3")
        }
        lastPlaying = state.playing
        if (playerHost.lyriconEnabled) {
            if (positionChanged || playingChanged) updateLyriconProgress(positionMs, playerHost.playbackDurationFlow.value, 1f)
            if (playingChanged) setLyriconPlaying(state.playing)
        }
        if (positionChanged) playerHost.updateExternalLyricLine(positionMs)
        if (state.playing) playerHost.reportRoomPlaybackProgress(positionMs)
    }

    fun end() {
        lastPlaying = null
        if (playerHost.lyriconEnabled) {
            setLyriconPlaying(false)
            updateLyriconProgress(playerHost.playbackPositionFlow.value, playerHost.playbackDurationFlow.value, 1f)
        }
    }
}
