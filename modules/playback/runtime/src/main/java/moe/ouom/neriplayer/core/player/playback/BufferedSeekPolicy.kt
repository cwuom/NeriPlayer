package moe.ouom.neriplayer.core.player.playback

import androidx.media3.common.Player

internal fun canSeekWithinBufferedMedia(
    targetPositionMs: Long,
    currentPositionMs: Long,
    bufferedPositionMs: Long,
    playbackState: Int,
    pendingLoadActive: Boolean,
    sameMedia: Boolean
): Boolean {
    if (pendingLoadActive || !sameMedia ||
        (playbackState != Player.STATE_READY && playbackState != Player.STATE_BUFFERING) ||
        currentPositionMs < 0 || bufferedPositionMs <= currentPositionMs ||
        targetPositionMs < currentPositionMs || targetPositionMs > bufferedPositionMs) return false
    return true
}
