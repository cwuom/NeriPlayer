package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerSongPlaybackStartTransportPort : SongPlaybackStartTransportPort {
    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)

    override fun stopCurrentPlaybackForListenTogetherAwaitingStream() =
        PlayerManager.playbackTransport.stopCurrentPlaybackForListenTogetherAwaitingStream()
}
