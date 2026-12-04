package moe.ouom.neriplayer.core.player.lifecycle

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerReleasePort : PlayerReleasePort {
    override fun clearCurrentSong() = PlayerManager.setCurrentSongForPlayback(null)
}
