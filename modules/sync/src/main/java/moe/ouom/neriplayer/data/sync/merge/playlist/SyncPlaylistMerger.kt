package moe.ouom.neriplayer.data.sync.merge.playlist

import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.sync.identity.identity

import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.merge.song.SyncPlaylistSongMergePolicy
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails
import moe.ouom.neriplayer.data.model.sync.SyncConflict
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.policy.mergePositiveTimestamp

internal data class PlaylistMergeResult(
    val playlist: SyncPlaylist,
    val conflict: SyncConflict?,
    val songsAdded: Int,
    val songsRemoved: Int,
    val isUpdated: Boolean
)

internal class SyncPlaylistMerger(private val host: SyncMergeHost, private val baseline: SyncPlaylistBaseline) {
    private val names = SyncPlaylistNamePolicy(host, baseline)

    fun mergePlaylist(
        local: SyncPlaylist,
        remote: SyncPlaylist,
        lastSyncTime: Long,
        playlistSongDeletions: List<SyncPlaylistSongDeletion>,
        clearRecorded: Boolean = false
    ): PlaylistMergeResult {
        val systemDescriptor = host.systemPlaylist(local.id, local.name)
            ?: host.systemPlaylist(remote.id, remote.name)
        val resolvedPlaylistId = systemDescriptor?.id ?: local.id
        val name = names.resolve(local, remote, systemDescriptor?.currentName, lastSyncTime)
        val (own, other) = SyncSongDetails.agree(local, remote, baseline.songDetails(local.id), baseline.songDetailsSent(local.id))
        val songMergeResult = mergeMembers(own, other, resolvedPlaylistId, lastSyncTime, clearRecorded)
        val mergedSongs = SyncPlaylistDeletionPolicy.applyDeletions(
            playlistId = resolvedPlaylistId,
            songs = songMergeResult.songs,
            deletions = playlistSongDeletions
        )
        val identityChanges = countIdentityChanges(local.songs, mergedSongs)

        return PlaylistMergeResult(
            playlist = SyncPlaylist(
                id = resolvedPlaylistId,
                name = name.name,
                songs = mergedSongs,
                createdAt = mergePositiveTimestamp(local.createdAt, remote.createdAt),
                modifiedAt = maxOf(local.modifiedAt, remote.modifiedAt),
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            ),
            conflict = name.conflict,
            songsAdded = identityChanges.added,
            songsRemoved = identityChanges.removed,
            isUpdated = name.isUpdated || own !== local || other !== remote || songMergeResult.isUpdated ||
                mergedSongs.size != songMergeResult.songs.size
        )
    }

    private fun mergeMembers(
        local: SyncPlaylist,
        remote: SyncPlaylist,
        playlistId: Long,
        lastSyncTime: Long,
        clearRecorded: Boolean
    ): SyncPlaylistSongMergePolicy.Result {
        val changes = baseline.membershipChanges(local, remote)
        if (changes != null && changes.first != changes.second) {
            val alternating = if (changes.first) baseline.alternatingMembers(local, remote) else null
            return if (alternating == null) SyncPlaylistSongMergePolicy.mergeMembershipEdit(local, remote, changes.second, clearRecorded)
                else SyncPlaylistSongMergePolicy.mergeDeterministically(alternating.first.songs, alternating.second.songs)
        }
        return SyncPlaylistSongMergePolicy.mergeSongs(
            localSongs = local.songs,
            remoteSongs = remote.songs,
            localModifiedAt = local.modifiedAt,
            remoteModifiedAt = remote.modifiedAt,
            localChangedAfterSync = local.modifiedAt > lastSyncTime,
            remoteChangedAfterSync = remote.modifiedAt > lastSyncTime,
            lastSyncTime = lastSyncTime,
            isFavorites = playlistId == host.favoritesPlaylistId,
            retainUnmatchedLegacy = changes?.first ?: retainWithoutSnapshot(local, remote, clearRecorded)
        )
    }

    private fun retainWithoutSnapshot(local: SyncPlaylist, remote: SyncPlaylist, clearRecorded: Boolean): Boolean {
        if (baseline.remoteVersionKnown) return false
        // 旧客户端可能只用空歌单表示清空
        return clearRecorded || (local.songs.isNotEmpty() && remote.songs.isNotEmpty())
    }

    private fun countIdentityChanges(localSongs: List<SyncSong>, mergedSongs: List<SyncSong>): SongIdentityChanges {
        val localIdentities = localSongs.mapTo(HashSet()) { it.identity() }
        val mergedIdentities = mergedSongs.mapTo(HashSet()) { it.identity() }
        return SongIdentityChanges(
            added = mergedIdentities.count { it !in localIdentities },
            removed = localIdentities.count { it !in mergedIdentities }
        )
    }

    private data class SongIdentityChanges(val added: Int, val removed: Int)

    fun mergeDeletedPlaylist(
        local: SyncPlaylist,
        remote: SyncPlaylist
    ): SyncPlaylist {
        val systemDescriptor = host.systemPlaylist(local.id, local.name)
            ?: host.systemPlaylist(remote.id, remote.name)
        val resolvedName = systemDescriptor?.currentName
            ?: local.name.takeIf { it.isNotBlank() }
            ?: remote.name
        return SyncPlaylist(
            id = systemDescriptor?.id ?: local.id,
            name = resolvedName,
            songs = emptyList(),
            createdAt = mergePositiveTimestamp(local.createdAt, remote.createdAt),
            modifiedAt = maxOf(local.modifiedAt, remote.modifiedAt),
            isDeleted = true,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
    }
}
