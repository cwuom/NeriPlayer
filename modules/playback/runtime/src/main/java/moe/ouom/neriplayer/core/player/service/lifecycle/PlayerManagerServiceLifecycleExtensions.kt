package moe.ouom.neriplayer.core.player.service.lifecycle

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.persistence.scheduleStatePersist
import moe.ouom.neriplayer.core.player.watchdog.cancelPlaybackStartupWatchdog
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.playback.advancePlaybackRequestToken

internal fun PlayerManager.suspendPlaybackForServiceRestart(reason: String) {
    if (!isPlayerInitialized() || currentSongFlow.value == null) return
    val shouldResume = isTransportActiveWithoutInitialization()
    val reportedPositionMs = playbackPositionFlow.value.coerceAtLeast(0L)
    val positionMs = if (player.currentMediaItem == null) reportedPositionMs
        else player.currentPositionMsOr(reportedPositionMs)

    advancePlaybackRequestToken()
    playJob?.cancel()
    playJob = null
    cancelPlaybackStartupWatchdog(reason = "service_restart")
    cancelPendingPauseRequest(resetVolumeToFull = true)
    cancelVolumeFade(resetToFull = true)
    runCatching {
        player.playWhenReady = false
        player.stop()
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
    stopProgressUpdates()
    playbackResume.setRestored(positionMs, shouldResume)
    playbackResume.updateResumeRequested(shouldResume)
    scheduleStatePersist(
        positionMs = positionMs,
        shouldResumePlayback = shouldResume,
        debounceMs = 0L
    )
    NPLogger.i(
        "NERI-PlayerManager",
        "suspended playback for service restart reason=$reason positionMs=$positionMs resume=$shouldResume"
    )
}
