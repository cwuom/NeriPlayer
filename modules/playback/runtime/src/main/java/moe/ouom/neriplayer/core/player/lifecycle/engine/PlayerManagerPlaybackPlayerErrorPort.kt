package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackPlayerErrorPort : PlaybackPlayerErrorPort {
    override fun handleTrackEndedIfNeeded(source: String) = PlayerManager.handleTrackEndedIfNeeded(source)
    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.stopPlaybackPreservingQueue(clearMediaUrl)
    override fun pause() = PlayerManager.pause()
}
