package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerSongMetadataSearchPort : SongMetadataSearchPort {
    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        PlayerManager.getLocalizedString(resId, *formatArgs)

    override fun isLocalSong(song: SongItem): Boolean =
        PlayerManager.isLocalSong(song)
}
