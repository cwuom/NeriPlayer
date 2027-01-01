package moe.ouom.neriplayer.data.local.playlist.editing

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongCoverMetadataResult
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongDurationMetadata
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongMetadata
import moe.ouom.neriplayer.data.local.audioimport.withEditsSince
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsOf
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongTextMetadata
import moe.ouom.neriplayer.data.local.audioimport.hydrateScannedSongRawIdentity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.inspection.inspectAudioTrackInfo
import moe.ouom.neriplayer.data.local.media.inspection.queryMediaStoreDurationRows
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.local.media.source.mediaStoreAudioUri
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.SongMetadataUpdate
import moe.ouom.neriplayer.data.local.playlist.SongMetadataUpdateIndex
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistBootstrap
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistPublication
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.nextLyricSyncRevision
import moe.ouom.neriplayer.data.model.sync.normalizedSyncCausalTokens
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.mapping.fromSongItemOrNull
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.lyrics.offset.rebaseLyricUserOffsetMs
import moe.ouom.neriplayer.lyrics.offset.shouldRebaseLyricOffsetForSource

private const val TAG = "LocalPlaylistRepo"
private const val LOCAL_METADATA_HYDRATE_BATCH_SIZE = 48
private const val LOCAL_METADATA_REFRESH_BATCH_SIZE = 48
private const val LOCAL_METADATA_REFRESH_PARALLELISM = 4
private const val LOCAL_DURATION_REFRESH_BATCH_SIZE = 64
private const val LOCAL_DURATION_REFRESH_PARALLELISM = 16

internal class LocalPlaylistMetadata(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val bootstrap: LocalPlaylistBootstrap,
    private val publication: LocalPlaylistPublication,
    private val membership: LocalPlaylistMembership,
    lazySyncStorage: Lazy<SecureTokenStorage>
) {
    private val syncStorage by lazySyncStorage

    /** 只用本机已有的网易云详情补空缺。查询不占提交锁，写回前重新核对成员和来源。 */
    suspend fun fillMissingFavoriteSubtitles(
        lookup: suspend (Set<Long>) -> Map<Long, String>
    ) = withContext(Dispatchers.IO) {
        bootstrap.requireInitialized()
        val favorites = FavoritesPlaylist.firstOrNull(state.playlists.value, context) ?: return@withContext
        val ids = favorites.songs.asSequence().filter { it.subtitle.isNullOrBlank() }
            .mapNotNull(FavoritesPlaylist::originalNeteaseSongId).toSet()
        if (ids.isEmpty()) return@withContext
        val subtitles = lookup(ids).filterValues(String::isNotBlank)
        if (subtitles.isEmpty()) return@withContext
        bootstrap.commitPlaylistMutation {
            val current = state.playlists.value
            val updated = current.map { playlist ->
                if (playlist.id == favorites.id) playlist.withFavoriteSubtitles(subtitles) else playlist
            }
            if (current != updated) publication.publishLocked(updated, triggerSync = false)
        }
    }

    private fun LocalPlaylist.withFavoriteSubtitles(subtitles: Map<Long, String>): LocalPlaylist {
        val updated = songs.mapTo(mutableListOf()) { song ->
            if (!song.subtitle.isNullOrBlank()) return@mapTo song
            val id = FavoritesPlaylist.originalNeteaseSongId(song) ?: return@mapTo song
            subtitles[id]?.let { song.copy(subtitle = it) } ?: song
        }
        return copy(songs = updated)
    }

    suspend fun refreshScannedLocalSongMetadata(
        songs: List<SongItem>,
        includeEmbeddedAssets: Boolean = false,
        includeLyricContents: Boolean = false,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        withContext(Dispatchers.IO) {
            val candidates = distinctPlaylistSongs(
                songs = songs.filter { LocalSongSupport.isLocalSong(it, context) },
                includeLocalMetadataFallback = true
            )
            onProgress(0, candidates.size)
            if (candidates.isEmpty()) {
                return@withContext
            }

            val refreshDispatcher = Dispatchers.IO.limitedParallelism(LOCAL_METADATA_REFRESH_PARALLELISM)
            var processedCount = 0
            val allUpdates = ArrayList<SongMetadataUpdate>()
            val refreshStartedAt = SystemClock.elapsedRealtime()
            candidates.chunked(LOCAL_METADATA_REFRESH_BATCH_SIZE).forEach { batch ->
                val batchStartedAt = SystemClock.elapsedRealtime()
                val updates = coroutineScope {
                    batch.map { originalSong ->
                        async(refreshDispatcher) {
                            when {
                                includeEmbeddedAssets -> SongMetadataUpdate(
                                    originalSong = originalSong,
                                    newSongInfo =
                                        hydrateLocalSongMetadata(context, originalSong)
                                            .withMatchedLyricsOf(originalSong)
                                )
                                includeLyricContents -> SongMetadataUpdate(
                                    originalSong = originalSong,
                                    newSongInfo = hydrateLocalSongTextMetadata(
                                        context,
                                        originalSong
                                    )
                                )
                                else -> hydrateLocalSongCoverMetadataResult(context, originalSong)
                                    .let { result ->
                                        SongMetadataUpdate(
                                            originalSong = originalSong,
                                            newSongInfo = result.song,
                                            clearCoverUrl = result.clearCoverUrl,
                                            clearOriginalCoverUrl = result.clearOriginalCoverUrl
                                        )
                                    }
                            }
                        }
                    }.awaitAll()
                }.filter { update ->
                    update.newSongInfo != update.originalSong
                }
                allUpdates += updates
                processedCount += batch.size
                onProgress(processedCount, candidates.size)
                NPLogger.d(
                    "LocalPlaylistRepo",
                    "本地扫描后台批次完成: processed=$processedCount/${candidates.size}, " +
                        "updates=${updates.size}, elapsed=" +
                        "${SystemClock.elapsedRealtime() - batchStartedAt}ms"
                )
            }
            applySongMetadataUpdates(allUpdates)
            NPLogger.d(
                "LocalPlaylistRepo",
                "本地扫描后台刷新完成: candidates=${candidates.size}, " +
                    "updates=${allUpdates.size}, elapsed=" +
                    "${SystemClock.elapsedRealtime() - refreshStartedAt}ms"
            )
        }
    }

    suspend fun refreshMissingLocalSongDurations(
        songs: List<SongItem>,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        withContext(Dispatchers.IO) {
            val candidates = distinctPlaylistSongs(
                songs = songs.filter {
                    it.durationMs <= 0L && LocalSongSupport.isLocalSong(it, context)
                },
                includeLocalMetadataFallback = true
            ).filter { song ->
                song.localFilePath?.isNotBlank() == true ||
                    song.mediaUri?.let { reference ->
                        reference.startsWith("content://", ignoreCase = true) ||
                            reference.startsWith("file://", ignoreCase = true) ||
                            reference.startsWith("/")
                    } == true
            }
            onProgress(0, candidates.size)
            if (candidates.isEmpty()) return@withContext

            val dispatcher = Dispatchers.IO.limitedParallelism(
                LOCAL_DURATION_REFRESH_PARALLELISM
            )
            val expectedPaths = mediaStorePaths(candidates)
            val rows = queryMediaStoreDurationRows(
                context = context,
                sources = candidates.mapNotNull { it.localMediaUri() },
                expectedPaths = expectedPaths
            )
            val updates = ArrayList<Pair<SongItem, SongItem>>(candidates.size)
            var processed = 0
            candidates.chunked(LOCAL_DURATION_REFRESH_BATCH_SIZE).forEach { batch ->
                updates += coroutineScope {
                    batch.map { originalSong ->
                        async(dispatcher) {
                            originalSong to originalSong.withDurationFrom(rows, expectedPaths)
                        }
                    }.awaitAll()
                }.filter { (originalSong, hydratedSong) ->
                    hydratedSong != originalSong
                }
                processed += batch.size
                onProgress(processed, candidates.size)
            }
            applySongDurationUpdates(updates)
        }
    }

    private fun mediaStorePaths(songs: List<SongItem>): Map<String, String> = buildMap {
        for (song in songs) {
            val source = song.mediaStoreAudioUri() ?: continue
            val path = ResolvedLocalMediaSource.absoluteLocalFile(song.localFilePath)?.path ?: continue
            putIfAbsent(source, path)
        }
    }

    private fun SongItem.withDurationFrom(rows: Map<String, Long?>, paths: Map<String, String>): SongItem {
        val uri = localMediaUri() ?: return this
        val source = uri.toString()
        val expected = paths[source]
        if (expected != null && expected != ResolvedLocalMediaSource.absoluteLocalFile(localFilePath)?.path) return this
        val duration = rows[source]
        if (duration == null) {
            // 冲突或缺少原路径的证据时，逐首重查旧编号会拿到其他文件的时长
            if (source in rows || expected != null) return this
            return hydrateLocalSongDurationMetadata(context, this)
        }
        if (duration > 0L) return copy(durationMs = duration)
        // 路径匹配只能确认歌曲身份，分区存储下可能只有媒体库地址能打开
        val measured = inspectAudioTrackInfo(context, uri)?.durationMs
            ?: expected?.let { inspectAudioTrackInfo(context, Uri.fromFile(File(it)))?.durationMs }
            ?: return this
        return copy(durationMs = measured)
    }

    /** 每一对是改之前和改之后的样子 */
    suspend fun updateSongsMetadata(updates: List<Pair<SongItem, SongItem>>, triggerSync: Boolean) {
        withContext(Dispatchers.IO) {
            recordLyricSyncStates(updates.map { it.second })
            bootstrap.commitPlaylistMutation {
                val now = System.currentTimeMillis()
                var changed = false
                var syncMutation = LocalPlaylistSyncMutation()
                val updated = state.playlists.value.map { playlist ->
                    val edited = withSongsUpdated(playlist, updates, triggerSync, now) ?: return@map playlist
                    changed = true
                    syncMutation += edited.syncMutation
                    edited.playlist
                }
                if (!changed) {
                    if (triggerSync) {
                        NPLogger.d(TAG, "Edited song info matches no playlist entry or is unchanged: songs=${updates.map { it.first.id }}")
                    }
                    return@commitPlaylistMutation
                }
                // 普通自动补全不唤醒同步，首次建立收藏关联由同批成员变更推进同步
                publication.publishLocked(
                    playlists = updated,
                    triggerSync = triggerSync,
                    markLocalMutation = triggerSync,
                    syncMutation = syncMutation
                )
            }
        }
    }

    private class EditedPlaylist(val playlist: LocalPlaylist, val syncMutation: LocalPlaylistSyncMutation)

    /** 这个歌单里没有这些歌，或者改完还是一样时返回 null */
    private fun withSongsUpdated(
        playlist: LocalPlaylist,
        updates: List<Pair<SongItem, SongItem>>,
        triggerSync: Boolean,
        now: Long
    ): EditedPlaylist? {
        val positions = SongPositions(playlist.songs)
        val songs = playlist.songs.toMutableList()
        var changed = false
        var syncMutation = LocalPlaylistSyncMutation()
        for ((originalSong, newSongInfo) in updates) {
            val position = positions.of(originalSong) ?: continue
            val currentSong = songs[position]
            val update = prepareFavoriteMetadataMembership(
                playlist = playlist,
                currentSong = currentSong,
                mergedSong = mergeSongMetadataForPersistence(currentSong, SongLabels.original(newSongInfo)),
                triggerSync = triggerSync,
                now = now
            )
            if (currentSong == update.song) continue
            changed = true
            syncMutation += update.syncMutation
            saveCoverMapping(context, update.song)
            songs[position] = update.song
        }
        if (!changed) return null
        val edited = playlist.copy(
            songs = songs,
            modifiedAt = if (triggerSync || !syncMutation.isEmpty) now else playlist.modifiedAt,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
        return EditedPlaylist(edited, syncMutation)
    }

    suspend fun recordLyricSyncStates(songs: List<SongItem>) {
        val edited = songs.filter { it.lyricSyncEdited != null && it.lyricSyncRevision > 0L }
        if (edited.isEmpty()) return
        withContext(Dispatchers.IO) {
            val records = edited.mapNotNull { SyncSong.fromSongItemOrNull(SongLabels.original(it), context) }
            if (records.isNotEmpty()) syncStorage.recordLyricOverrides(records)
        }
    }

    suspend fun nextUserLyricSyncRevisions(songs: List<SongItem>): List<Long> = withContext(Dispatchers.IO) {
        val keys = songs.map { SyncSong.fromSongItemOrNull(it, context)?.stableKey() }
        val known = if (keys.all { it == null }) emptyMap() else {
            syncStorage.getLyricOverrides().associate { it.stableKey() to it.lyricSyncRevision }
        }
        val now = System.currentTimeMillis()
        songs.zip(keys) { song, key -> nextLyricSyncRevision(maxOf(song.lyricSyncRevision, known[key] ?: 0L), now) }
    }

    suspend fun rebaseLyricOffsetsForSource(
        targetSource: MusicPlatform,
        previousDefaultOffsetMs: Long,
        newDefaultOffsetMs: Long
    ) {
        if (previousDefaultOffsetMs == newDefaultOffsetMs) {
            return
        }
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val modifiedAt = System.currentTimeMillis()
                var changed = false
                val updated = state.playlists.value.map { playlist ->
                    var playlistChanged = false
                    val updatedSongs = playlist.songs.map { song ->
                        if (
                            shouldRebaseLyricOffsetForSource(
                                lyricSource = song.matchedLyricSource,
                                targetSource = targetSource,
                                userOffsetMs = song.userLyricOffsetMs
                            )
                        ) {
                            changed = true
                            playlistChanged = true
                            song.copy(
                                userLyricOffsetMs = rebaseLyricUserOffsetMs(
                                    userOffsetMs = song.userLyricOffsetMs,
                                    previousDefaultOffsetMs = previousDefaultOffsetMs,
                                    newDefaultOffsetMs = newDefaultOffsetMs
                                )
                            )
                        } else {
                            song
                        }
                    }
                    if (!playlistChanged) {
                        playlist
                    } else {
                        playlist.copy(
                            songs = updatedSongs.toMutableList(),
                            modifiedAt = modifiedAt,
                            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                        )
                    }
                }
                if (changed) {
                    publication.publishLocked(
                        playlists = updated,
                        triggerSync = true,
                        markLocalMutation = true
                    )
                }
            }
        }
    }

    suspend fun hydrateLocalSongsForPersistence(
        songs: List<SongItem>,
        hydrateLocalMetadata: Boolean = true
    ): List<SongItem> {
        if (!hydrateLocalMetadata) {
            return songs
        }
        if (songs.none { LocalSongSupport.isLocalSong(it, context) }) {
            return songs
        }

        return coroutineScope {
            val hydrateDispatcher = Dispatchers.IO.limitedParallelism(4)
            val hydrated = ArrayList<SongItem>(songs.size)
            // 大歌单按批次调度，避免数万首歌曲同时保留 Deferred 和结果对象
            songs.chunked(LOCAL_METADATA_HYDRATE_BATCH_SIZE).forEach { batch ->
                hydrated += batch.map { song ->
                    async(hydrateDispatcher) {
                        hydrateLocalSongMetadata(context, song)
                    }
                }.awaitAll()
            }
            hydrated
        }
    }

    suspend fun hydrateScannedSongIdentitiesForPersistence(
        songs: List<SongItem>
    ): List<SongItem> = withContext(Dispatchers.IO) {
        if (songs.none { LocalSongSupport.isLocalSong(it, context) }) return@withContext songs
        // 导入会取消预览补全，这里只补原始身份，避免把错误快照留在歌单
        coroutineScope {
            val identityDispatcher = Dispatchers.IO.limitedParallelism(4)
            val hydrated = ArrayList<SongItem>(songs.size)
            songs.chunked(LOCAL_METADATA_HYDRATE_BATCH_SIZE).forEach { batch ->
                hydrated += batch.map { song ->
                    async(identityDispatcher) {
                        if (LocalSongSupport.isLocalSong(song, context)) {
                            val hydratedSong = hydrateScannedSongRawIdentity(context, song)
                            val selectedReference = preferredLocalMediaReference(
                                hydratedSong.localFilePath, hydratedSong.mediaUri
                            )?.takeIf(LocalSongSupport::isLocalMediaUri)
                            hydratedSong.copy(explicitLocalSourceReference = selectedReference)
                        } else {
                            song
                        }
                    }
                }.awaitAll()
            }
            hydrated
        }
    }

    suspend fun applySongMetadataUpdates(updates: List<SongMetadataUpdate>) {
        if (updates.isEmpty()) {
            return
        }

        bootstrap.commitPlaylistMutation {
            val updateIndex = SongMetadataUpdateIndex(updates)
            val now = System.currentTimeMillis()
            var changed = false
            var syncMutation = LocalPlaylistSyncMutation()
            val updated = state.playlists.value.map { playlist ->
                var playlistChanged = false
                var modifiedAt = playlist.modifiedAt
                val refreshedSongs = playlist.songs.map { currentSong ->
                    val update = updateIndex.find(currentSong) ?: return@map currentSong
                    val metadataUpdate = prepareFavoriteMetadataMembership(
                        playlist = playlist,
                        currentSong = currentSong,
                        mergedSong = mergeSongMetadataForPersistence(
                            currentSong = currentSong,
                            newSongInfo = update.newSongInfo.withEditsSince(update.originalSong, currentSong),
                            clearCoverUrl = update.clearCoverUrl,
                            clearOriginalCoverUrl = update.clearOriginalCoverUrl
                        ),
                        triggerSync = false,
                        now = now
                    )
                    val mergedSongInfo = metadataUpdate.song
                    if (currentSong == mergedSongInfo) {
                        currentSong
                    } else {
                        syncMutation += metadataUpdate.syncMutation
                        if (!metadataUpdate.syncMutation.isEmpty) modifiedAt = now
                        saveCoverMapping(context, mergedSongInfo)
                        changed = true
                        playlistChanged = true
                        mergedSongInfo
                    }
                }.toMutableList()

                if (playlistChanged) {
                    playlist.copy(
                        songs = refreshedSongs,
                        modifiedAt = modifiedAt,
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                } else {
                    playlist
                }
            }

            if (changed) {
                publication.publishLocked(
                    playlists = updated,
                    triggerSync = false,
                    markLocalMutation = false,
                    syncMutation = syncMutation
                )
            }
        }
    }

    fun prepareFavoriteMetadataMembership(
        playlist: LocalPlaylist,
        currentSong: SongItem,
        mergedSong: SongItem,
        triggerSync: Boolean,
        now: Long
    ): FavoriteMetadataMembershipUpdate {
        if (!FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
            return FavoriteMetadataMembershipUpdate(mergedSong)
        }
        val previousIdentity = FavoritesPlaylist.toSyncableSongOrNull(currentSong, context)?.identity()
        val nextIdentity = FavoritesPlaylist.toSyncableSongOrNull(mergedSong, context)?.identity()
        if (previousIdentity == nextIdentity) {
            return FavoriteMetadataMembershipUpdate(mergedSong)
        }
        if (!triggerSync && previousIdentity != null) {
            // 自动补全可以刷新文本，但不能静默替换已经收藏的远端成员
            return FavoriteMetadataMembershipUpdate(mergedSong.copy(
                matchedLyricSource = currentSong.matchedLyricSource,
                matchedSongId = currentSong.matchedSongId
            ))
        }

        val updatedSong = if (nextIdentity == null) mergedSong else {
            membership.renewSongsForPlaylistRestore(listOf(mergedSong)).single()
        }
        return FavoriteMetadataMembershipUpdate(
            song = updatedSong,
            syncMutation = membership.buildPlaylistSongDeletionMutation(playlist.id, listOf(currentSong), now) +
                membership.buildPlaylistSongDeletionRemoval(playlist.id, listOf(updatedSong))
        )
    }

    private fun SongItem.canUseDurationFrom(other: SongItem): Boolean {
        if (mediaStoreAudioUri() == null && other.mediaStoreAudioUri() == null) return true
        val path = ResolvedLocalMediaSource.absoluteLocalFile(localFilePath)
        val otherPath = ResolvedLocalMediaSource.absoluteLocalFile(other.localFilePath)
        if (path != null || otherPath != null) return path == otherPath
        return mediaUri == other.mediaUri
    }

    suspend fun applySongDurationUpdates(updates: List<Pair<SongItem, SongItem>>) {
        if (updates.isEmpty()) return

        bootstrap.commitPlaylistMutation {
            val updateIndex = SongMetadataUpdateIndex(
                updates.map { (originalSong, hydratedSong) ->
                    SongMetadataUpdate(
                        originalSong = originalSong,
                        newSongInfo = hydratedSong
                    )
                }
            )
            var changed = false
            val updated = state.playlists.value.map { playlist ->
                var playlistChanged = false
                val refreshedSongs = playlist.songs.map { currentSong ->
                    val hydratedSong = updateIndex.find(currentSong)?.newSongInfo ?: return@map currentSong
                    if (!currentSong.canUseDurationFrom(hydratedSong)) return@map currentSong
                    val durationMs = hydratedSong.durationMs
                        .takeIf { it > 0L && currentSong.durationMs <= 0L }
                        ?: return@map currentSong
                    changed = true
                    playlistChanged = true
                    currentSong.copy(durationMs = durationMs)
                }.toMutableList()
                if (playlistChanged) {
                    playlist.copy(
                        songs = refreshedSongs,
                        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                    )
                } else {
                    playlist
                }
            }
            if (changed) {
                publication.publishLocked(
                    playlists = updated,
                    triggerSync = false,
                    markLocalMutation = false
                )
            }
        }
    }

    fun mergeExternalPlaylists(
        playlists: List<LocalPlaylist>,
        preserveExplicitLocalSources: Boolean = false
    ): MutableList<LocalPlaylist> {
        val current = state.playlists.value
        val preservedLocalFiles = LocalFilesPlaylist.firstOrNull(current, context)
        val sourcePlaylists = if (preserveExplicitLocalSources) current.associateBy { it.id } else emptyMap()
        return playlists
            .filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) }
            .map { playlist ->
                val existing = sourcePlaylists[playlist.id] ?: return@map playlist
                preserveSyncedLocalSources(playlist, existing)
            }
            .toMutableList()
            .apply { preservedLocalFiles?.let(::add) }
    }
}

internal data class FavoriteMetadataMembershipUpdate(
    val song: SongItem,
    val syncMutation: LocalPlaylistSyncMutation = LocalPlaylistSyncMutation()
)

private fun SongItem.subtitleWithFallback(other: SongItem): String? {
    if (!subtitle.isNullOrBlank()) return subtitle
    return other.subtitle?.takeIf { it.isNotBlank() && sameIdentityAs(other) }
}

internal fun mergeSongMetadataForPersistence(
    currentSong: SongItem,
    newSongInfo: SongItem,
    clearCoverUrl: Boolean = false,
    clearOriginalCoverUrl: Boolean = false,
    allowScannedSourceReplacement: Boolean = false
): SongItem {
    val currentExplicitReference = currentSong.validExplicitLocalSourceReference()
    val updatedExplicitReference = newSongInfo.validExplicitLocalSourceReference()
    val updatedPlaybackReference = preferredLocalMediaReference(newSongInfo.localFilePath, newSongInfo.mediaUri)
    val replacesUnmarkedSource = allowScannedSourceReplacement && updatedExplicitReference != null &&
        currentExplicitReference == null && currentSong.sameIdentityAs(newSongInfo)
    val restoreEmptyBaseCover = newSongInfo.originalCoverUrl == "" && newSongInfo.coverUrl == null
    val mergedSong = newSongInfo.copy(
        subtitle = newSongInfo.subtitleWithFallback(currentSong),
        explicitLocalSourceReference = updatedExplicitReference
            ?: currentExplicitReference?.takeIf { it == updatedPlaybackReference },
        addedAt = currentSong.addedAt,
        sourceModifiedAtMs = currentSong.sourceModifiedAtMs ?: newSongInfo.sourceModifiedAtMs,
        logicalCreatedAtMs = currentSong.logicalCreatedAtMs
            ?: newSongInfo.logicalCreatedAtMs,
        createdAtSource = currentSong.createdAtSource
            ?: newSongInfo.createdAtSource,
        createdAtConfidence = currentSong.createdAtConfidence
            ?: newSongInfo.createdAtConfidence,
        membershipAddedAtMs = currentSong.membershipAddedAtMs
            ?: newSongInfo.membershipAddedAtMs,
        coverUrl = if (clearCoverUrl || restoreEmptyBaseCover) {
            null
        } else {
            newSongInfo.coverUrl.takeIf { !it.isNullOrBlank() }
                ?: currentSong.coverUrl
        },
        originalCoverUrl = if (clearOriginalCoverUrl) {
            null
        } else {
            newSongInfo.originalCoverUrl.takeIf { it == "" || !it.isNullOrBlank() }
                ?: currentSong.originalCoverUrl
                ?: currentSong.coverUrl.takeUnless { clearCoverUrl }
        },
        syncMembershipTokens = currentSong.syncMembershipTokens.normalizedSyncCausalTokens()
    )
    if (replacesUnmarkedSource || !shouldPreserveEntryPlaybackSource(currentSong, newSongInfo)) {
        return mergedSong
    }

    // 下载副本可共享远端身份，但文件引用只能由下载副本持有
    return mergedSong.copy(
        id = currentSong.id,
        name = currentSong.name,
        artist = currentSong.artist,
        album = currentSong.album,
        albumId = currentSong.albumId,
        durationMs = currentSong.durationMs,
        coverUrl = currentSong.coverUrl.takeUnless { clearCoverUrl },
        originalName = currentSong.originalName,
        originalArtist = currentSong.originalArtist,
        originalCoverUrl = if (clearOriginalCoverUrl) {
            null
        } else {
            currentSong.originalCoverUrl ?: currentSong.coverUrl.takeUnless { clearCoverUrl }
        },
        mediaUri = currentSong.mediaUri,
        localFileName = currentSong.localFileName,
        localFilePath = currentSong.localFilePath,
        channelId = currentSong.channelId,
        audioId = currentSong.audioId,
        subAudioId = currentSong.subAudioId,
        playlistContextId = currentSong.playlistContextId,
        sourceStableKey = currentSong.sourceStableKey,
        explicitLocalSourceReference = currentExplicitReference,
        streamUrl = currentSong.streamUrl,
        neteaseArtists = currentSong.neteaseArtists,
        subtitle = currentSong.subtitleWithFallback(newSongInfo),
        modInfo = currentSong.modInfo
    )
}

/**
 * 播放队列或播放记录里的这一份换上 [updated] 的歌名、封面和歌词，每次都是新对象
 *
 * [updated] 可能是照着同一首歌的另一份改出来的，这一份从哪里放、本地文件在哪、有多长都不跟着变
 */
fun SongItem.withInfoFrom(updated: SongItem): SongItem {
    val isAnotherCopy = shouldPreserveEntryPlaybackSource(this, updated)
    val info = if (isAnotherCopy) mergeSongMetadataForPersistence(this, updated) else updated
    // 原始歌词是从各自的来源读出来的，还原时要用自己的，还不知道时也不能拿另一份的来充数
    val originals = if (isAnotherCopy) this else info
    return info.copy(
        subtitle = info.subtitleWithFallback(this),
        originalLyric = originals.originalLyric,
        originalTranslatedLyric = originals.originalTranslatedLyric,
        originalRomanizedLyric = originals.originalRomanizedLyric,
        durationMs = durationMs,
        mediaUri = mediaUri,
        localFileName = localFileName,
        localFilePath = localFilePath,
        channelId = channelId,
        audioId = audioId,
        subAudioId = subAudioId,
        playlistContextId = playlistContextId,
        sourceStableKey = sourceStableKey,
        explicitLocalSourceReference = explicitLocalSourceReference,
        streamUrl = streamUrl,
        addedAt = addedAt,
        membershipAddedAtMs = membershipAddedAtMs,
        syncMembershipTokens = syncMembershipTokens
    )
}

internal fun SongItem.validExplicitLocalSourceReference(): String? =
    LocalSongSupport.validExplicitLocalSourceReference(this)

internal fun shouldPreserveEntryPlaybackSource(
    currentSong: SongItem,
    newSongInfo: SongItem
): Boolean {
    val currentIsLocal = LocalSongSupport.isLocalSong(currentSong, null)
    val updatedIsLocal = LocalSongSupport.isLocalSong(newSongInfo, null)
    if (currentIsLocal != updatedIsLocal) {
        return true
    }
    if (!currentIsLocal) {
        return false
    }
    return LocalSongSupport.identityMediaReference(currentSong) !=
        LocalSongSupport.identityMediaReference(newSongInfo)
}

internal fun saveCoverMapping(context: Context, newSongInfo: SongItem) {
    runCatching {
        val mapper = CoverUrlMapper.getInstance(context)
        if (newSongInfo.coverUrl != null && newSongInfo.originalCoverUrl != null) {
            mapper.saveCoverMapping(newSongInfo.coverUrl, newSongInfo.originalCoverUrl)
        }
        if (newSongInfo.customCoverUrl != null && newSongInfo.originalCoverUrl != null) {
            mapper.saveCoverMapping(newSongInfo.customCoverUrl, newSongInfo.originalCoverUrl)
        }
    }.onFailure {
        NPLogger.e("LocalPlaylistRepo", "Failed to save cover mapping", it)
    }
}

private fun preserveSyncedLocalSources(incoming: LocalPlaylist, current: LocalPlaylist): LocalPlaylist {
    val sources = current.songs.filter { it.validExplicitLocalSourceReference() != null }
        .associateBy { it.identity() }
    if (sources.isEmpty()) return incoming
    return incoming.copy(songs = incoming.songs.map { song ->
        val source = sources[song.identity()] ?: return@map song
        // 只保留当前歌单仍在同步结果中的成员来源，远端编辑和成员顺序沿用同步结果
        song.copy(
            mediaUri = source.mediaUri,
            localFileName = source.localFileName,
            localFilePath = source.localFilePath,
            channelId = source.channelId,
            audioId = source.audioId,
            subAudioId = source.subAudioId,
            playlistContextId = source.playlistContextId,
            sourceStableKey = source.sourceStableKey,
            explicitLocalSourceReference = source.explicitLocalSourceReference,
            streamUrl = source.streamUrl
        )
    }.toMutableList())
}
