package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal data class PlaylistLoadResult(
    val playlists: List<LocalPlaylist>,
    val migrationRequired: Boolean,
    val allowMigrationWrite: Boolean,
    val allowRoomPromotion: Boolean = allowMigrationWrite
)
