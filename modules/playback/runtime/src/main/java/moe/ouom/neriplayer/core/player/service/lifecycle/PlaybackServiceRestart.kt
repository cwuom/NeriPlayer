@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.service.lifecycle

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog

internal class PlaybackServiceRestart(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val persistence: PlayerStatePersistence,
    private val port: PlaybackServiceRestartPort
) {
    internal fun suspendPlaybackForServiceRestart(reason: String) {
        if (!engine.isPlayerInitialized() || nowPlaying.currentSong.value == null) return
        val shouldResume = port.isTransportActiveWithoutInitialization()
        val reportedPositionMs = playbackStatus.positionMs.value.coerceAtLeast(0L)
        val positionMs = if (engine.player.currentMediaItem == null) reportedPositionMs
            else engine.player.currentPositionMsOr(reportedPositionMs)

        playbackAttempt.advanceRequestToken()
        playbackAttempt.cancelPlayJob()
        playbackStartupWatchdog.cancel(reason = "service_restart")
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        playbackVolume.cancelVolumeFade(resetToFull = true)
        runCatching {
            engine.player.playWhenReady = false
            engine.player.stop()
        }.onFailure { error ->
            NPLogger.w(
                "NERI-PlayerManager",
                "failed to suspend playback for service restart reason=$reason",
                error
            )
        }

        playbackStatus.publishPlaying(PlaybackStatusWriter.LIFECYCLE, false)
        nowPlaying.publishPlayWhenReady(false)
        playbackStatus.publishPosition(PlaybackStatusWriter.LIFECYCLE, positionMs)
        port.stopProgressUpdates()
        playbackResume.setRestored(positionMs, shouldResume)
        playbackResume.updateResumeRequested(shouldResume)
        persistence.scheduleStatePersist(
            positionMs = positionMs,
            shouldResumePlayback = shouldResume,
            debounceMs = 0L
        )
        NPLogger.i(
            "NERI-PlayerManager",
            "suspended playback for service restart reason=$reason positionMs=$positionMs resume=$shouldResume"
        )
    }
}

internal interface PlaybackServiceRestartPort {
    fun isTransportActiveWithoutInitialization(): Boolean
    fun stopProgressUpdates()
}
