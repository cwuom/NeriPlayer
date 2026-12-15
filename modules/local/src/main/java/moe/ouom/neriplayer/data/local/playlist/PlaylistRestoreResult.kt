package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal data class PlaylistRestoreResult<T>(
    val playlists: List<LocalPlaylist>,
    val restoredPlaylistIds: Set<Long>,
    val result: T
)
