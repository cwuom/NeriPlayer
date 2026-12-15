package moe.ouom.neriplayer.core.player.lyrics

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerLyricOffsetEditorPort : LyricOffsetEditorPort {
    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override suspend fun persistState() = PlayerManager.statePersistence.persistStateImpl()
}
