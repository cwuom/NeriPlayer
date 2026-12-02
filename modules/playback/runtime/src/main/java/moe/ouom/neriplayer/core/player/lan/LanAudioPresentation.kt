package moe.ouom.neriplayer.core.player.lan

import androidx.media3.common.Player
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lyrics.updateExternalBluetoothLyricLine
import moe.ouom.neriplayer.lanltw.audio.LanAudioState
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

/** Publish room playback state through the flows consumed by UI and the media service */
internal class LanAudioPresentation(
    private val setLyriconPlaying: (Boolean) -> Unit = LyriconManager::setPlaybackState,
    private val updateLyriconProgress: (Long, Long, Float) -> Unit = LyriconManager::updatePlaybackProgress,
) {
    private var lastPlaying: Boolean? = null
    fun update(
        state: LanAudioState,
        playbackState: Int = if (state.durationSeconds > 0) Player.STATE_READY else Player.STATE_BUFFERING,
        playbackRequested: Boolean = state.playing,
    ) {
        if (!LanPlaybackBinding.externalAudio) return
        val player = PlayerManager
        player.stopProgressUpdates()
        val positionMs = (state.positionSeconds * 1000).toLong()
        val positionChanged = player.playbackPositionFlow.value != positionMs
        player.playbackStatus.publishPosition(PlaybackStatusWriter.LAN, positionMs)
        player.playbackStatus.publishPlaying(PlaybackStatusWriter.LAN, state.playing)
        player.nowPlaying.publishPlaybackControlPlaying(playbackRequested)
        player.nowPlaying.publishPlayWhenReady(playbackRequested)
        if (state.durationSeconds > 0) player.playbackProgressOwner.setDuration((state.durationSeconds * 1000).toLong())
        player.nowPlaying.publishPlayerPlaybackState(playbackState)
        val playingChanged = lastPlaying != state.playing
        if ((lastPlaying ?: false) != state.playing) {
            player.syncPlaybackStatsPlayingState(state.playing, reason = "lan_media3")
        }
        lastPlaying = state.playing
        if (player.playerPreferences.lyricOutput.lyriconEnabled) {
            if (positionChanged || playingChanged) updateLyriconProgress(positionMs, player.playbackDurationFlow.value, 1f)
            if (playingChanged) setLyriconPlaying(state.playing)
        }
        if (positionChanged) player.updateExternalBluetoothLyricLine(positionMs)
        if (state.playing) player.playbackStatsOwner.onProgress(positionMs, writesEnabled = true)
    }

    fun end() {
        lastPlaying = null
        if (PlayerManager.playerPreferences.lyricOutput.lyriconEnabled) {
            setLyriconPlaying(false)
            updateLyriconProgress(PlayerManager.playbackPositionFlow.value, PlayerManager.playbackDurationFlow.value, 1f)
        }
    }
}
