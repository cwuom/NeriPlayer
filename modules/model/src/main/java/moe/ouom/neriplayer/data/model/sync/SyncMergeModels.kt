package moe.ouom.neriplayer.data.model.sync

data class SyncMergeResult(val mergedData: SyncData, val syncResult: SyncResult)

fun SyncResult.forPublication(data: SyncData): SyncData {
    val pending = pendingRenames.associate { it.playlistId to it.remotePlaylistName }
    if (pending.isEmpty()) return data
    return data.copy(playlists = data.playlists.map { playlist ->
        pending[playlist.id]?.let { playlist.copy(name = it) } ?: playlist
    })
}

data class LocalPlaylistPlaybackSyncResult(
    val stats: List<SyncLocalPlaylistPlaybackStat>,
    val buckets: List<SyncLocalPlaylistPlaybackBucket>
)

data class SyncSystemPlaylist(val id: Long, val currentName: String)
