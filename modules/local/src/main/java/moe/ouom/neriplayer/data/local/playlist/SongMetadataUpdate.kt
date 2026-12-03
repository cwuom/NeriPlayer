package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.model.SongItem

internal data class SongMetadataUpdate(
    val originalSong: SongItem,
    val newSongInfo: SongItem,
    val clearCoverUrl: Boolean = false,
    val clearOriginalCoverUrl: Boolean = false
)
