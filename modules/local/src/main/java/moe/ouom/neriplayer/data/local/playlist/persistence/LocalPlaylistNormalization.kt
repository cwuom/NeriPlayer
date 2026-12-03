package moe.ouom.neriplayer.data.local.playlist.persistence

import android.content.Context
import moe.ouom.neriplayer.data.identity.toSyncableRemoteSongOrNull
import moe.ouom.neriplayer.data.local.audioimport.localSongNewestFirstComparator
import moe.ouom.neriplayer.data.local.playlist.editing.validExplicitLocalSourceReference
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.normalizedSyncCausalTokens

internal class LocalPlaylistNormalization(
    private val context: Context,
    private val normalizePlaylists: (List<LocalPlaylist>) -> List<LocalPlaylist>
) {
    fun migratePlaylistSongOrder(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
        if (playlists.isEmpty()) return playlists

        var changed = false
        val migrated = playlists.map { playlist ->
            if (playlist.songOrderVersion >= DISPLAY_ORDER_SONG_ORDER_VERSION) {
                val displaySongs = sortSongsForDisplay(playlist, playlist.songs)
                if (displaySongs == playlist.songs) {
                    playlist
                } else {
                    changed = true
                    playlist.copy(songs = displaySongs)
                }
            } else {
                changed = true
                playlist.copy(
                    songs = migrateLegacySongsToDisplayOrder(
                        playlist.songs,
                        playlist.modifiedAt,
                        preserveLogicalCreatedAt = isLocalFilesPlaylist(
                            context,
                            playlist.id,
                            playlist.name
                        )
                    ),
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
            }
        }
        return if (changed) migrated else playlists
    }

    fun normalizePlaylistOrder(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
        val normalizedRemoteSources = normalizeRemoteSourcePlaylistEntries(playlists)
        val normalizedMemberships = normalizeSongMembershipTokens(normalizedRemoteSources)
        val migrated = migratePlaylistSongOrder(normalizedMemberships)
        return migratePlaylistSongOrder(
            normalizeSongMembershipTokens(normalizePlaylists(migrated))
        )
    }

    fun normalizeRemoteSourcePlaylistEntries(
        playlists: List<LocalPlaylist>
    ): List<LocalPlaylist> {
        var changed = false
        val normalized = playlists.map { playlist ->
            if (isLocalFilesPlaylist(context, playlist.id, playlist.name)) {
                playlist
            } else {
                val projectedSongs = projectRemoteSourcePlaylistEntries(playlist.songs)
                if (projectedSongs == playlist.songs) {
                    playlist
                } else {
                    changed = true
                    playlist.copy(songs = projectedSongs)
                }
            }
        }
        return if (changed) normalized else playlists
    }

    fun sortSongsForDisplay(
        playlist: LocalPlaylist,
        songs: List<SongItem>
    ): MutableList<SongItem> {
        return if (isLocalFilesPlaylist(context, playlist.id, playlist.name)) {
            // 当前版本的列表顺序就是用户可见顺序，创建时间只用于首次
            // 导入和旧数据迁移，加载时再次排序会覆盖用户手动拖动
            songs.toMutableList()
        } else {
            sortSongsByAddedAtForDisplay(songs)
        }
    }

    fun projectRemoteSourcePlaylistEntries(
        songs: List<SongItem>
    ): MutableList<SongItem> {
        return songs.mapTo(mutableListOf()) { song ->
            if (song.validExplicitLocalSourceReference() != null) song
            else song.toSyncableRemoteSongOrNull(context) ?: song
        }
    }
}

internal fun normalizeRoomPrimaryPlaylists(
    context: Context,
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> {
    var changed = false
    val normalized = playlists.map { playlist ->
        if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
            val songs = FavoritesPlaylist.mergedSongs(listOf(playlist))
            if (songs == playlist.songs) {
                playlist
            } else {
                changed = true
                playlist.copy(songs = songs)
            }
        } else if (isLocalFilesPlaylist(context, playlist.id, playlist.name) &&
            playlist.customCoverUrl != null
        ) {
            changed = true
            playlist.copy(customCoverUrl = null)
        } else {
            playlist
        }
    }
    return if (changed) normalized else playlists
}

internal fun normalizeSongMembershipTokens(
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> {
    var changed = false
    val normalized = playlists.map { playlist ->
        var playlistChanged = false
        val songs = playlist.songs.mapTo(mutableListOf()) { song ->
            val normalizedTokens = song.syncMembershipTokens.normalizedSyncCausalTokens()
            if (normalizedTokens == song.syncMembershipTokens) {
                song
            } else {
                changed = true
                playlistChanged = true
                song.copy(syncMembershipTokens = normalizedTokens)
            }
        }
        if (playlistChanged) playlist.copy(songs = songs) else playlist
    }
    return if (changed) normalized else playlists
}

internal fun migrateLegacySongsToDisplayOrder(
    songs: List<SongItem>,
    playlistModifiedAt: Long,
    preserveLogicalCreatedAt: Boolean = false
): MutableList<SongItem> {
    if (songs.isEmpty()) return mutableListOf()

    if (preserveLogicalCreatedAt && songs.any { it.logicalCreatedAtMs != null }) {
        return songs.sortedWith(localSongNewestFirstComparator())
            .toMutableList()
    }

    val newestAddedAt = maxOf(
        System.currentTimeMillis(),
        playlistModifiedAt,
        songs.maxOfOrNull { it.addedAt } ?: 0L
    )
    return songs
        .asReversed()
        .mapIndexed { index, song ->
            val displayAddedAt = (newestAddedAt - index).coerceAtLeast(1L)
            song.copy(addedAt = displayAddedAt)
        }
        .toMutableList()
}

internal fun sortSongsByAddedAtForDisplay(songs: List<SongItem>): MutableList<SongItem> {
    if (songs.size < 2) return songs.toMutableList()
    return songs
        .withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<SongItem>> { it.value.addedAt }
                .thenBy { it.index }
        )
        .mapTo(mutableListOf()) { it.value }
}

internal fun isLocalFilesPlaylist(context: Context, playlistId: Long, playlistName: String? = null): Boolean {
    return playlistId == LocalFilesPlaylist.SYSTEM_ID ||
        (playlistId < 0 && playlistName != null && LocalFilesPlaylist.matches(playlistName, context))
}

internal fun shouldRewriteLegacyPlaylistsAfterInitialLoad(
    migrationRequired: Boolean,
    allowMigrationWrite: Boolean,
    roomPromotedDuringLoad: Boolean
): Boolean {
    return migrationRequired && allowMigrationWrite && !roomPromotedDuringLoad
}
