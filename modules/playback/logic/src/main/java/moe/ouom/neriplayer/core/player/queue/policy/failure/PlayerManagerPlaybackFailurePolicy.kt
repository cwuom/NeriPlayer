package moe.ouom.neriplayer.core.player.queue.policy.failure

import moe.ouom.neriplayer.data.model.playback.queue.PlaybackFailureAdvanceAction
import moe.ouom.neriplayer.core.player.queue.policy.NoQueueSkips
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueRepeatMode
import moe.ouom.neriplayer.core.player.queue.policy.QueueSkips

fun resolvePlaybackFailureAdvanceAction(
    currentIndex: Int,
    playlistSize: Int,
    repeatMode: Int,
    skips: QueueSkips = NoQueueSkips
): PlaybackFailureAdvanceAction {
    if (playlistSize <= 0 || currentIndex !in 0 until playlistSize) {
        return PlaybackFailureAdvanceAction.STOP
    }

    // 前面也没有别的歌可播时不绕回来，免得对着放不出来的这一首反复重试
    val canWrap = repeatMode == QueueRepeatMode.ALL && (0 until currentIndex).any { !skips(it) }
    return when {
        !PlayerQueueNavigationOwner.isLastToPlay(playlistSize, currentIndex, skips) -> PlaybackFailureAdvanceAction.NEXT
        canWrap -> PlaybackFailureAdvanceAction.WRAP
        else -> PlaybackFailureAdvanceAction.STOP
    }
}
