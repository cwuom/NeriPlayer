package moe.ouom.neriplayer.data.sync.store.state

import android.content.SharedPreferences
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.sync.merge.playlist.SyncPlaylistDeletionPolicy

internal class SyncPlaylistMutationStore(encryptedPrefs: SharedPreferences,
    private val playlists: SyncPlaylistDeletionStore,
    private val songs: SyncPlaylistSongDeletionStore,
    private val files: SyncDeletionStateStorage) {
    private val mutation = SyncMutationVersionStore(encryptedPrefs)

    fun applyPlaylistSyncMutation(
        addedSongDeletions: List<SyncPlaylistSongDeletion>,
        removedSongDeletions: List<Pair<Long, Collection<SongIdentity>>>,
        deletedPlaylistIds: List<Long>,
        clearedPlaylistDeletionIds: List<Long>,
        restoredPlaylistIds: Set<Long>,
        deletedPlaylistTimestamps: Map<Long, Long>
    ): Long {
        synchronized(syncMutationLock) {
            var playlistDeletions = songs.getPlaylistSongDeletions()
            if (addedSongDeletions.isNotEmpty()) {
                playlistDeletions = SyncPlaylistDeletionPolicy.mergeDeletions(
                    playlistDeletions,
                    addedSongDeletions
                )
            }
            removedSongDeletions.forEach { (playlistId, identities) ->
                playlistDeletions = SyncPlaylistDeletionPolicy.clearLegacyDeletionsForReaddedSongs(
                    deletions = playlistDeletions,
                    playlistId = playlistId,
                    identities = identities
                )
            }
            clearedPlaylistDeletionIds.forEach { playlistId ->
                playlistDeletions = playlistDeletions.filterNot { it.playlistId == playlistId }
            }
            playlistDeletions = normalizePlaylistSongDeletions(playlistDeletions)

            val deletedIds = playlists.readDeletedPlaylistIdsLocked().toMutableSet()
            val deletedTimestamps = playlists.readDeletedPlaylistTimestampsLocked().toMutableMap()
            deletedPlaylistIds.forEach { playlistId ->
                deletedIds += playlistId
                val known = deletedTimestamps[playlistId]
                val deletedAt = deletionTime(playlistId, deletedPlaylistTimestamps)
                // 恢复到一半时旧记录还在，再次删除要用新的时间；没带时间的旧事务重放时沿用第一次的
                deletedTimestamps[playlistId] = when {
                    known == null -> deletedAt
                    playlistId in deletedPlaylistTimestamps -> maxOf(known, deletedAt)
                    else -> known
                }
            }
            restoredPlaylistIds.forEach { playlistId ->
                deletedIds -= playlistId
                deletedTimestamps -= playlistId
            }

            var nextVersion = 0L
            check(files.commitEdit {
                files.write(this, KEY_PLAYLIST_SONG_DELETIONS, playlistDeletions.takeIf { it.isNotEmpty() })
                playlists.writeDeletionState(this, deletedIds, deletedTimestamps)
                nextVersion = mutation.bump(this)
            }) { "Failed to persist playlist sync mutation" }
            return nextVersion
        }
    }

    private fun deletionTime(playlistId: Long, timestamps: Map<Long, Long>): Long =
        timestamps[playlistId] ?: System.currentTimeMillis().coerceAtLeast(1L)

    private fun normalizePlaylistSongDeletions(
        deletions: List<SyncPlaylistSongDeletion>
    ): List<SyncPlaylistSongDeletion> {
        return SyncPlaylistDeletionPolicy.mergeDeletions(deletions, emptyList())
    }
}
