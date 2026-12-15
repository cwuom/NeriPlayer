package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerSongMetadataPublicationPort : SongMetadataPublicationPort {
    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun isCurrentSong(song: SongItem): Boolean =
        PlayerManager.isCurrentSong(song)

    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)
}
