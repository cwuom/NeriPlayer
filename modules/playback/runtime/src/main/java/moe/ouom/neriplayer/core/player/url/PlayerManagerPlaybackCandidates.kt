package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackProgressAdvanceBaseline

/** 当前曲目的候选播放地址及其恢复进度；看门狗只消费这里的配置 */
internal fun PlayerManager.configureActivePlaybackCandidates(
    result: SongUrlResult.Success,
    resumePositionMs: Long,
    commandSource: PlaybackCommandSource,
    resetRecoveryAttempts: Boolean = true
) {
    activePlaybackCandidates = result.playbackCandidates()
    activePlaybackUrlIndex = 0
    activePlaybackResumePositionMs = resumePositionMs.coerceAtLeast(0L)
    activePlaybackCommandSource = commandSource
    if (resetRecoveryAttempts) {
        startupStallRecoveryAttempts = 0
        resetPlaybackRuntimeWatchdog(reason = "playback_candidates_configured")
    }
    resetPlaybackProgressAdvanceBaseline(activePlaybackResumePositionMs)
}

internal fun PlayerManager.clearActivePlaybackCandidates() {
    activePlaybackCandidates = emptyList()
    activePlaybackUrlIndex = 0
    activePlaybackResumePositionMs = 0L
    activePlaybackCommandSource = PlaybackCommandSource.LOCAL
    startupStallRecoveryAttempts = 0
    resetPlaybackRuntimeWatchdog(reason = "playback_candidates_cleared")
    resetPlaybackProgressAdvanceBaseline(0L)
}

internal fun PlayerManager.currentPlaybackCandidate(): PlaybackUrlCandidate? {
    return activePlaybackCandidates.getOrNull(activePlaybackUrlIndex)
}
