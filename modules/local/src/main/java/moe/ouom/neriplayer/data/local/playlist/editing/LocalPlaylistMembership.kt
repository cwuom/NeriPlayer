package moe.ouom.neriplayer.data.local.playlist.editing

import android.content.Context
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.isSyncableRemoteSong
import moe.ouom.neriplayer.data.local.audioimport.localSongSourceModificationComparator
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationStore
import moe.ouom.neriplayer.data.local.playlist.PlaylistSongDeletionRemoval
import moe.ouom.neriplayer.data.local.playlist.persistence.isLocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

internal class LocalPlaylistMembership(
    private val context: Context,
    lazySyncMutationStore: Lazy<LocalPlaylistSyncMutationStore>
) {
    private val syncMutationStore by lazySyncMutationStore

    fun deletedPlaylistTimestamps(): Map<Long, Long> = syncMutationStore.deletedPlaylistTimestamps()

    fun removedMembershipTokens(playlistId: Long): Set<SyncCausalToken> =
        syncMutationStore.removedMembershipTokens(playlistId)

    fun stampSongsForPlaylistInsert(
        songs: List<SongItem>,
        addedAt: Long,
        preserveScannedSourceAddedAt: Boolean = false
    ): List<SongItem> {
        if (songs.isEmpty()) return emptyList()

        // 新批次排在旧批次前，批次内部保留来源文件修改时间顺序
        val songsForInsert = if (
            songs.size > 1 && songs.any { LocalSongSupport.isLocalSong(it, context) }
        ) {
            songs.sortedWith(localSongSourceModificationComparator())
        } else {
            songs
        }

        val membershipTokens = syncMutationStore.nextSyncCausalTokens(songsForInsert.size)
        check(membershipTokens.size == songsForInsert.size) {
            "Expected ${songsForInsert.size} sync membership tokens, got ${membershipTokens.size}"
        }
        return songsForInsert.mapIndexed { index, shown ->
            val song = SongLabels.original(shown)
            val membershipAddedAt = (addedAt - index).coerceAtLeast(1L)
            song.copy(
                // membership 时间记录 NeriPlayer 导入歌曲的时刻
                addedAt = resolvePlaylistSongAddedAt(
                    song = song,
                    membershipAddedAt = addedAt,
                    index = index,
                    preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
                ),
                membershipAddedAtMs = membershipAddedAt,
                syncMembershipTokens = listOf(membershipTokens[index])
            )
        }
    }

    fun renewSongsForPlaylistRestore(songs: List<SongItem>): List<SongItem> {
        if (songs.isEmpty()) return emptyList()

        val membershipTokens = syncMutationStore.nextSyncCausalTokens(songs.size)
        check(membershipTokens.size == songs.size) {
            "Expected ${songs.size} sync membership tokens, got ${membershipTokens.size}"
        }
        return songs.mapIndexed { index, song ->
            song.copy(syncMembershipTokens = listOf(membershipTokens[index]))
        }
    }

    fun buildPlaylistSongDeletionMutation(
        playlistId: Long,
        songs: List<SongItem>,
        deletedAt: Long
    ): LocalPlaylistSyncMutation {
        val deletions = buildPlaylistSongDeletions(playlistId, songs, deletedAt)
        return LocalPlaylistSyncMutation(addedSongDeletions = deletions)
    }

    fun buildPlaylistSongDeletionRemoval(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSyncMutation {
        val remoteIdentities = syncablePlaylistSongs(playlistId, songs)
            .map { it.identity() }
            .toList()
        if (remoteIdentities.isEmpty()) return LocalPlaylistSyncMutation()
        return LocalPlaylistSyncMutation(
            removedSongDeletions = listOf(
                PlaylistSongDeletionRemoval(
                    playlistId = playlistId,
                    identities = remoteIdentities
                )
            )
        )
    }

    fun buildPlaylistSongDeletions(
        playlistId: Long,
        songs: List<SongItem>,
        deletedAt: Long
    ): List<SyncPlaylistSongDeletion> {
        if (songs.isEmpty() || isLocalFilesPlaylist(context, playlistId)) {
            return emptyList()
        }

        val deviceId = syncMutationStore.getOrCreateDeviceId()
        return syncablePlaylistSongs(playlistId, songs)
            .map { song ->
                val identity = song.identity()
                SyncPlaylistSongDeletion(
                    playlistId = playlistId,
                    songId = identity.id,
                    album = identity.album,
                    mediaUri = LocalSongSupport.sanitizeMediaUriForSync(identity.mediaUri),
                    deletedAt = deletedAt,
                    deviceId = deviceId,
                    removedMembershipTokens = song.syncMembershipTokens.orEmpty()
                )
            }
            .toList()
    }

    private fun syncablePlaylistSongs(
        playlistId: Long,
        songs: List<SongItem>
    ): Sequence<SongItem> = songs.asSequence().mapNotNull { song ->
        if (playlistId == FavoritesPlaylist.SYSTEM_ID) {
            FavoritesPlaylist.toSyncableSongOrNull(song, context)
        } else {
            song.takeIf { it.isSyncableRemoteSong(context) }
        }
    }
}

internal fun resolvePlaylistSongAddedAt(
    song: SongItem,
    membershipAddedAt: Long,
    index: Int,
    preserveScannedSourceAddedAt: Boolean
): Long {
    val fallback = (membershipAddedAt - index).coerceAtLeast(1L)
    if (!preserveScannedSourceAddedAt) return fallback
    return (song.logicalCreatedAtMs ?: song.addedAt)
        .takeIf { it > 0L }
        ?: fallback
}
