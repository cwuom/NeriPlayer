package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerSongLyricPersistencePort : SongLyricPersistencePort {
    override fun isCurrentSong(song: SongItem): Boolean =
        PlayerManager.isCurrentSong(song)

    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)
}
