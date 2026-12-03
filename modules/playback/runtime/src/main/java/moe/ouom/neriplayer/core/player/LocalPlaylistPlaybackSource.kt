package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.identity.stableKey

internal data class LocalPlaylistPlaybackSource(
    val playlistId: Long,
    val songKeys: Set<String>
) {
    fun contains(song: SongItem?): Boolean {
        return song?.stableKey() in songKeys
    }
}
