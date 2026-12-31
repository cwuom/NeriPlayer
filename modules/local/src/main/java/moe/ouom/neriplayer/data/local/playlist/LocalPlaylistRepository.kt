package moe.ouom.neriplayer.data.local.playlist

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.playlist.editing.ApplySyncedSongs
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistAddUndo
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistMembership
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistMetadata
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistOrdering
import moe.ouom.neriplayer.data.local.playlist.editing.PLAYLIST_NAME_LIMIT
import moe.ouom.neriplayer.data.local.playlist.editing.validExplicitLocalSourceReference
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteRecords
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistBootstrap
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistLegacyStorage
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistNormalization
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistOutbox
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistPublication
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistWritePolicy
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseLikeSyncPlan
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseLikeSyncResult
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseRemotePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRecorder
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRevertResult
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryReverter
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryStore
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSync
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSyncMessage

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.local.playlist/LocalPlaylistRepository
 * Updated: 2026/3/23
 */

class LocalPlaylistRepository private constructor(
    private val context: Context,
    file: File = File(context.filesDir, "local_playlists.json"),
    normalizePlaylists: (List<LocalPlaylist>) -> List<LocalPlaylist> = { playlists ->
        SystemLocalPlaylists.normalize(playlists, context)
    },
    autoSyncEnabled: Boolean = true,
    loadSynchronously: Boolean = false,
    storage: LocalPlaylistStorage = LocalPlaylistFileStorage(file, context.filesDir),
    providedSyncMutationStore: LocalPlaylistSyncMutationStore? = null,
    providedAutoSyncTrigger: (() -> Unit)? = null,
    roomStore: LocalPlaylistRoomStore? = null,
    /** 本机歌单操作记录；测试和不需要记录的实例传 null */
    val history: LocalPlaylistHistoryRecorder? = null,
    /** 记下用户点的喜欢和取消，由收藏同步写到音乐服务器 */
    serverFavorites: ServerFavoriteRecords? = null
) {
    private val neteasePlaylistSync by lazy {
        NeteasePlaylistSync(pause = { Thread.sleep(it) }) { message ->
            context.getString(
                when (message) {
                    NeteasePlaylistSyncMessage.EMPTY_SONGS -> CoreCommonR.string.local_playlist_sync_netease_empty
                    NeteasePlaylistSyncMessage.NO_SUPPORTED_SONGS -> CoreCommonR.string.local_playlist_sync_netease_no_supported
                    NeteasePlaylistSyncMessage.LOGIN_REQUIRED -> CoreCommonR.string.playback_login_required
                    NeteasePlaylistSyncMessage.ALL_SYNCED -> CoreCommonR.string.local_playlist_sync_netease_all_synced
                }
            )
        }
    }

    private val gson = Gson()
    private val state = LocalPlaylistStateStore()
    private val writePolicy = LocalPlaylistWritePolicy(roomAvailable = roomStore != null)
    private val syncStorage = lazy { SecureTokenStorage(context) }
    private val syncMutationStore = lazy {
        providedSyncMutationStore ?: SecureLocalPlaylistSyncMutationStore(syncStorage.value)
    }
    private val normalization = LocalPlaylistNormalization(context, normalizePlaylists)
    private val legacyStorage = LocalPlaylistLegacyStorage(storage, gson, writePolicy, normalization)
    private val outbox = LocalPlaylistOutbox(
        context, state, writePolicy, storage, roomStore, gson, syncStorage, syncMutationStore,
        autoSyncEnabled, providedAutoSyncTrigger
    )
    private val bootstrap = LocalPlaylistBootstrap(
        context, state, writePolicy, storage, legacyStorage, roomStore, outbox
    )
    private val publication = LocalPlaylistPublication(
        context, state, writePolicy, normalization, storage, legacyStorage, roomStore, syncMutationStore,
        outbox, autoSyncEnabled, history, serverFavorites
    )
    internal val membership = LocalPlaylistMembership(context, syncMutationStore)
    private val metadata = LocalPlaylistMetadata(context, state, bootstrap, publication, membership, syncStorage)
    private val ordering = LocalPlaylistOrdering(context, state, bootstrap, publication, membership, metadata)
    private val addUndo = LocalPlaylistAddUndo(context, state, bootstrap, publication, membership)
    private val historyReverter = LocalPlaylistHistoryReverter(context, history, state, ordering, addUndo)

    val playlists: StateFlow<List<LocalPlaylist>> get() = state.playlists
    val playlistCount: StateFlow<Int> get() = state.playlistCount
    val syncMutationPending: StateFlow<Boolean> get() = state.syncMutationPending
    val initializationReadyFlow: StateFlow<Boolean> get() = state.initializationReadyFlow

    init {
        bootstrap.start(loadSynchronously)
    }

    internal fun containsExplicitLocalFileReferenceCached(reference: String): Boolean? {
        if (!state.initializationReadyFlow.value) return null
        if (!LocalSongSupport.isLocalMediaUri(reference)) return false
        val playlists = state.playlists.value
        val localFiles = LocalFilesPlaylist.firstOrNull(playlists)
        if (localFiles?.songs?.any { song ->
                preferredLocalMediaReference(song.localFilePath, song.mediaUri) == reference
            } == true
        ) {
            return true
        }
        return playlists.any { playlist ->
            playlist.songs.any { song -> song.validExplicitLocalSourceReference() == reference }
        }
    }

    suspend fun awaitInitialized(): Boolean = bootstrap.awaitInitialized()

    /** 首帧只读取当前歌单，权威状态仍由正常初始化流程提供 */
    suspend fun readFastPlaylist(playlistId: Long): LocalPlaylist? = bootstrap.readFastPlaylist(playlistId)

    internal suspend fun requireInitialized() = bootstrap.requireInitialized()

    suspend fun createPlaylist(name: String) = ordering.createPlaylist(name)

    suspend fun createPlaylistWithSongs(name: String, songs: List<SongItem>): LocalPlaylist =
        ordering.createPlaylistWithSongs(name, songs)

    suspend fun createPlaylistWithScannedSongs(name: String, songs: List<SongItem>): LocalPlaylist =
        ordering.createPlaylistWithScannedSongs(name, songs)

    suspend fun createPlaylistWithPreparedSongs(name: String, songs: List<SongItem>): LocalPlaylist =
        ordering.createPlaylistWithPreparedSongs(name, songs)

    suspend fun addToFavorites(song: SongItem) = ordering.addToFavorites(song)

    suspend fun removeFromFavorites(song: SongItem) = ordering.removeFromFavorites(song)

    suspend fun renamePlaylist(playlistId: Long, newName: String) = ordering.renamePlaylist(playlistId, newName)

    suspend fun removeSongsFromPlaylistByIdentity(playlistId: Long, songs: List<SongItem>) =
        ordering.removeSongsFromPlaylistByIdentity(playlistId, songs)

    suspend fun removeSongsFromPlaylistByIdentityWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): List<LocalPlaylistSongDeleteResult> =
        ordering.removeSongsFromPlaylistByIdentityWithResult(playlistId, songs)

    suspend fun restoreDeletedSongs(deleteResults: List<LocalPlaylistSongDeleteResult>): Boolean =
        historyReverter.restoreJustDeletedSongs(deleteResults)

    suspend fun removeSongsFromPlaylistById(playlistId: Long, songIds: List<Long>) =
        ordering.removeSongsFromPlaylistById(playlistId, songIds)

    suspend fun deletePlaylist(playlistId: Long): Boolean = ordering.deletePlaylist(playlistId)

    suspend fun deletePlaylistWithResult(playlistId: Long): LocalPlaylistDeleteResult? =
        ordering.deletePlaylistWithResult(playlistId)

    suspend fun deletePlaylistsWithResult(playlistIds: List<Long>): List<LocalPlaylistDeleteResult> =
        ordering.deletePlaylistsWithResult(playlistIds)

    suspend fun restoreDeletedPlaylists(deleteResults: List<LocalPlaylistDeleteResult>): Boolean =
        ordering.restoreDeletedPlaylists(deleteResults)

    suspend fun moveSong(playlistId: Long, fromIndex: Int, toIndex: Int) =
        ordering.moveSong(playlistId, fromIndex, toIndex)

    suspend fun reorderSongs(
        playlistId: Long,
        newOrder: List<SongIdentity>,
        expectedOrder: List<SongIdentity>? = null
    ): Boolean =
        ordering.reorderSongs(playlistId, newOrder, expectedOrder)

    suspend fun addSongsToPlaylist(playlistId: Long, songs: List<SongItem>) =
        ordering.addSongsToPlaylist(playlistId, songs)

    suspend fun addSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int =
        ordering.addSongsToPlaylistAndCount(playlistId, songs)

    suspend fun addSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult =
        ordering.addSongsToPlaylistWithResult(playlistId, songs)

    suspend fun addScannedSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int =
        ordering.addScannedSongsToPlaylistAndCount(playlistId, songs)

    suspend fun addScannedSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult =
        ordering.addScannedSongsToPlaylistWithResult(playlistId, songs)

    suspend fun addPreparedSongsToPlaylist(playlistId: Long, songs: List<SongItem>) =
        ordering.addPreparedSongsToPlaylist(playlistId, songs)

    suspend fun addPreparedSongsToPlaylistAndCount(playlistId: Long, songs: List<SongItem>): Int =
        ordering.addPreparedSongsToPlaylistAndCount(playlistId, songs)

    suspend fun addPreparedSongsToPlaylistWithResult(
        playlistId: Long,
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult =
        ordering.addPreparedSongsToPlaylistWithResult(playlistId, songs)

    suspend fun addSongsToLocalFilesPlaylist(songs: List<SongItem>) = ordering.addSongsToLocalFilesPlaylist(songs)

    suspend fun addSongsToLocalFilesPlaylistAndCount(songs: List<SongItem>): Int =
        ordering.addSongsToLocalFilesPlaylistAndCount(songs)

    suspend fun addScannedSongsToLocalFilesPlaylistAndCount(songs: List<SongItem>): Int =
        ordering.addScannedSongsToLocalFilesPlaylistAndCount(songs)

    suspend fun addScannedSongsToLocalFilesPlaylistWithResult(
        songs: List<SongItem>
    ): LocalPlaylistSongAddResult =
        ordering.addScannedSongsToLocalFilesPlaylistWithResult(songs)

    suspend fun addSongToPlaylist(playlistId: Long, song: SongItem) = ordering.addSongToPlaylist(playlistId, song)

    /** 撤销一次加歌，只拿掉那一次加进去的，[added] 是当时返回的歌；返回歌单里有没有少掉歌 */
    suspend fun undoAddedSongs(playlistId: Long, added: List<SongItem>): Boolean = addUndo.undoAddedSongs(playlistId, added)

    /** 撤销新建歌单并加歌，[created] 是当时返回的歌单；之后又加过歌或改过的歌单会留下 */
    suspend fun undoCreatedPlaylist(created: LocalPlaylist): Boolean = addUndo.undoCreatedPlaylist(created)

    suspend fun removeSongFromPlaylist(playlistId: Long, song: SongItem) = ordering.removeSongFromPlaylist(playlistId, song)

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) = ordering.removeSongFromPlaylist(playlistId, songId)

    suspend fun exportSongsToPlaylistByIdentity(sourcePlaylistId: Long, targetPlaylistId: Long, songs: List<SongItem>) =
        ordering.exportSongsToPlaylistByIdentity(sourcePlaylistId, targetPlaylistId, songs)

    suspend fun reorderPlaylists(newOrder: List<Long>) = ordering.reorderPlaylists(newOrder)

    suspend fun <T> commitSyncedPlaylistUpdate(playlistId: Long, block: suspend (LocalPlaylist?, ApplySyncedSongs) -> T): T =
        ordering.commitSyncedPlaylistUpdate(playlistId, block)

    suspend fun refreshScannedLocalSongMetadata(
        songs: List<SongItem>,
        includeEmbeddedAssets: Boolean = false,
        includeLyricContents: Boolean = false,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ) =
        metadata.refreshScannedLocalSongMetadata(songs, includeEmbeddedAssets, includeLyricContents, onProgress)

    suspend fun refreshMissingLocalSongDurations(
        songs: List<SongItem>,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ) =
        metadata.refreshMissingLocalSongDurations(songs, onProgress)

    suspend fun updateSongMetadata(originalSong: SongItem, newSongInfo: SongItem, triggerSync: Boolean = false) =
        updateSongsMetadata(listOf(originalSong to newSongInfo), triggerSync)

    suspend fun updateSongMetadata(songId: Long, albumIdentifier: String, newSongInfo: SongItem, triggerSync: Boolean = false) =
        updateSongMetadata(newSongInfo.copy(id = songId, album = albumIdentifier), newSongInfo, triggerSync)

    /** 每一对是改之前和改之后的样子；整批只落盘一次 */
    suspend fun updateSongsMetadata(updates: List<Pair<SongItem, SongItem>>, triggerSync: Boolean = false) =
        metadata.updateSongsMetadata(updates, triggerSync)

    suspend fun recordLyricSyncState(song: SongItem) = recordLyricSyncStates(listOf(song))

    suspend fun recordLyricSyncStates(songs: List<SongItem>) = metadata.recordLyricSyncStates(songs)

    suspend fun nextUserLyricSyncRevision(song: SongItem): Long = nextUserLyricSyncRevisions(listOf(song)).single()

    suspend fun nextUserLyricSyncRevisions(songs: List<SongItem>): List<Long> = metadata.nextUserLyricSyncRevisions(songs)

    suspend fun rebaseLyricOffsetsForSource(
        targetSource: MusicPlatform,
        previousDefaultOffsetMs: Long,
        newDefaultOffsetMs: Long
    ) =
        metadata.rebaseLyricOffsetsForSource(targetSource, previousDefaultOffsetMs, newDefaultOffsetMs)

    suspend fun undoHistoryEntry(entryId: Long, playlistScope: Long? = null): LocalPlaylistHistoryRevertResult =
        historyReverter.undoHistoryEntry(entryId, playlistScope)

    suspend fun rollbackHistoryBefore(entryId: Long, playlistId: Long?): LocalPlaylistHistoryRevertResult =
        historyReverter.rollbackHistoryBefore(entryId, playlistId)

    suspend fun updatePlaylists(
        playlists: List<LocalPlaylist>,
        triggerSync: Boolean = false,
        restoredPlaylistIds: Set<Long> = emptySet()
    ) {
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val merged = metadata.mergeExternalPlaylists(playlists)
                publication.publishLocked(
                    playlists = merged,
                    triggerSync = triggerSync,
                    syncMutation = LocalPlaylistSyncMutation(
                        restoredPlaylistIds = restoredPlaylistIds.sorted()
                    )
                )
            }
        }
    }

    internal suspend fun <T> restorePlaylists(
        merge: (List<LocalPlaylist>) -> PlaylistRestoreResult<T>
    ): T = bootstrap.commitPlaylistMutation {
        // 合并和提交共用仓库锁，不能把锁外捕获的歌单覆盖回最新状态
        val restored = merge(state.playlists.value)
        currentCoroutineContext().ensureActive()
        publication.publishLocked(
            playlists = metadata.mergeExternalPlaylists(restored.playlists),
            triggerSync = true,
            syncMutation = LocalPlaylistSyncMutation(
                restoredPlaylistIds = restored.restoredPlaylistIds.sorted()
            )
        )
        restored.result
    }

    internal suspend fun <T> withCommittedSyncSnapshot(read: () -> T): T {
        return bootstrap.commitPlaylistMutation {
            flushPendingSyncMutationBeforeSync()
            currentCoroutineContext().ensureActive()
            // 后续处理与网络请求留在锁外，避免阻塞本地编辑
            val captured = read()
            currentCoroutineContext().ensureActive()
            captured
        }
    }

    private suspend fun flushPendingSyncMutationBeforeSync() {
        if (state.syncMutationPending.value) {
            outbox.flushPendingSyncMutation { LocalPlaylistRoomStore.domainDigest(state.playlists.value) }
        }
    }

    internal suspend fun applySyncedPlaylistsIfUnchanged(
        playlists: List<LocalPlaylist>,
        expectedMutationVersion: Long
    ): Boolean {
        return withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                flushPendingSyncMutationBeforeSync()
                if (syncMutationStore.value.getSyncMutationVersion() != expectedMutationVersion) {
                    return@commitPlaylistMutation false
                }
                withContext(LocalPlaylistHistoryHint(action = null, fromSync = true)) {
                    publication.publishLocked(
                        playlists = metadata.mergeExternalPlaylists(playlists, preserveExplicitLocalSources = true),
                        triggerSync = false,
                        markLocalMutation = false
                    )
                }
                true
            }
        }
    }

    fun filterNeteaseLikeSyncCandidates(songs: List<SongItem>): List<SongItem> =
        neteasePlaylistSync.filterNeteaseLikeSyncCandidates(songs)

    fun filterNeteaseLikeSyncCandidatesPreservingDuplicates(songs: List<SongItem>): List<SongItem> =
        neteasePlaylistSync.filterNeteaseLikeSyncCandidatesPreservingDuplicates(songs)

    suspend fun fetchNeteaseRemotePlaylists(client: NeteaseClient): List<NeteaseRemotePlaylist> =
        neteasePlaylistSync.fetchNeteaseRemotePlaylists(client)

    suspend fun prepareNeteaseLikeSyncPlan(
        client: NeteaseClient,
        songs: List<SongItem>
    ): NeteaseLikeSyncPlan {
        return neteasePlaylistSync.prepareNeteaseLikeSyncPlan(client, songs)
    }

    suspend fun prepareNeteasePlaylistSyncPlan(
        client: NeteaseClient,
        targetPlaylistId: Long,
        songs: List<SongItem>
    ): NeteaseLikeSyncPlan {
        return neteasePlaylistSync.prepareNeteasePlaylistSyncPlan(client, targetPlaylistId, songs)
    }

    suspend fun fillMissingFavoriteSubtitles(lookup: suspend (Set<Long>) -> Map<Long, String>) =
        metadata.fillMissingFavoriteSubtitles(lookup)

    suspend fun syncFavoritesToNeteaseLiked(client: NeteaseClient): NeteaseLikeSyncResult =
        withContext(Dispatchers.IO) {
            requireInitialized()
            val favorites = FavoritesPlaylist.firstOrNull(state.playlists.value, context)
            syncSongsToNeteaseLiked(client, favorites?.songs.orEmpty())
        }

    suspend fun syncSongsToNeteaseLiked(
        client: NeteaseClient,
        songs: List<SongItem>
    ): NeteaseLikeSyncResult {
        return neteasePlaylistSync.syncSongsToNeteaseLiked(client, songs)
    }

    private val changedNeteasePlaylists = MutableSharedFlow<Long>()
    val neteasePlaylistChanges = changedNeteasePlaylists.asSharedFlow()

    /** 歌曲实际加入后，通知已打开的目标歌单刷新曲目。 */
    suspend fun syncSongsToNeteasePlaylist(
        client: NeteaseClient,
        targetPlaylistId: Long,
        songs: List<SongItem>,
        exactIds: Boolean = false
    ): NeteaseLikeSyncResult {
        val result = neteasePlaylistSync.syncSongsToNeteasePlaylist(client, targetPlaylistId, songs, exactIds)
        if (result.added > 0) changedNeteasePlaylists.emit(targetPlaylistId)
        return result
    }

    @VisibleForTesting
    internal fun isRoomStorageEnabledForTest(): Boolean = writePolicy.roomStorageEnabled

    @VisibleForTesting
    internal fun seedCachedPlaylistsForTest(playlists: List<LocalPlaylist>) = state.publishPlaylists(playlists)

    @VisibleForTesting
    internal suspend fun <T> withPlaylistCommitLockForTest(block: suspend () -> T): T =
        bootstrap.withPlaylistCommitLockForTest(block)

    @VisibleForTesting
    internal suspend fun publishLockedForTest(
        playlists: List<LocalPlaylist>,
        syncMutation: LocalPlaylistSyncMutation = LocalPlaylistSyncMutation()
    ) = publication.publishLocked(playlists, syncMutation = syncMutation)

    @VisibleForTesting
    internal fun recoverPendingSyncMutationForTest(committedDomainDigest: String): Boolean =
        outbox.recoverPendingSyncMutation { committedDomainDigest }

    @VisibleForTesting
    internal suspend fun flushPendingSyncMutationForTest(committedDomainDigest: String): Boolean =
        outbox.flushPendingSyncMutation { committedDomainDigest }

    @VisibleForTesting
    internal suspend fun writePendingSyncMutationForTest(outbox: LocalPlaylistSyncMutationOutbox?) =
        this.outbox.writePendingSyncMutation(outbox)

    @VisibleForTesting
    internal suspend fun addSongsToPlaylistWithResultForTest(
        playlistId: Long,
        songs: List<SongItem>,
        hydrateLocalMetadata: Boolean,
        preserveScannedSourceAddedAt: Boolean
    ): LocalPlaylistSongAddResult =
        ordering.addSongsToPlaylistWithResult(
            playlistId, songs, hydrateLocalMetadata, preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
        )

    internal suspend fun applySongMetadataUpdates(updates: List<SongMetadataUpdate>) =
        metadata.applySongMetadataUpdates(updates)

    @VisibleForTesting
    internal suspend fun applySongDurationUpdatesForTest(updates: List<Pair<SongItem, SongItem>>) =
        metadata.applySongDurationUpdates(updates)

    companion object {
        const val MAX_PLAYLIST_NAME_LENGTH = PLAYLIST_NAME_LIMIT

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var INSTANCE: LocalPlaylistRepository? = null

        /** 不触发仓库初始化，null 表示尚无可确认的手动导入缓存 */
        fun peekExplicitLocalFileReference(reference: String): Boolean? =
            INSTANCE?.containsExplicitLocalFileReferenceCached(reference)

        fun getInstance(context: Context): LocalPlaylistRepository {
            return INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                INSTANCE ?: LocalPlaylistRepository(
                    context = appContext,
                    roomStore = LocalPlaylistRoomStore(
                        database = NeriUserDataDatabase.getInstance(appContext)
                    ),
                    history = LocalPlaylistHistoryRecorder(
                        LocalPlaylistHistoryStore(File(appContext.filesDir, "playlist_history"))
                    ),
                    serverFavorites = ServerFavoriteRecords.getInstance(appContext)
                ).also { INSTANCE = it }
            }
        }

        internal fun createForTest(
            context: Context,
            file: File,
            normalizePlaylists: (List<LocalPlaylist>) -> List<LocalPlaylist> = { it },
            autoSyncEnabled: Boolean = false,
            loadSynchronously: Boolean = true,
            storage: LocalPlaylistStorage = LocalPlaylistFileStorage(file, context.filesDir),
            syncMutationStore: LocalPlaylistSyncMutationStore? = null,
            autoSyncTrigger: (() -> Unit)? = null,
            roomStore: LocalPlaylistRoomStore? = null,
            history: LocalPlaylistHistoryRecorder? = null,
            serverFavorites: ServerFavoriteRecords? = null
        ): LocalPlaylistRepository {
            return LocalPlaylistRepository(
                context = context,
                file = file,
                normalizePlaylists = normalizePlaylists,
                autoSyncEnabled = autoSyncEnabled,
                loadSynchronously = loadSynchronously,
                storage = storage,
                providedSyncMutationStore =
                    syncMutationStore ?: InMemoryLocalPlaylistSyncMutationStore(),
                providedAutoSyncTrigger = autoSyncTrigger,
                roomStore = roomStore,
                history = history,
                serverFavorites = serverFavorites
            )
        }
    }
}
