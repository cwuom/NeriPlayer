package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.io.ManagedDownloadAtomicFile
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.storage.directory.ManagedDownloadDirectoryIdentity
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.FastIndexReadResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndex
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexEntryFactory
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationCoordinator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildToken
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexShardReadResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexShardStorage
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexShardWriteResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryIndexEntry
import moe.ouom.neriplayer.core.download.metadata.resolveCreatedAtConfidence
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedAudioEntry
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.MANAGED_LIBRARY_INDEX_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.MANAGED_LIBRARY_MANIFEST_FILE_NAME
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadCoverLookup
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.stableKey
import org.json.JSONObject

internal class ManagedDownloadStorageFastIndex(
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val fastIndexMutationCoordinator: ManagedLibraryFastIndexMutationCoordinator,
    private val fastIndexMutator: ManagedLibraryFastIndexMutator,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val manifest: ManagedDownloadStorageManifest,
    private val snapshotIndex: ManagedDownloadSnapshotIndex
) {
    internal suspend fun upsertCompleteFastIndexEntry(
        context: Context,
        entry: ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = upsertCompleteFastIndexEntryImpl(context, entry)

    internal suspend fun upsertCompleteFastIndexEntry(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        state: String,
        coverPath: String?
    ): ManagedLibraryFastIndexMutationResult = upsertCompleteFastIndexEntryImpl(context, song, audio, state, coverPath)

    internal suspend fun updateExistingFastIndexEntry(
        context: Context,
        stableKey: String,
        transform: (ManagedLibraryIndexEntry) -> ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = updateExistingFastIndexEntryImpl(context, stableKey, transform)

    internal suspend fun removeFastIndexEntries(
        context: Context,
        stableKeys: Collection<String>
    ): List<ManagedLibraryFastIndexMutationResult> = removeFastIndexEntriesImpl(context, stableKeys)

    internal suspend fun clearFastIndexForConfirmedEmptyLibrary(
        context: Context
    ): Boolean = clearFastIndexForConfirmedEmptyLibraryImpl(context)

    internal suspend fun captureFastIndexRebuildToken(
        context: Context
    ): ManagedLibraryFastIndexRebuildToken = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        fastIndexMutationCoordinator.capture(fastIndexRootIdentity(root))
    }

    internal suspend fun persistFastIndex(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        rebuildToken: ManagedLibraryFastIndexRebuildToken
    ) = persistFastIndexImpl(context, snapshot, rebuildToken)

    internal suspend fun restoreFastIndexPreview(
        context: Context
    ): DownloadLibrarySnapshot? = restoreFastIndexPreviewImpl(context)

    internal suspend fun upsertCompleteFastIndexEntryImpl(
        context: Context,
        entry: ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val rootIdentity = fastIndexRootIdentity(root)
        val libraryId = manifest.ensureManagedLibraryManifestForRoot(
            context = appContext,
            root = root,
            rootIdentity = rootIdentity
        )
        fastIndexMutationCoordinator.mutate(rootIdentity) {
            fastIndexMutator.upsertCompleteEntry(
                rootIdentity = rootIdentity,
                libraryId = libraryId,
                entry = entry,
                storage = fastIndexShardStorage(appContext, root, rootIdentity)
            )
        }
    }

    internal suspend fun upsertCompleteFastIndexEntryImpl(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        state: String,
        coverPath: String?
    ): ManagedLibraryFastIndexMutationResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val rootIdentity = fastIndexRootIdentity(root)
        val libraryId = manifest.ensureManagedLibraryManifestForRoot(
            context = appContext,
            root = root,
            rootIdentity = rootIdentity
        )
        fastIndexMutationCoordinator.mutate(rootIdentity) {
            fastIndexMutator.upsertCompleteEntry(
                rootIdentity = rootIdentity,
                libraryId = libraryId,
                entry = ManagedLibraryFastIndexEntryFactory.fromCompletedDownload(
                    libraryId = libraryId,
                    song = song,
                    audio = audio,
                    state = state,
                    coverPath = coverPath
                ),
                storage = fastIndexShardStorage(appContext, root, rootIdentity)
            )
        }
    }

    internal suspend fun updateExistingFastIndexEntryImpl(
        context: Context,
        stableKey: String,
        transform: (ManagedLibraryIndexEntry) -> ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val rootIdentity = fastIndexRootIdentity(root)
        val libraryId = manifest.readManagedLibraryIdForRoot(appContext, root, rootIdentity)
            ?: return@withContext missingFastIndexManifestResult(stableKey)
        fastIndexMutationCoordinator.mutate(rootIdentity) {
            fastIndexMutator.updateExistingEntry(
                rootIdentity = rootIdentity,
                libraryId = libraryId,
                stableKey = stableKey,
                storage = fastIndexShardStorage(appContext, root, rootIdentity),
                transform = transform
            )
        }
    }

    internal suspend fun removeFastIndexEntriesImpl(
        context: Context,
        stableKeys: Collection<String>
    ): List<ManagedLibraryFastIndexMutationResult> = withContext(Dispatchers.IO) {
        val normalizedKeys = stableKeys
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        if (normalizedKeys.isEmpty()) return@withContext emptyList()
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val rootIdentity = fastIndexRootIdentity(root)
        val libraryId = manifest.readManagedLibraryIdForRoot(appContext, root, rootIdentity)
            ?: return@withContext listOf(
                ManagedLibraryFastIndexMutationResult.Failed(
                    shard = "",
                    error = IOException("managed library manifest is unavailable")
                )
            )
        fastIndexMutationCoordinator.mutate(rootIdentity) {
            fastIndexMutator.removeEntries(
                rootIdentity = rootIdentity,
                libraryId = libraryId,
                stableKeys = normalizedKeys,
                storage = fastIndexShardStorage(appContext, root, rootIdentity)
            )
        }
    }

    internal suspend fun clearFastIndexForConfirmedEmptyLibraryImpl(
        context: Context
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val rebuildToken = runCatching {
            captureFastIndexRebuildToken(appContext)
        }.getOrElse { error ->
            NPLogger.w(TAG, "全库删除读取 fast index 根失败: ${error.message}", error)
            return@withContext false
        }
        runCatching {
            persistFastIndex(
                context = appContext,
                snapshot = emptyDownloadLibrarySnapshot(),
                rebuildToken = rebuildToken
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "全库删除清空 fast index 失败: ${error.message}", error)
        }.getOrDefault(false)
    }

    private fun DownloadedAudioMetadata.indexCreationSource(lastModifiedMs: Long): String? =
        createdAtSource ?: when {
            createdAtMs != null -> "MANAGED_COMMIT"
            downloadTimeMs != null -> "DOWNLOAD_TIME"
            lastModifiedMs > 0L -> "MTIME"
            else -> null
        }

    internal suspend fun persistFastIndexImpl(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        rebuildToken: ManagedLibraryFastIndexRebuildToken
    ) = withContext(Dispatchers.IO) {
        if (!shouldPersistFastIndex(snapshot)) return@withContext false
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val rootIdentity = fastIndexRootIdentity(root)
        val libraryId = manifest.ensureManagedLibraryManifestForRoot(
            context = appContext,
            root = root,
            rootIdentity = rootIdentity
        )
        val entries = snapshot.audioEntries.mapNotNull { audio ->
            val metadata = metadataForAudioEntry(snapshot, audio)
            if (
                !isFinalizedDownloadedAudioEntry(
                    rootEntriesComplete = snapshot.rootEntriesComplete,
                    isPendingAudioWrite = audio.isPendingAudioWrite,
                    metadata = metadata
                )
            ) {
                return@mapNotNull null
            }
            val stableKey = metadata?.stableKey?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val logicalCreatedAtMs = metadata.createdAtMs
                ?: metadata.downloadTimeMs
                ?: audio.lastModifiedMs.takeIf { it > 0L }
            val createdAtSource = metadata.indexCreationSource(audio.lastModifiedMs)
            ManagedLibraryIndexEntry(
                stableKey = stableKey,
                artifactId = metadata.artifactId ?: "managed:$libraryId:$stableKey",
                audioName = audio.name,
                audioReference = audio.reference,
                metadataName = snapshot.metadataEntriesByAudioName[audio.name]?.name,
                state = metadata.artifactState ?: "FINALIZED",
                metadataEmbeddingState = metadata.metadataEmbeddingState,
                downloadTimeMs = metadata.downloadTimeMs,
                updatedAtMs = metadata.sourceModifiedAtMs
                    ?: metadata.createdAtMs
                    ?: audio.lastModifiedMs,
                songId = metadata.songId,
                title = metadata.name,
                subtitle = metadata.subtitle,
                artist = metadata.artist,
                album = metadata.album ?: metadata.identityAlbum,
                mediaUri = metadata.mediaUri,
                channelId = metadata.channelId,
                audioId = metadata.audioId,
                subAudioId = metadata.subAudioId,
                youtubeContentLabel = metadata.youtubeContentLabel,
                playlistContextId = metadata.playlistContextId,
                durationMs = metadata.durationMs.takeIf { it > 0L },
                coverPath = ManagedDownloadCoverLookup.findCoverReference(snapshot, audio),
                logicalCreatedAtMs = logicalCreatedAtMs,
                createdAtSource = createdAtSource,
                createdAtConfidence = metadata.createdAtConfidence
                    ?: createdAtSource?.let(::resolveCreatedAtConfidence)
            )
        }
        val entriesByShard = entries.groupBy { entry -> ManagedLibraryFastIndex.shardFor(entry.stableKey) }
        val rebuildResult = fastIndexMutationCoordinator.rebuild(
            token = rebuildToken,
            currentRootIdentity = rootIdentity
        ) {
            val existingShards = treeDirectories.listSubdirectoryEntries(
                context = appContext,
                root = root,
                subdirectory = MANAGED_LIBRARY_INDEX_DIR_NAME
            ).asSequence()
                .filter { entry ->
                    entry.name.startsWith("shard-") && entry.name.endsWith(".json")
                }
                .mapNotNull { entry ->
                    readTextInternal(appContext, entry.reference)
                        ?.let(ManagedLibraryFastIndex::decode)
                }
                .filter { shard -> shard.libraryId == libraryId }
                .associate { shard -> shard.shard to shard.entries }
            val allShards = (existingShards.keys + entriesByShard.keys).associateWith { shard ->
                entriesByShard[shard].orEmpty()
            }
            val changedShards = ManagedLibraryFastIndex.changedShards(existingShards, allShards)
            val nowMs = System.currentTimeMillis()
            changedShards.forEach { shard ->
                val payload = ManagedLibraryFastIndex.encode(
                    libraryId = libraryId,
                    shard = shard,
                    entries = allShards[shard].orEmpty(),
                    generatedAtMs = nowMs
                )
                when (
                    val writeResult = writeFastIndexShardBlocking(
                        context = appContext,
                        root = root,
                        shard = shard,
                        payload = payload
                    )
                ) {
                    ManagedLibraryFastIndexShardWriteResult.Written -> Unit
                    is ManagedLibraryFastIndexShardWriteResult.Unavailable -> {
                        throw IOException(
                            "fast index shard write failed: $shard",
                            writeResult.error
                        )
                    }
                }
            }
        }
        when (rebuildResult) {
            is ManagedLibraryFastIndexRebuildResult.Applied -> true
            ManagedLibraryFastIndexRebuildResult.Stale -> false
        }
    }

    internal suspend fun restoreFastIndexPreviewImpl(
        context: Context
    ): DownloadLibrarySnapshot? = withContext(Dispatchers.IO) {
        if (!restoreFastIndexPreviewBlocking(context)) {
            return@withContext null
        }
        snapshotCacheStore.cachedSnapshot(
            context = context,
            restorePersisted = false
        )
    }

    internal fun fastIndexShardStorage(
        context: Context,
        root: RootHandle,
        expectedRootIdentity: String
    ): ManagedLibraryFastIndexShardStorage {
        return object : ManagedLibraryFastIndexShardStorage {
            override suspend fun readShard(
                rootIdentity: String,
                shard: String
            ): ManagedLibraryFastIndexShardReadResult {
                if (
                    rootIdentity != expectedRootIdentity ||
                        fastIndexRootIdentity(root) != expectedRootIdentity
                ) {
                    return ManagedLibraryFastIndexShardReadResult.Unavailable(
                        IllegalStateException("fast index root changed during read")
                    )
                }
                return readFastIndexShardBlocking(context, root, shard)
            }

            override suspend fun writeShard(
                rootIdentity: String,
                shard: String,
                payload: String
            ): ManagedLibraryFastIndexShardWriteResult {
                if (
                    rootIdentity != expectedRootIdentity ||
                        fastIndexRootIdentity(root) != expectedRootIdentity
                ) {
                    return ManagedLibraryFastIndexShardWriteResult.Unavailable(
                        IllegalStateException("fast index root changed during write")
                    )
                }
                return writeFastIndexShardBlocking(
                    context = context,
                    root = root,
                    shard = shard,
                    payload = payload
                )
            }
        }
    }

    internal fun readFastIndexShardBlocking(
        context: Context,
        root: RootHandle,
        shard: String
    ): ManagedLibraryFastIndexShardReadResult {
        val displayName = "shard-$shard.json"
        return try {
            val entries = when (root) {
                is RootHandle.FileRoot -> {
                    val indexDirectory = File(root.dir, MANAGED_LIBRARY_INDEX_DIR_NAME)
                    if (!indexDirectory.exists()) {
                        return ManagedLibraryFastIndexShardReadResult.Missing
                    }
                    if (!indexDirectory.isDirectory) {
                        return ManagedLibraryFastIndexShardReadResult.Unavailable(
                            IOException("fast index path is not a directory")
                        )
                    }
                    val target = File(indexDirectory, displayName)
                    if (!target.exists()) {
                        return ManagedLibraryFastIndexShardReadResult.Missing
                    }
                    listOf(ManagedDownloadStoredEntryMapper.fromFile(target))
                }
                is RootHandle.TreeRoot -> {
                    val refresh = treeDirectories.refreshSubdirectoryEntries(
                        context = context,
                        root = root,
                        subdirectory = MANAGED_LIBRARY_INDEX_DIR_NAME
                    )
                    if (!refresh.isComplete) {
                        return ManagedLibraryFastIndexShardReadResult.Unavailable(
                            IOException("fast index SAF enumeration is incomplete")
                        )
                    }
                    refresh.entries.filter { entry -> entry.name == displayName }
                }
            }
            if (entries.isEmpty()) {
                return ManagedLibraryFastIndexShardReadResult.Missing
            }
            if (entries.size != 1 || entries.single().isDirectory) {
                return ManagedLibraryFastIndexShardReadResult.Unavailable(
                    IOException("fast index target shard is ambiguous: $displayName")
                )
            }
            val payload = when (root) {
                is RootHandle.FileRoot -> File(entries.single().reference).readText(Charsets.UTF_8)
                is RootHandle.TreeRoot -> readTextInternal(context, entries.single().reference)
                    ?: return ManagedLibraryFastIndexShardReadResult.Unavailable(
                        IOException("fast index target shard cannot be read: $displayName")
                    )
            }
            ManagedLibraryFastIndexShardReadResult.Found(payload)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ManagedLibraryFastIndexShardReadResult.Unavailable(error)
        }
    }

    internal fun writeFastIndexShardBlocking(
        context: Context,
        root: RootHandle,
        shard: String,
        payload: String
    ): ManagedLibraryFastIndexShardWriteResult {
        val displayName = "shard-$shard.json"
        return try {
            val verifiedPayload = when (root) {
                is RootHandle.FileRoot -> {
                    val indexDirectory = File(root.dir, MANAGED_LIBRARY_INDEX_DIR_NAME)
                    if (indexDirectory.exists() && !indexDirectory.isDirectory) {
                        return ManagedLibraryFastIndexShardWriteResult.Unavailable(
                            IOException("fast index path is not a directory")
                        )
                    }
                    treeDirectories.ensureManagedMediaScanIsolation(
                        MANAGED_LIBRARY_INDEX_DIR_NAME,
                        indexDirectory
                    )
                    val target = File(indexDirectory, displayName)
                    ManagedDownloadAtomicFile.writeTextAtomically(target, payload)
                    target.readText(Charsets.UTF_8)
                }
                is RootHandle.TreeRoot -> {
                    val entry = commitWriter.writeSubdirectoryBytes(
                        context = context,
                        root = root,
                        subdirectory = MANAGED_LIBRARY_INDEX_DIR_NAME,
                        displayName = displayName,
                        bytes = payload.toByteArray(Charsets.UTF_8),
                        mimeType = "application/json"
                    ) ?: return ManagedLibraryFastIndexShardWriteResult.Unavailable(
                        IOException("fast index target shard was not written: $displayName")
                    )
                    readTextInternal(context, entry.reference)
                }
            }
            if (verifiedPayload != payload) {
                return ManagedLibraryFastIndexShardWriteResult.Unavailable(
                    IOException("fast index target shard verification failed: $displayName")
                )
            }
            ManagedLibraryFastIndexShardWriteResult.Written
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ManagedLibraryFastIndexShardWriteResult.Unavailable(error)
        }
    }

    internal fun readFastIndexWithRootEntriesBlocking(
        context: Context
    ): FastIndexReadResult? {
        val root = directoryAccess.resolveRootBlocking(context)
        val rootEntries = treeDirectories.listChildren(context, root)
            .filterNot(StoredEntry::isDirectory)
            .map { entry ->
                ManagedLibraryFastIndex.RootEntry(
                    name = entry.name,
                    reference = entry.reference
                )
            }
        val libraryId = rootEntries
            .firstOrNull { entry -> entry.name == MANAGED_LIBRARY_MANIFEST_FILE_NAME }
            ?.let { entry -> readTextInternal(context, entry.reference) }
            ?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?.optString("libraryId")
            ?.takeIf(String::isNotBlank)
            ?: return null
        val entries = treeDirectories.listSubdirectoryEntries(context, root, MANAGED_LIBRARY_INDEX_DIR_NAME)
            .asSequence()
            .filter { entry -> entry.name.startsWith("shard-") && entry.name.endsWith(".json") }
            .mapNotNull { entry ->
                readTextInternal(context, entry.reference)
                    ?.let(ManagedLibraryFastIndex::decode)
            }
            .filter { shard -> shard.libraryId == libraryId }
            .flatMap { shard -> shard.entries.asSequence() }
            .toList()
        return FastIndexReadResult(entries = entries, rootEntries = rootEntries)
    }

    internal fun restoreFastIndexPreviewBlocking(context: Context): Boolean {
        val captured = snapshotCacheStore.captureSnapshot(context, restorePersisted = false)
        // 整库已经扫完了，不能再用预览盖回去
        if (captured.snapshot?.rootEntriesComplete == true) return true
        val index = runCatching { readFastIndexWithRootEntriesBlocking(context) }
            .getOrElse { error ->
                NPLogger.w(TAG, "读取 Managed SAF fast index 失败，回退完整重建: ${error.message}", error)
                return false
            }
            ?: return false
        val entries = index.entries
        if (entries.isEmpty()) return false
        val currentReferences = ManagedLibraryFastIndex.joinAudioReferences(
            entries,
            index.rootEntries
        )
        val audioEntries = entries.mapNotNull { entry ->
            val currentReference = currentReferences[entry.audioName]
                ?: return@mapNotNull null
            StoredEntry(
                name = entry.audioName,
                reference = currentReference,
                mediaUri = currentReference,
                localFilePath = currentReference.takeIf { it.startsWith("/") },
                sizeBytes = 0L,
                lastModifiedMs = entry.updatedAtMs,
                sizeKnown = false,
                isDirectory = false
            )
        }
        if (audioEntries.isEmpty()) return false
        val entriesByAudioName = entries.associateBy(ManagedLibraryIndexEntry::audioName)
        val metadataByAudioName = audioEntries.associate { audio ->
            val entry = entriesByAudioName.getValue(audio.name)
            entry.audioName to DownloadedAudioMetadata(
                stableKey = entry.stableKey,
                songId = entry.songId,
                album = entry.album,
                name = entry.title,
                subtitle = entry.subtitle,
                artist = entry.artist,
                mediaUri = entry.mediaUri,
                channelId = entry.channelId,
                audioId = entry.audioId,
                subAudioId = entry.subAudioId,
                youtubeContentLabel = entry.youtubeContentLabel,
                playlistContextId = entry.playlistContextId,
                durationMs = entry.durationMs ?: 0L,
                coverPath = entry.coverPath,
                downloadTimeMs = entry.downloadTimeMs,
                downloadFinalized = entry.state in setOf("FINALIZED", "COMPLETE"),
                metadataEmbeddingState = entry.metadataEmbeddingState,
                createdAtMs = entry.logicalCreatedAtMs ?: entry.updatedAtMs,
                createdAtSource = entry.createdAtSource ?: "INDEX_PREVIEW",
                createdAtConfidence = entry.createdAtConfidence
                    ?: entry.createdAtSource?.let(::resolveCreatedAtConfidence)
                    ?: "INFERRED",
                artifactId = entry.artifactId,
                artifactState = entry.state,
                audioFileName = entry.audioName
            )
        }
        val publication = snapshotCacheStore.publishSnapshotIfUnchanged(
            context = context,
            cacheKey = captured.cacheKey,
            expectedRevision = captured.revision,
            snapshot = snapshotIndex.compose(
                audioEntries = audioEntries,
                metadataEntries = emptyList(),
                metadataByAudioName = metadataByAudioName,
                coverEntries = emptyList(),
                lyricEntries = emptyList(),
                rootEntriesComplete = false,
                sidecarEntriesComplete = false
            )
        )
        NPLogger.d(TAG, "使用 Managed SAF fast index 发布预览: entries=${entries.size}, published=${publication.published}")
        // 读取期间索引变过就以现在的为准；换了目录或清空过时它是空的，等于没有预览
        return publication.published || publication.snapshot.audioEntries.isNotEmpty()
    }
}

internal fun shouldPersistFastIndex(snapshot: DownloadLibrarySnapshot): Boolean {
    // 元数据不完整不能说明对应分片为空
    return snapshot.rootEntriesComplete &&
        snapshot.sidecarEntriesComplete &&
        snapshot.audioEntriesWithoutMetadata.isEmpty()
}

internal fun missingFastIndexManifestResult(
    stableKey: String
): ManagedLibraryFastIndexMutationResult.Failed {
    val shard = stableKey.takeIf(String::isNotBlank)
        ?.let(ManagedLibraryFastIndex::shardFor)
        .orEmpty()
    return ManagedLibraryFastIndexMutationResult.Failed(
        shard = shard,
        error = IOException("managed library manifest is unavailable")
    )
}

internal fun fastIndexRootIdentity(root: RootHandle): String {
    return when (root) {
        is RootHandle.FileRoot -> {
            val path = runCatching { root.dir.canonicalPath }
                .getOrElse { root.dir.absolutePath }
            "file:$path"
        }
        is RootHandle.TreeRoot -> {
            val rawUri = root.tree.uri.toString()
            val identity = ManagedDownloadDirectoryIdentity.directoryIdentity(rawUri)
                ?: rawUri
            "tree:$identity"
        }
    }
}
