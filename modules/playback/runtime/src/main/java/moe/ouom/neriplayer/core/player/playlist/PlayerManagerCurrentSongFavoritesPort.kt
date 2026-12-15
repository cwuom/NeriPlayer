package moe.ouom.neriplayer.core.player.playlist

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerCurrentSongFavoritesPort : CurrentSongFavoritesPort {
    override fun ensureInitialized() = PlayerManager.ensureInitialized()
    override fun getLocalizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)
    override fun debugStackHint(): String = PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)
}
