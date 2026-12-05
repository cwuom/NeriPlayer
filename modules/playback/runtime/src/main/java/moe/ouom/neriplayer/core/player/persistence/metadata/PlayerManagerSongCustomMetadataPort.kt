package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerSongCustomMetadataPort : SongCustomMetadataPort {
    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)
}
