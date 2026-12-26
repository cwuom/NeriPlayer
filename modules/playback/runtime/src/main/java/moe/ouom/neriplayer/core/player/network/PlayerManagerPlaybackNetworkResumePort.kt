package moe.ouom.neriplayer.core.player.network

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerPlaybackNetworkResumePort : PlaybackNetworkResumePort {
    override fun isLocalSong(song: SongItem): Boolean = PlayerManager.isLocalSong(song)
}
