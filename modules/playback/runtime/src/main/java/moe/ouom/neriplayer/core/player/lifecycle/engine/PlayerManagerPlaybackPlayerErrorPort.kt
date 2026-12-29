package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackPlayerErrorPort : PlaybackPlayerErrorPort {
    override fun handleTrackEndedIfNeeded(source: String) = PlayerManager.queueNavigation.handleTrackEndedIfNeededImpl(source)
    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)

    /** 出错后自己停下不是用户的操作，不能让大屏正在等待的点播作废 */
    override fun pause() = PlayerManager.pauseImpl()
}
