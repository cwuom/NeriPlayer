package moe.ouom.neriplayer.data.local.playlist.editing

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.SongDuplicateIndex
import moe.ouom.neriplayer.data.local.playlist.SongMatchIndex
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistBootstrap
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistPublication
import moe.ouom.neriplayer.data.local.playlist.persistence.isLocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.sourcesync.NeteaseLinkRecords
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.data.playlist.history.withLocalPlaylistHistoryAction

internal const val PLAYLIST_NAME_LIMIT = 10

/** 返回加了几首、删了几首；`beforeAdding` 在歌单写入之前拿到真正要加的歌，已经带上新的成员标识 */
fun interface ApplySyncedSongs {
    suspend operator fun invoke(
        songsToAdd: List<SongItem>,
        songsToRemove: List<SongItem>,
        subtitlesByKey: Map<String, String>,
        beforeAdding: suspend (added: List<SongItem>) -> Unit
    ): Pair<Int, Int>

    suspend operator fun invoke(
        songsToAdd: List<SongItem>,
        songsToRemove: List<SongItem>,
        beforeAdding: suspend (added: List<SongItem>) -> Unit
    ): Pair<Int, Int> = invoke(songsToAdd, songsToRemove, emptyMap(), beforeAdding)
}

internal fun SongItem.withMissingSubtitle(subtitlesByKey: Map<String, String>): SongItem {
    if (!subtitle.isNullOrBlank()) return this
    val incoming = subtitlesByKey[stableKey()] ?: return this
    return copy(subtitle = incoming)
}

internal class LocalPlaylistOrdering(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val bootstrap: LocalPlaylistBootstrap,
    private val publication: LocalPlaylistPublication,
    private val membership: LocalPlaylistMembership,
    private val metadata: LocalPlaylistMetadata
) {
    suspend fun createPlaylist(name: String) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val list = state.playlists.value.toMutableList()
                list.add(
                    LocalPlaylist(
                        id = nextPlaylistId(list),
                        name = sanitizePlaylistName(name),
                        modifiedAt = System.currentTimeMillis(),
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                )
                publication.publishLocked(list)
            }
        }
    }

    suspend fun createPlaylistWithSongs(name: String, songs: List<SongItem>): LocalPlaylist {
        return createPlaylistWithSongs(
            name = name,
            songs = songs,
            hydrateLocalMetadata = true
        )
    }

    suspend fun createPlaylistWithScannedSongs(name: String, songs: List<SongItem>): LocalPlaylist = withScanImportHint {
        createPlaylistWithSongs(
            name = name,
            songs = metadata.hydrateScannedSongIdentitiesForPersistence(songs),
            hydrateLocalMetadata = false,
            preserveScannedSourceAddedAt = true
        )
    }

    suspend fun createPlaylistWithPreparedSongs(name: String, songs: List<SongItem>): LocalPlaylist {
        return createPlaylistWithSongs(
            name = name,
            songs = songs,
            hydrateLocalMetadata = false
        )
    }

    suspend fun addToFavorites(song: SongItem) {
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val hydratedSong = metadata.hydrateLocalSongsForPersistence(listOf(song)).first()
            bootstrap.commitPlaylistMutation {
                val list = state.playlists.value.toMutableList()
                val index = list.indexOfFirst { FavoritesPlaylist.isSystemPlaylist(it, context) }
                if (index == -1) return@commitPlaylistMutation

                val favorites = list[index]
                if (
                    favorites.songs.any { FavoritesPlaylist.matchesSong(it, hydratedSong) } ||
                    hasExistingSong(
                        existingSongs = favorites.songs,
                        candidate = hydratedSong,
                        includeLocalMetadataFallback = true
                    )
                ) {
                    return@commitPlaylistMutation
                }

                val stampedSong = membership.stampSongsForPlaylistInsert(
                    songs = listOf(hydratedSong),
                    addedAt = nextPlaylistSongAddedAt(favorites, now, count = 1)
                ).first()
                val syncMutation = membership.buildPlaylistSongDeletionRemoval(
                    favorites.id,
                    listOf(hydratedSong)
                )
                list[index] = favorites.copy(
                    songs = mergeNewSongsFirst(favorites.songs, listOf(stampedSong)),
                    modifiedAt = now,
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
                publication.publishLocked(list, syncMutation = syncMutation)
            }
        }
    }

    suspend fun removeFromFavorites(song: SongItem) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val list = state.playlists.value.toMutableList()
                val index = list.indexOfFirst { FavoritesPlaylist.isSystemPlaylist(it, context) }
                if (index == -1) return@commitPlaylistMutation

                val favorites = list[index]
                val removedSongs = favorites.songs.filter { FavoritesPlaylist.matchesSong(it, song) }
                val updatedSongs = favorites.songs.filterNot { FavoritesPlaylist.matchesSong(it, song) }.toMutableList()
                if (updatedSongs.size == favorites.songs.size) return@commitPlaylistMutation

                val deletedAt = System.currentTimeMillis()
                val syncMutation = membership.buildPlaylistSongDeletionMutation(
                    favorites.id,
                    removedSongs,
                    deletedAt
                )
                list[index] = favorites.copy(
                    songs = updatedSongs,
                    modifiedAt = deletedAt,
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
                publication.publishLocked(list, syncMutation = syncMutation)
            }
        }
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val updated = state.playlists.value.map { playlist ->
                    if (playlist.id != playlistId || SystemLocalPlaylists.isSystemPlaylist(playlist, context)) {
                        playlist
                    } else {
                        playlist.copy(
                            name = sanitizePlaylistName(newName, excludedPlaylistId = playlistId),
                            modifiedAt = System.currentTimeMillis()
                        )
                    }
                }
                publication.publishLocked(updated)
            }
        }
    }

    suspend fun removeSongsFromPlaylistByIdentity(playlistId: Long, songs: List<SongItem>) {
        removeSongsFromPlaylistByIdentityWithResult(playlistId, songs)
    }

    suspend fun removeSongsFromPlaylistByIdentityWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): List<LocalPlaylistSongDeleteResult> {
        return withContext(Dispatchers.IO) {
            if (songs.isEmpty()) return@withContext emptyList()
            val toRemove = songSet(songs)
            bootstrap.commitPlaylistMutation {
                var syncMutation = LocalPlaylistSyncMutation()
                var deletedSongs = emptyList<LocalPlaylistSongDeleteResult>()
                val updated = state.playlists.value.map { playlist ->
                    if (playlist.id != playlistId) return@map playlist
                    val removedSongs = playlist.songs.withIndex()
                        .filter { it.value.identity() in toRemove }
                    val filtered = playlist.songs.filterNot { it.identity() in toRemove }.toMutableList()
                    if (filtered.size == playlist.songs.size) {
                        playlist
                    } else {
                        val deletedAt = System.currentTimeMillis()
                        deletedSongs = removedSongs.map { indexedSong ->
                            LocalPlaylistSongDeleteResult(
                                playlistId = playlist.id,
                                song = indexedSong.value,
                                index = indexedSong.index
                            )
                        }
                        syncMutation += membership.buildPlaylistSongDeletionMutation(
                            playlist.id,
                            deletedSongs.map { it.song },
                            deletedAt
                        )
                        playlist.copy(
                            songs = filtered,
                            modifiedAt = deletedAt,
                            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                        )
                    }
                }
                publication.publishLocked(updated, syncMutation = syncMutation)
                deletedSongs
            }
        }
    }

    suspend fun restoreDeletedSongs(deleteResults: List<LocalPlaylistSongDeleteResult>): Boolean =
        restoreDeletedSongs(deleteResults, allowFavorites = false)

    /**
     * [allowFavorites] 只给操作记录的撤销用：收藏平时走 addToFavorites，那里会把添加时间改成现在，
     * 撤销删除要保留原来的添加时间，同时照常换新同步成员令牌
     */
    suspend fun restoreDeletedSongs(
        deleteResults: List<LocalPlaylistSongDeleteResult>,
        allowFavorites: Boolean
    ): Boolean {
        return withContext(Dispatchers.IO) {
            if (deleteResults.isEmpty()) return@withContext false
            bootstrap.commitPlaylistMutation {
                val current = state.playlists.value
                val restoreResults = deleteResults
                    .distinctBy { it.playlistId to it.index to it.song.identity() }
                    .sortedBy { it.index }
                val playlistId = restoreResults.firstOrNull()?.playlistId
                    ?: return@commitPlaylistMutation false
                if (restoreResults.any { it.playlistId != playlistId }) {
                    return@commitPlaylistMutation false
                }

                val currentPlaylist = current.firstOrNull { it.id == playlistId }
                    ?: return@commitPlaylistMutation false
                val restoringFavorites = allowFavorites && FavoritesPlaylist.isSystemPlaylist(currentPlaylist, context)
                if (
                    !restoringFavorites &&
                    !isLocalFilesPlaylist(context, currentPlaylist.id, currentPlaylist.name) &&
                    SystemLocalPlaylists.isSystemPlaylist(currentPlaylist, context)
                ) {
                    return@commitPlaylistMutation false
                }
                if (hasRestoreConflict(currentPlaylist.songs, restoreResults)) {
                    return@commitPlaylistMutation false
                }

                val readdedSongs = membership.renewSongsForPlaylistRestore(
                    restoreResults.map(LocalPlaylistSongDeleteResult::song)
                )
                val restoredSongs = mergeRestoredSongs(currentPlaylist.songs, restoreResults, readdedSongs)
                val modifiedAt = System.currentTimeMillis()
                val updated = current.map { playlist ->
                    if (playlist.id != playlistId) {
                        playlist
                    } else {
                        playlist.copy(
                            songs = restoredSongs,
                            modifiedAt = modifiedAt,
                            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                        )
                    }
                }
                publication.publishLocked(
                    playlists = updated,
                    syncMutation = membership.buildPlaylistSongDeletionRemoval(
                        playlistId = playlistId,
                        songs = readdedSongs
                    )
                )
                true
            }.also { logRestoreRejected(it, "playlist=${deleteResults.first().playlistId}, songs=${deleteResults.size}") }
        }
    }

    suspend fun removeSongsFromPlaylistById(playlistId: Long, songIds: List<Long>) {
        withContext(Dispatchers.IO) {
            if (songIds.isEmpty()) return@withContext
            bootstrap.commitPlaylistMutation {
                var syncMutation = LocalPlaylistSyncMutation()
                val updated = state.playlists.value.map { playlist ->
                    if (playlist.id != playlistId) return@map playlist
                    val removedSongs = playlist.songs.filter { it.id in songIds }
                    val filtered = playlist.songs.filterNot { it.id in songIds }.toMutableList()
                    if (filtered.size == playlist.songs.size) {
                        return@map playlist
                    }
                    val deletedAt = System.currentTimeMillis()
                    syncMutation += membership.buildPlaylistSongDeletionMutation(
                        playlist.id,
                        removedSongs,
                        deletedAt
                    )
                    playlist.copy(
                        songs = filtered,
                        modifiedAt = deletedAt,
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                }
                publication.publishLocked(updated, syncMutation = syncMutation)
            }
        }
    }

    suspend fun deletePlaylist(playlistId: Long): Boolean {
        return deletePlaylistWithResult(playlistId) != null
    }

    suspend fun deletePlaylistWithResult(playlistId: Long): LocalPlaylistDeleteResult? {
        return deletePlaylistsWithResult(listOf(playlistId)).firstOrNull()
    }

    suspend fun deletePlaylistsWithResult(
        playlistIds: List<Long>
    ): List<LocalPlaylistDeleteResult> {
        return withContext(Dispatchers.IO) {
            if (playlistIds.isEmpty()) return@withContext emptyList()
            val requestedIds = playlistIds.toSet()
            bootstrap.commitPlaylistMutation {
                val current = state.playlists.value
                val deleted = current.mapIndexedNotNull { index, playlist ->
                    if (
                        playlist.id in requestedIds &&
                        !SystemLocalPlaylists.isSystemPlaylist(playlist, context)
                    ) {
                        LocalPlaylistDeleteResult(playlist = playlist, index = index)
                    } else {
                        null
                    }
                }
                if (deleted.isEmpty()) {
                    return@commitPlaylistMutation emptyList()
                }

                val deletedIds = deleted.mapTo(HashSet()) { it.playlist.id }
                publication.publishLocked(
                    playlists = current.filterNot { it.id in deletedIds },
                    syncMutation = playlistDeletionMutation(
                        deleted.map { it.playlist }, now = System.currentTimeMillis().coerceAtLeast(1L)
                    )
                )
                deleted
            }
        }
    }

    suspend fun restoreDeletedPlaylists(
        deleteResults: List<LocalPlaylistDeleteResult>
    ): Boolean {
        return withContext(Dispatchers.IO) {
            if (deleteResults.isEmpty()) return@withContext false
            bootstrap.commitPlaylistMutation {
                val current = state.playlists.value
                val restoreResults = deleteResults
                    .distinctBy { it.playlist.id }
                    .sortedBy { it.index }
                if (restoreResults.any { result ->
                        current.any { it.id == result.playlist.id } ||
                            SystemLocalPlaylists.isSystemPlaylist(result.playlist, context)
                    }
                ) {
                    return@commitPlaylistMutation false
                }

                val now = System.currentTimeMillis()
                val deletedAt = membership.deletedPlaylistTimestamps()
                val restored = current.toMutableList()
                restoreResults.forEach { result ->
                    val insertIndex = result.index.coerceIn(0, restored.size)
                    restored.add(
                        insertIndex,
                        result.playlist.copy(
                            modifiedAt = maxOf(now, result.playlist.modifiedAt, deletedAt[result.playlist.id] ?: 0L)
                                .coerceAtMost(Long.MAX_VALUE - 1L) + 1L
                        )
                    )
                }
                publication.publishLocked(
                    playlists = restored,
                    syncMutation = LocalPlaylistSyncMutation(
                        restoredPlaylistIds = restoreResults.map { it.playlist.id }
                    )
                )
                true
            }.also { logRestoreRejected(it, "playlists=${deleteResults.map { result -> result.playlist.id }}") }
        }
    }

    suspend fun moveSong(playlistId: Long, fromIndex: Int, toIndex: Int) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val updated = state.playlists.value.map { playlist ->
                    if (playlist.id != playlistId) return@map playlist
                    if (fromIndex !in playlist.songs.indices || toIndex !in playlist.songs.indices) return@map playlist

                    val songs = playlist.songs.toMutableList().apply {
                        val song = removeAt(fromIndex)
                        add(toIndex, song)
                    }
                    val modifiedAt = System.currentTimeMillis()
                    playlist.copy(
                        songs = stampSongsForDisplayOrder(songs, modifiedAt),
                        modifiedAt = modifiedAt,
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                }
                publication.publishLocked(updated)
            }
        }
    }

    suspend fun reorderSongs(
        playlistId: Long,
        newOrder: List<SongIdentity>,
        expectedOrder: List<SongIdentity>? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                if (expectedOrder != null) {
                    val currentOrder = state.playlists.value.firstOrNull { it.id == playlistId }
                        ?.songs?.map { it.identity() }
                    // 预览快照与顺序写入共用提交锁，避免确认期间覆盖其他修改
                    if (currentOrder != expectedOrder) return@commitPlaylistMutation false.also { logStaleReorder(playlistId) }
                    val orderedIdentities = newOrder.toSet()
                    if (newOrder.size != expectedOrder.size ||
                        orderedIdentities.size != newOrder.size ||
                        orderedIdentities != expectedOrder.toSet()
                    ) {
                        logStaleReorder(playlistId)
                        return@commitPlaylistMutation false
                    }
                }
                val updated = state.playlists.value.map { playlist ->
                    if (playlist.id != playlistId) return@map playlist
                    val byIdentity = playlist.songs.associateBy { it.identity() }
                    val ordered = newOrder.mapNotNull { byIdentity[it] }.toMutableList()
                    val orderedIndex = SongDuplicateIndex(
                        includeLocalMetadataFallback = false
                    ).apply {
                        ordered.forEach(::add)
                    }
                    playlist.songs.forEach { song ->
                        if (!orderedIndex.contains(song)) {
                            ordered += song
                            orderedIndex.add(song)
                        }
                    }
                    val modifiedAt = System.currentTimeMillis()
                    playlist.copy(
                        songs = stampSongsForDisplayOrder(ordered, modifiedAt),
                        modifiedAt = modifiedAt,
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                }
                publication.publishLocked(updated)
                true
            }
        }
    }

    suspend fun addSongsToPlaylist(playlistId: Long, songs: List<SongItem>) {
        addSongsToPlaylistAndCount(playlistId, songs)
    }

    suspend fun addSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int {
        return addSongsToPlaylistWithResult(
            playlistId = playlistId,
            songs = songs,
            hydrateLocalMetadata = true
        ).addedCount
    }

    suspend fun addSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult {
        return addSongsToPlaylistWithResult(
            playlistId = playlistId,
            songs = songs,
            hydrateLocalMetadata = true
        )
    }

    suspend fun addScannedSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int {
        return addScannedSongsToPlaylistWithResult(playlistId, songs).addedCount
    }

    suspend fun addScannedSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult = withScanImportHint {
        addSongsToPlaylistWithResult(
            playlistId = playlistId,
            songs = metadata.hydrateScannedSongIdentitiesForPersistence(songs),
            hydrateLocalMetadata = false,
            includeLocalMetadataFallback = true,
            preserveScannedSourceAddedAt = true
        )
    }

    suspend fun addPreparedSongsToPlaylist(playlistId: Long, songs: List<SongItem>) {
        addPreparedSongsToPlaylistAndCount(playlistId, songs)
    }

    suspend fun addPreparedSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int {
        return addPreparedSongsToPlaylistWithResult(playlistId, songs).addedCount
    }

    suspend fun addPreparedSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult {
        return addSongsToPlaylistWithResult(
            playlistId = playlistId,
            songs = songs,
            hydrateLocalMetadata = false
        )
    }

    suspend fun addSongsToLocalFilesPlaylist(songs: List<SongItem>) {
        addSongsToLocalFilesPlaylistAndCount(songs)
    }

    suspend fun addSongsToLocalFilesPlaylistAndCount(songs: List<SongItem>): Int {
        return addSongsToLocalFilesPlaylistWithResult(
            songs = songs,
            hydrateLocalMetadata = true
        ).addedCount
    }

    suspend fun addScannedSongsToLocalFilesPlaylistAndCount(songs: List<SongItem>): Int {
        return addScannedSongsToLocalFilesPlaylistWithResult(songs).addedCount
    }

    suspend fun addScannedSongsToLocalFilesPlaylistWithResult(
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult = withScanImportHint {
        addSongsToLocalFilesPlaylistWithResult(
            songs = metadata.hydrateScannedSongIdentitiesForPersistence(songs),
            hydrateLocalMetadata = false,
            preserveScannedSourceAddedAt = true
        )
    }

    /** 扫描导入在操作记录里单独标注；外层已有标注（例如撤销）时不覆盖 */
    private suspend fun <T> withScanImportHint(block: suspend () -> T): T {
        if (currentCoroutineContext()[LocalPlaylistHistoryHint] != null) return block()
        return withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.IMPORT_SCAN, block)
    }

    suspend fun addSongToPlaylist(playlistId: Long, song: SongItem) {
        addSongsToPlaylist(playlistId, listOf(song))
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, song: SongItem) {
        removeSongsFromPlaylistByIdentity(playlistId, listOf(song))
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        removeSongsFromPlaylistById(playlistId, listOf(songId))
    }

    suspend fun exportSongsToPlaylistByIdentity(sourcePlaylistId: Long, targetPlaylistId: Long, songs: List<SongItem>) {
        withContext(Dispatchers.IO) {
            val wanted = songSet(songs)
            val now = System.currentTimeMillis()
            bootstrap.commitPlaylistMutation {
                val source = state.playlists.value.firstOrNull { it.id == sourcePlaylistId }
                    ?: return@commitPlaylistMutation
                val inSourceOrder = source.songs.filter { it.identity() in wanted }
                addStampedSongsToPlaylistLocked(targetPlaylistId, inSourceOrder, now)
            }
        }
    }

    suspend fun reorderPlaylists(newOrder: List<Long>) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val current = state.playlists.value
                val system = current.filter { SystemLocalPlaylists.isSystemPlaylist(it, context) }
                val others = current.filterNot { SystemLocalPlaylists.isSystemPlaylist(it, context) }
                if (others.size <= 1) return@commitPlaylistMutation

                val byId = others.associateBy { it.id }
                val ordered = newOrder.mapNotNull { byId[it] }.toMutableList()
                others.forEach { playlist ->
                    if (ordered.none { it.id == playlist.id }) ordered += playlist
                }
                if (ordered.map(LocalPlaylist::id) == others.map(LocalPlaylist::id)) {
                    return@commitPlaylistMutation
                }

                val modifiedAt = System.currentTimeMillis()
                val reordered = ordered.map { playlist ->
                    // 歌单顺序属于全局状态，重排后统一刷新 modifiedAt，便于同步层感知顺序变化
                    playlist.copy(modifiedAt = modifiedAt)
                }
                publication.publishLocked(reordered + system)
            }
        }
    }

    /**
     * 在单次歌单提交锁内执行同步协调：调用方在锁内读取最新歌单曲目、计算增删并应用歌曲变更与同步状态，
     * 避免并发手动编辑导致的所有权误判。
     */
    suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (currentPlaylist: LocalPlaylist?, applySongs: ApplySyncedSongs) -> T
    ): T = withContext(Dispatchers.IO) {
        bootstrap.commitPlaylistMutation {
            val current = state.playlists.value.firstOrNull {
                it.id == playlistId && !SystemLocalPlaylists.isSystemPlaylist(it, context)
            }
            block(current) { songsToAdd, songsToRemove, subtitles, beforeAdding ->
                applyReconcileSyncedSongsLocked(playlistId, songsToAdd, songsToRemove, subtitles, beforeAdding)
            }
        }
    }

    private suspend fun applyReconcileSyncedSongsLocked(
        playlistId: Long,
        songsToAdd: List<SongItem>,
        songsToRemove: List<SongItem>,
        subtitlesByKey: Map<String, String>,
        beforeAdding: suspend (added: List<SongItem>) -> Unit
    ): Pair<Int, Int> {
        if (songsToAdd.isEmpty() && songsToRemove.isEmpty() && subtitlesByKey.isEmpty()) return 0 to 0
        val now = System.currentTimeMillis()
        val removeIdentities = songSet(songsToRemove)
        var added = emptyList<SongItem>()
        var removedCount = 0
        var syncMutation = LocalPlaylistSyncMutation()
        val updated = state.playlists.value.map { playlist ->
            if (playlist.id != playlistId || SystemLocalPlaylists.isSystemPlaylist(playlist, context)) {
                return@map playlist
            }
            val removed = if (removeIdentities.isEmpty()) {
                emptyList()
            } else {
                playlist.songs.filter { it.identity() in removeIdentities }
            }
            val remaining = if (removed.isEmpty()) {
                playlist.songs.toMutableList()
            } else {
                playlist.songs.filterNot { it.identity() in removeIdentities }.toMutableList()
            }
            if (subtitlesByKey.isNotEmpty()) {
                remaining.replaceAll { it.withMissingSubtitle(subtitlesByKey) }
            }
            val newCandidates = filterNewSongs(
                existingSongs = remaining,
                candidates = songsToAdd,
                includeLocalMetadataFallback = false
            )
            if (removed.isEmpty() && newCandidates.isEmpty()) {
                return@map playlist.copy(songs = remaining)
            }
            val stampedAdds = if (newCandidates.isEmpty()) {
                emptyList()
            } else {
                membership.stampSongsForPlaylistInsert(
                    songs = newCandidates,
                    addedAt = nextPlaylistSongAddedAt(playlist, now, newCandidates.size)
                )
            }
            if (removed.isNotEmpty()) {
                syncMutation += membership.buildPlaylistSongDeletionMutation(playlist.id, removed, now)
            }
            if (stampedAdds.isNotEmpty()) {
                syncMutation += membership.buildPlaylistSongDeletionRemoval(playlist.id, stampedAdds)
            }
            added = stampedAdds
            removedCount = removed.size
            playlist.copy(
                songs = if (stampedAdds.isEmpty()) remaining else mergeNewSongsFirst(remaining, stampedAdds),
                modifiedAt = now,
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            )
        }
        if (added.isNotEmpty()) beforeAdding(added)
        val membershipChanged = added.isNotEmpty() || removedCount > 0
        if (membershipChanged || subtitlesByKey.isNotEmpty()) {
            val publish: suspend () -> Unit = {
                publication.publishLocked(updated, triggerSync = membershipChanged, syncMutation = syncMutation)
            }
            if (currentCoroutineContext()[LocalPlaylistHistoryHint] != null) {
                publish()
            } else {
                withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.SYNC_SOURCES, publish)
            }
        }
        return added.size to removedCount
    }

    /** [reservedNames] 是同一批次里已经分配出去、还没写入的名字（小写），批量恢复时避免彼此重名 */
    fun sanitizePlaylistName(
        name: String,
        excludedPlaylistId: Long? = null,
        reservedNames: Set<String> = emptySet()
    ): String {
        val defaultName = context.getString(CoreCommonR.string.playlist_create)
        // 限制歌单名长度，保证重名处理时也不会超出最大字数
        val base = name.trim().ifBlank { defaultName }.take(PLAYLIST_NAME_LIMIT)
        val occupiedNames = state.playlists.value
            .asSequence()
            .filter { playlist -> excludedPlaylistId == null || playlist.id != excludedPlaylistId }
            .map { it.name.lowercase() }
            .toSet() + reservedNames

        var candidate = base
        var index = 2
        while (
            SystemLocalPlaylists.matchesReservedName(candidate, context) ||
            candidate.lowercase() in occupiedNames
        ) {
            val suffix = "_$index"
            val allowed = (PLAYLIST_NAME_LIMIT - suffix.length).coerceAtLeast(0)
            candidate = (base.take(allowed) + suffix).take(PLAYLIST_NAME_LIMIT)
            index++
        }
        return candidate
    }

    suspend fun createPlaylistWithSongs(
        name: String,
        songs: List<SongItem>,
        hydrateLocalMetadata: Boolean,
        preserveScannedSourceAddedAt: Boolean = false
    ): LocalPlaylist {
        return withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val distinctSongs = distinctPlaylistSongs(
                membership.stampSongsForPlaylistInsert(
                    songs = metadata.hydrateLocalSongsForPersistence(songs, hydrateLocalMetadata),
                    addedAt = now,
                    preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
                )
            )
            bootstrap.commitPlaylistMutation {
                val list = state.playlists.value.toMutableList()
                val playlist = LocalPlaylist(
                    id = nextPlaylistId(list),
                    name = sanitizePlaylistName(name),
                    songs = distinctSongs,
                    modifiedAt = now,
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
                list.add(playlist)
                publication.publishLocked(list)
                playlist
            }
        }
    }

    suspend fun addSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>,
        hydrateLocalMetadata: Boolean,
        includeLocalMetadataFallback: Boolean = false,
        preserveScannedSourceAddedAt: Boolean = false
    ): LocalPlaylistSongAddResult {
        return withContext(Dispatchers.IO) {
            if (songs.isEmpty()) return@withContext LocalPlaylistSongAddResult(emptyList())
            val now = System.currentTimeMillis()
            val hydratedSongs = metadata.hydrateLocalSongsForPersistence(songs, hydrateLocalMetadata)
            bootstrap.commitPlaylistMutation {
                LocalPlaylistSongAddResult(
                    addedSongs = addStampedSongsToPlaylistLocked(
                        playlistId = playlistId,
                        songs = hydratedSongs,
                        now = now,
                        includeLocalMetadataFallback = includeLocalMetadataFallback,
                        preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
                    )
                )
            }
        }
    }

    private suspend fun addStampedSongsToPlaylistLocked(
        playlistId: Long,
        songs: List<SongItem>,
        now: Long,
        includeLocalMetadataFallback: Boolean = false,
        preserveScannedSourceAddedAt: Boolean = false
    ): List<SongItem> {
        if (songs.isEmpty()) {
            return emptyList()
        }

        var addedSongs = emptyList<SongItem>()
        var syncMutation = LocalPlaylistSyncMutation()
        val updated = state.playlists.value.map { playlist ->
            if (playlist.id != playlistId) return@map playlist
            if (isLocalFilesPlaylist(context, playlist.id, playlist.name)) {
                return@map playlist
            }

            val scannedMetadata = if (preserveScannedSourceAddedAt) {
                mergeScannedMetadataIntoExistingSongs(playlist, songs, now)
            } else {
                ScannedPlaylistMetadataMerge(playlist.songs)
            }
            val existingSongs = scannedMetadata.songs
            syncMutation += scannedMetadata.syncMutation
            val newSongs = filterNewSongs(
                existingSongs = existingSongs,
                candidates = songs,
                includeLocalMetadataFallback = includeLocalMetadataFallback
            )
            if (newSongs.isEmpty()) {
                if (existingSongs == playlist.songs) playlist else playlist.copy(
                    songs = existingSongs,
                    modifiedAt = if (scannedMetadata.syncMutation.isEmpty) playlist.modifiedAt else now,
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
            } else {
                val toAdd = membership.stampSongsForPlaylistInsert(
                    songs = newSongs,
                    addedAt = nextPlaylistSongAddedAt(playlist, now, newSongs.size),
                    preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
                )
                addedSongs = toAdd
                syncMutation += membership.buildPlaylistSongDeletionRemoval(playlist.id, toAdd)
                playlist.copy(
                    songs = mergeNewSongsFirst(existingSongs, toAdd),
                    modifiedAt = now,
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
            }
        }
        logAddResult(playlistId, songs.size, addedSongs.size)
        publication.publishLocked(updated, syncMutation = syncMutation)
        val hint = currentCoroutineContext()[LocalPlaylistHistoryHint]
        if (addedSongs.isNotEmpty() && !preserveScannedSourceAddedAt && hint?.fromSync != true &&
            (hint == null || hint.action == LocalPlaylistHistoryAction.ADD_SONGS)
        ) {
            runCatching { NeteaseLinkRecords.get(context).record(playlistId, committedSongs(playlistId, addedSongs)) }
                .logFailure("LocalPlaylistRepo") { "Could not queue the NetEase playlist addition" }
        }
        return addedSongs
    }

    /** 已下载的歌写进歌单时换成了在线的那首，要按写进去的样子登记，不然会当成本地文件跳过 */
    private fun committedSongs(playlistId: Long, added: List<SongItem>): List<SongItem> {
        val tokens = added.flatMapTo(HashSet()) { it.syncMembershipTokens.orEmpty() }
        val songs = state.playlists.value.firstOrNull { it.id == playlistId }?.songs.orEmpty()
        return songs.filter { song -> song.syncMembershipTokens.orEmpty().any(tokens::contains) }
    }

    private suspend fun addSongsToLocalFilesPlaylistWithResult(
        songs: List<SongItem>,
        hydrateLocalMetadata: Boolean,
        preserveScannedSourceAddedAt: Boolean = false
    ): LocalPlaylistSongAddResult {
        return withContext(Dispatchers.IO) {
            if (songs.isEmpty()) return@withContext LocalPlaylistSongAddResult(emptyList())
            val now = System.currentTimeMillis()
            val hydratedSongs = metadata.hydrateLocalSongsForPersistence(songs, hydrateLocalMetadata)
            bootstrap.commitPlaylistMutation {
                var addedSongs = emptyList<SongItem>()
                var syncMutation = LocalPlaylistSyncMutation()
                val updated = state.playlists.value.map { playlist ->
                    if (!isLocalFilesPlaylist(context, playlist.id, playlist.name)) {
                        return@map playlist
                    }

                    val scannedMetadata = if (preserveScannedSourceAddedAt) {
                        mergeScannedMetadataIntoExistingSongs(playlist, hydratedSongs, now)
                    } else {
                        ScannedPlaylistMetadataMerge(playlist.songs)
                    }
                    val existingSongs = scannedMetadata.songs
                    syncMutation += scannedMetadata.syncMutation
                    val newSongs = filterNewSongs(
                        existingSongs = existingSongs,
                        candidates = hydratedSongs,
                        includeLocalMetadataFallback = true
                    )
                    if (newSongs.isEmpty()) {
                        if (existingSongs == playlist.songs) playlist else playlist.copy(
                            songs = existingSongs,
                            modifiedAt = now,
                            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                        )
                    } else {
                        val toAdd = membership.stampSongsForPlaylistInsert(
                            songs = newSongs,
                            addedAt = nextPlaylistSongAddedAt(playlist, now, newSongs.size),
                            preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
                        )
                        addedSongs = toAdd
                        // 扫描结果已经按用户看到的顺序排列，新歌置于歌单最前
                        // 既保留批次顺序，也不重排用户已经手动调整的旧歌
                        val normalizedSongs = mergeNewSongsFirst(existingSongs, toAdd)
                        playlist.copy(
                            songs = normalizedSongs.toMutableList(),
                            modifiedAt = now,
                            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                        )
                    }
                }
                logAddResult(LocalFilesPlaylist.SYSTEM_ID, hydratedSongs.size, addedSongs.size)
                publication.publishLocked(updated, syncMutation = syncMutation)
                LocalPlaylistSongAddResult(addedSongs)
            }
        }
    }

    // 提交日志只在歌单有变化时才有，全部重复或歌单不存在时只能从这里看出为什么没加进去
    private fun logAddResult(playlistId: Long, requested: Int, added: Int) {
        val found = state.playlists.value.any { it.id == playlistId }
        NPLogger.d("LocalPlaylistRepo", "Add songs: playlist=$playlistId, found=$found, requested=$requested, added=$added, duplicates=${requested - added}")
    }

    private fun logStaleReorder(playlistId: Long) =
        NPLogger.w("LocalPlaylistRepo", "Song order not saved, the playlist changed since the preview: playlist=$playlistId")

    private fun logRestoreRejected(restored: Boolean, what: String) {
        if (!restored) NPLogger.w("LocalPlaylistRepo", "Restore rejected, the target changed since the deletion: $what")
    }

    private fun mergeScannedMetadataIntoExistingSongs(
        playlist: LocalPlaylist,
        scannedSongs: List<SongItem>,
        now: Long
    ): ScannedPlaylistMetadataMerge {
        if (playlist.songs.isEmpty() || scannedSongs.isEmpty()) {
            return ScannedPlaylistMetadataMerge(playlist.songs.toMutableList())
        }
        val scannedSongIndex = SongMatchIndex(
            songs = scannedSongs,
            includeLocalMetadataFallback = true
        )
        val refreshed = mediaStoreReferenceUpdates(playlist.songs, scannedSongIndex.mediaStoreByPath)
        var syncMutation = LocalPlaylistSyncMutation()
        val songs = playlist.songs.mapIndexedTo(mutableListOf()) existingSong@{ index, existingSong ->
            refreshed[index]?.let { updated ->
                return@existingSong updated.copy(explicitLocalSourceReference = updated.mediaUri)
            }
            val scannedSong = scannedSongIndex.firstMatch(existingSong)
                ?: return@existingSong existingSong
            val metadataUpdate = metadata.prepareFavoriteMetadataMembership(
                playlist = playlist,
                currentSong = existingSong,
                mergedSong = mergeSongMetadataForPersistence(
                    existingSong,
                    scannedSong,
                    allowScannedSourceReplacement = true
                ),
                triggerSync = false,
                now = now
            )
            syncMutation += metadataUpdate.syncMutation
            metadataUpdate.song
        }
        return ScannedPlaylistMetadataMerge(songs, syncMutation)
    }
}

internal fun hasRestoreConflict(current: List<SongItem>, restoring: List<LocalPlaylistSongDeleteResult>): Boolean {
    val existing = SongDuplicateIndex(includeLocalMetadataFallback = false)
    current.forEach(existing::add)
    return restoring.any { existing.contains(it.song) }
}

internal fun mergeRestoredSongs(
    current: List<SongItem>,
    sorted: List<LocalPlaylistSongDeleteResult>,
    renewed: List<SongItem>
): MutableList<SongItem> {
    val merged = ArrayList<SongItem>(current.size + sorted.size)
    val remaining = current.iterator()
    // 相同位置后插入的歌排在前面，等下一个位置确定后再输出这段
    val pending = ArrayDeque<SongItem>()
    sorted.forEachIndexed { index, result ->
        while (merged.size < result.index && (pending.isNotEmpty() || remaining.hasNext())) {
            merged.add(pending.removeFirstOrNull() ?: remaining.next())
        }
        pending.addFirst(renewed[index])
    }
    merged.addAll(pending)
    remaining.forEach { merged.add(it) }
    return merged
}

internal data class ScannedPlaylistMetadataMerge(
    val songs: MutableList<SongItem>,
    val syncMutation: LocalPlaylistSyncMutation = LocalPlaylistSyncMutation()
)
