package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerServerPlaybackRecoveryPort : ServerPlaybackRecoveryPort {
    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)
}
