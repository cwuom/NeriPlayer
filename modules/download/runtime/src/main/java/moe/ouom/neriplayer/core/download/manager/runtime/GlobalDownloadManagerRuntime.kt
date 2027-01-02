package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.facade.resolveSongLocationImpl
import kotlinx.coroutines.sync.withLock
import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.CatalogPublishMode
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.FinalizedManagedAudioSnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.PlayableManagedAudioSnapshot
import moe.ouom.neriplayer.core.download.ReleasableSongExecutionLockScope
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.ManagedLibraryItemRoomStore
import moe.ouom.neriplayer.core.download.catalog.upsertDownloadedSongCatalog
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedAudioEntry
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.playback.isReadableManagedAudioPlaybackAllowed
import moe.ouom.neriplayer.data.identity.remoteSourceIdentityOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal const val DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS = 5_000L

internal fun resolveFinalizedManagedAudioSnapshot(
    snapshot: DownloadLibrarySnapshot,
    candidate: StoredEntry
): FinalizedManagedAudioSnapshot? {
    val currentAudio = listOfNotNull(
        candidate.reference,
        candidate.mediaUri,
        candidate.localFilePath
    ).firstNotNullOfOrNull(snapshot.audioEntriesByLookupKey::get)
        ?: return null
    val metadata = metadataForAudioEntry(snapshot, currentAudio)
        ?: return null
    if (!isFinalizedDownloadedAudioEntry(
            rootEntriesComplete = snapshot.rootEntriesComplete,
            isPendingAudioWrite = currentAudio.isPendingAudioWrite,
            metadata = metadata
        )
    ) {
        return null
    }
    return FinalizedManagedAudioSnapshot(
        snapshot = snapshot,
        audio = currentAudio,
        metadata = metadata
    )
}

internal fun resolvePlayableManagedAudioSnapshot(
    context: Context,
    snapshot: DownloadLibrarySnapshot,
    candidate: StoredEntry,
    song: SongItem
): PlayableManagedAudioSnapshot? {
    val references = listOfNotNull(
        candidate.reference.takeIf(String::isNotBlank),
        candidate.mediaUri.takeIf(String::isNotBlank),
        candidate.localFilePath?.takeIf(String::isNotBlank)
    )
    val candidateEntries = sequence {
        references.forEach { reference ->
            snapshot.audioEntriesByLookupKey[reference]?.let { yield(it) }
            snapshot.pendingAudioEntries.firstOrNull { entry ->
                entry.reference == reference ||
                    entry.mediaUri == reference ||
                    entry.localFilePath == reference
            }?.let { yield(it) }
        }
        ManagedDownloadStorage.findDownloadedAudio(snapshot, song)?.let { yield(it) }
        ManagedDownloadStorage.findPendingDownloadedAudio(snapshot, song)?.let { yield(it) }
    }.distinctBy(StoredEntry::reference)
    val currentAudio = candidateEntries.firstOrNull { audio ->
        val metadata = metadataForAudioEntry(snapshot, audio)
        metadata == null || isDownloadedMetadataIdentityCompatible(song, metadata)
    } ?: return null
    val playbackReference = ManagedDownloadStorage.resolveStoredEntryPlaybackUri(
        entry = currentAudio,
        allowPending = currentAudio.isPendingAudioWrite
    ) ?: return null
    if (
        ManagedDownloadReferenceLookup.inspect(context, playbackReference) !=
            ManagedDownloadReferenceLookup.Result.Present
    ) {
        return null
    }
    val metadata = metadataForAudioEntry(snapshot, currentAudio)
    if (
        !isReadableManagedAudioPlaybackAllowed(
            audioIsPending = currentAudio.isPendingAudioWrite,
            downloadActive = false,
            downloadCancelled = false,
            metadata = metadata,
            allowLegacyPublishedAudio = !currentAudio.isPendingAudioWrite
        )
    ) {
        return null
    }
    return PlayableManagedAudioSnapshot(
        snapshot = snapshot,
        audio = currentAudio,
        metadata = metadata
    )
}

internal fun isDownloadedMetadataIdentityCompatible(
    song: SongItem,
    metadata: DownloadedAudioMetadata
): Boolean {
    val expectedRemoteIdentity = song.remoteSourceIdentityOrNull() ?: return true
    val metadataStableKey = metadata.stableKey
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: return true
    val expectedKeys = buildSet {
        add(song.stableKey())
        song.sourceStableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
    }
    if (metadataStableKey in expectedKeys) {
        return true
    }
    val metadataSong = SongItem(
        id = metadata.songId ?: song.id,
        name = metadata.name ?: song.name,
        artist = metadata.artist ?: song.artist,
        album = metadata.album ?: metadata.identityAlbum ?: song.album,
        albumId = 0L,
        durationMs = metadata.durationMs.takeIf { it > 0L } ?: song.durationMs,
        coverUrl = metadata.coverUrl,
        mediaUri = metadata.mediaUri,
        channelId = metadata.channelId,
        audioId = metadata.audioId,
        subAudioId = metadata.subAudioId,
        sourceStableKey = metadataStableKey
    )
    return metadataSong.remoteSourceIdentityOrNull() == expectedRemoteIdentity
}

internal suspend fun resolveStoredAudio(
    context: Context,
    reference: String?
): StoredEntry? {
    val normalized = reference?.takeIf { it.isNotBlank() } ?: return null
    return ManagedDownloadStorage.queryStoredEntry(context, normalized)
}

internal class DownloadRuntime(
    private val scope: CoroutineScope,
    private val executionState: DownloadExecutionState,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val catalogPublication: DownloadCatalogPublication,
    private val audioOperations: () -> AudioDownloadOperationRegistry,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val optimisticCatalogEntry: DownloadOptimisticCatalogEntry
) {
    internal suspend fun <T> withSongExecutionLock(
        songKey: String,
        block: suspend () -> T
    ): T {
        val mutex = executionState.songExecutionMutex(songKey)
        return mutex.withLock {
            block()
        }
    }

    suspend fun <T> withSongExecutionLock(
        songKey: String,
        releasable: Boolean,
        block: suspend ReleasableSongExecutionLockScope.() -> T
    ): T {
        check(releasable) { "releasable lock mode must be explicitly enabled" }
        val mutex = executionState.songExecutionMutex(songKey)
        mutex.lock()
        val scope = ReleasableSongExecutionLockScope(mutex)
        return try {
            scope.block()
        } finally {
            withContext(NonCancellable) {
                scope.close()
            }
        }
    }

    suspend fun awaitSongCancellationSettled(
        songKey: String,
        timeoutMs: Long = DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS,
        clearCancellationWhenSettled: Boolean = true,
        logProgress: Boolean = true,
        operationIds: Collection<String> = emptySet()
    ): Boolean {
        val normalizedOperationIds = operationIds
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
            .ifEmpty { downloadCancellation.operationIdsOrEmpty(songKey) }
        fun isTargetActive(): Boolean {
            return if (normalizedOperationIds.isEmpty()) {
                audioOperations().isSongDownloadActive(songKey)
            } else {
                normalizedOperationIds.any { operationId ->
                    audioOperations().isOperationDownloadActive(operationId) ||
                        assetEnrichmentCoordinator.isActive(operationId)
                }
            }
        }
        if (!downloadCancellation.isCancelled(songKey) && !isTargetActive()) {
            return true
        }
        if (logProgress) {
            NPLogger.d(
                TAG,
                "等待歌曲取消状态收敛: songKey=$songKey, " +
                    "cancelled=${downloadCancellation.isCancelled(songKey)}, " +
                    "active=${isTargetActive()}, " +
                    "scoped=${normalizedOperationIds.size}"
            )
        }

        val deadlineAt = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1L)
        // 传输退出后资产增强仍可能持有目录租约，必须等其不可取消写入和完成回调一起收敛
        val enrichmentSettled = assetEnrichmentCoordinator.cancelAndJoin(
            operationIds = normalizedOperationIds,
            timeoutMs = timeoutMs
        )
        if (!enrichmentSettled) {
            if (logProgress) {
                NPLogger.w(TAG, "等待取消中的资产增强清理超时: songKey=$songKey")
            }
            return false
        }
        while (isTargetActive() && System.currentTimeMillis() < deadlineAt) {
            delay(50.milliseconds)
        }
        if (isTargetActive()) {
            if (logProgress) {
                NPLogger.w(TAG, "等待取消中的下载清理超时: songKey=$songKey")
            }
            return false
        }
        if (logProgress) {
            NPLogger.d(
                TAG,
                "歌曲取消状态已收敛: songKey=$songKey, " +
                    "cancelledBeforeClear=${downloadCancellation.isCancelled(songKey)}"
            )
        }
        if (clearCancellationWhenSettled) {
            downloadCancellation.unmarkCancelled(songKey)
        }
        return true
    }

    suspend fun resolveStoredAudio(
        context: Context,
        song: SongItem
    ): StoredEntry? {
        resolveStoredAudio(context, resolveSongLocationImpl(song))?.let { return it }
        return ManagedDownloadStorage.findDownloadedAudio(context, song)
    }

    fun publishCompletedDownloadOptimistically(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences? = null,
        state: String = "FINALIZED"
    ) {
        LocalMediaSupport.invalidateSongAssetCaches(song)
        val optimisticSong = optimisticCatalogEntry.buildOptimisticDownloadedSongImpl(
            song = song,
            storedAudio = storedAudio,
            sidecarReferences = sidecarReferences
        )
        publishOptimisticDownloadedSongs(
            context = context,
            songs = listOf(optimisticSong)
        )
        scope.launch {
            val appContext = context.applicationContext
            runCatching {
                ManagedLibraryItemRoomStore.upsert(
                    context = appContext,
                    song = song,
                    audio = storedAudio,
                    state = state
                )
            }.onFailure { error ->
                NPLogger.w(TAG, "更新 managed_library_item 预览失败: ${error.message}", error)
            }
            upsertCompletedFastIndexEntry(
                context = appContext,
                song = song,
                storedAudio = storedAudio,
                state = state,
                coverPath = optimisticSong.coverPath
            )
        }
    }

    suspend fun updateFastIndexAfterMetadataEdit(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        state: String,
        coverPath: String?
    ) {
        val stableKey = song.stableKey()
        val updatedAtMs = System.currentTimeMillis()
        val result = runCatching {
            ManagedDownloadStorage.updateExistingFastIndexEntry(
                context = context,
                stableKey = stableKey
            ) { existing ->
                existing.copy(
                    audioName = storedAudio.logicalName,
                    audioReference = storedAudio.reference,
                    metadataName = "${storedAudio.logicalName}$METADATA_SUFFIX",
                    state = state,
                    downloadTimeMs = existing.downloadTimeMs
                        ?: storedAudio.lastModifiedMs.takeIf { it > 0L },
                    updatedAtMs = updatedAtMs,
                    songId = song.id.takeIf { it > 0L } ?: existing.songId,
                    title = song.name,
                    subtitle = song.subtitle ?: existing.subtitle,
                    artist = song.artist,
                    album = song.album,
                    mediaUri = song.mediaUri ?: existing.mediaUri,
                    channelId = song.channelId ?: existing.channelId,
                    audioId = song.audioId ?: existing.audioId,
                    subAudioId = song.subAudioId ?: existing.subAudioId,
                    youtubeContentLabel = song.youtubeContentLabel ?: existing.youtubeContentLabel,
                    playlistContextId = song.playlistContextId
                        ?: existing.playlistContextId,
                    durationMs = song.durationMs.takeIf { it > 0L }
                        ?: existing.durationMs,
                    coverPath = coverPath
                )
            }
        }.getOrElse { error ->
            ManagedLibraryFastIndexMutationResult.Failed(
                shard = "",
                error = error
            )
        }
        when (result) {
            is ManagedLibraryFastIndexMutationResult.EntryMissing -> {
                upsertCompletedFastIndexEntry(
                    context = context,
                    song = song,
                    storedAudio = storedAudio,
                    state = state,
                    coverPath = coverPath
                )
            }
            is ManagedLibraryFastIndexMutationResult.Failed -> {
                reportFastIndexFailure(context, song, result)
            }
            else -> Unit
        }
    }

    suspend fun upsertCompletedFastIndexEntry(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        state: String,
        coverPath: String?
    ) {
        val result = runCatching {
            ManagedDownloadStorage.upsertCompleteFastIndexEntry(
                context = context,
                song = song,
                audio = storedAudio,
                state = state,
                coverPath = coverPath
            )
        }.getOrElse { error ->
            ManagedLibraryFastIndexMutationResult.Failed(
                shard = "",
                error = error
            )
        }
        if (result is ManagedLibraryFastIndexMutationResult.Failed) {
            reportFastIndexFailure(context, song, result)
        }
    }

    fun reportFastIndexFailure(
        context: Context,
        song: SongItem,
        result: ManagedLibraryFastIndexMutationResult.Failed
    ) {
        NPLogger.w(
            TAG,
            "更新 managed library 快速索引失败: song=${song.name}, " +
                "error=${result.error.message}",
            result.error
        )
        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
    }

    fun publishOptimisticDownloadedSongs(
        context: Context,
        songs: List<DownloadedSong>
    ) {
        if (songs.isEmpty()) {
            return
        }

        synchronized(downloadedSongCatalog.mutationLock) {
            var mergedSongs = downloadedSongCatalog.songs.value
            songs.forEach { song ->
                mergedSongs = upsertDownloadedSongCatalog(mergedSongs, song)
            }
            if (mergedSongs != downloadedSongCatalog.songs.value) {
                catalogPublication.publishDownloadedSongs(
                    context = context,
                    songs = mergedSongs,
                    persistCatalog = true,
                    catalogPublishMode = CatalogPublishMode.DELTA
                )
            }
        }
    }
}
