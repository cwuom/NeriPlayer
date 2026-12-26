package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import android.content.Context
import java.lang.ref.SoftReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadManagedAudioPolicy
import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadStorageLookup
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.snapshot.isNameOnlyPreview
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStorageSnapshotBuilder(
    private val snapshotBuildLock: Any,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val snapshotIndex: ManagedDownloadSnapshotIndex
) {
    /** 当前索引还是预览时用来比对的信息，受 [snapshotBuildLock] 保护，发布完整索引后就丢掉 */
    private var carriedMetadata = SoftReference<Pair<String, SnapshotMetadata>>(null)

    internal suspend fun buildDownloadLibrarySnapshot(
        context: Context,
        forceRefresh: Boolean = false,
        includeMetadataLessAudioForLegacyUpgrade: Boolean = false
    ): DownloadLibrarySnapshot = buildDownloadLibrarySnapshotImpl(context, forceRefresh, includeMetadataLessAudioForLegacyUpgrade)

    internal suspend fun buildLegacyUpgradeSnapshot(
        context: Context
    ): DownloadLibrarySnapshot = buildLegacyUpgradeSnapshotImpl(context)

    internal fun buildDownloadLibrarySnapshotBlocking(
        context: Context,
        forceRefresh: Boolean = false,
        includeMetadataLessAudioForLegacyUpgrade: Boolean = false
    ): DownloadLibrarySnapshot = buildDownloadLibrarySnapshotBlockingImpl(context, forceRefresh, includeMetadataLessAudioForLegacyUpgrade)

    internal suspend fun buildDownloadLibrarySnapshotImpl(
        context: Context,
        forceRefresh: Boolean = false,
        includeMetadataLessAudioForLegacyUpgrade: Boolean = false
    ): DownloadLibrarySnapshot = withContext(Dispatchers.IO) {
        buildDownloadLibrarySnapshotBlocking(
            context = context,
            forceRefresh = forceRefresh,
            includeMetadataLessAudioForLegacyUpgrade =
                includeMetadataLessAudioForLegacyUpgrade
        )
    }

    internal suspend fun buildLegacyUpgradeSnapshotImpl(
        context: Context
    ): DownloadLibrarySnapshot = withContext(Dispatchers.IO) {
        synchronized(snapshotBuildLock) {
            val root = directoryAccess.resolveRootBlocking(context)
            val cachedSnapshot = snapshotCacheStore.cachedSnapshot(
                context = context,
                restorePersisted = true
            )
            val rootRefresh = treeDirectories.refreshRootEntries(context, root)
            val rootEntries = rootRefresh.entries.filterNot(StoredEntry::isDirectory)
            val pendingAudioEntries = rootEntries.filter(StoredEntry::isPendingAudioWrite)
            val audioEntries = rootEntries.filter { entry ->
                !entry.isPendingAudioWrite && entry.extension in audioExtensions
            }
            val metadataEntriesByAudioName = rootEntries.asSequence()
                .filter { entry -> ManagedDownloadTreeNaming.isMetadataName(entry.name) }
                .mapNotNull { entry ->
                    ManagedDownloadTreeNaming.metadataAudioName(entry.name)?.let { audioName ->
                        audioName to entry
                    }
                }
                .groupBy { (audioName, _) -> audioName }
                .mapValues { (audioName, entries) ->
                    entries.minWithOrNull(
                        compareBy(
                            {
                                ManagedDownloadTreeNaming.metadataNameOrdinal(
                                    it.second.name,
                                    audioName
                                ) ?: Int.MAX_VALUE
                            },
                            { it.second.name }
                        )
                    )!!.second
                }
            val reusableCachedMetadata = selectReusableCachedDownloadedMetadata(
                currentEntries = metadataEntriesByAudioName,
                cachedSnapshot = cachedSnapshot
            )
            val coverEntries = treeDirectories.listSubdirectoryEntries(context, root, COVER_SUBDIRECTORY)
            snapshotIndex.compose(
                audioEntries = audioEntries,
                metadataEntries = metadataEntriesByAudioName.values.toList(),
                metadataByAudioName = reusableCachedMetadata,
                coverEntries = coverEntries,
                lyricEntries = emptyList(),
                rootEntriesComplete = rootRefresh.isComplete,
                pendingAudioEntries = pendingAudioEntries
            )
        }
    }

    internal fun buildDownloadLibrarySnapshotBlockingImpl(
        context: Context,
        forceRefresh: Boolean = false,
        includeMetadataLessAudioForLegacyUpgrade: Boolean = false
    ): DownloadLibrarySnapshot {
        if (!forceRefresh && !includeMetadataLessAudioForLegacyUpgrade) {
            // 增量快照可独立读取，不能让已提交歌曲排在无关的全目录扫描之后
            // 仍核查当前根目录权限，缓存不用于绕过授权或换根
            directoryAccess.resolveRootBlocking(context)
            snapshotCacheStore.cachedSnapshot(context, restorePersisted = false)?.let { return it }
        }
        return rebuildDownloadLibrarySnapshotBlocking(
            context, forceRefresh, includeMetadataLessAudioForLegacyUpgrade
        )
    }

    private fun rebuildDownloadLibrarySnapshotBlocking(
        context: Context,
        forceRefresh: Boolean,
        includeMetadataLessAudioForLegacyUpgrade: Boolean
    ): DownloadLibrarySnapshot = synchronized(snapshotBuildLock) {
        val startedAtMs = System.currentTimeMillis()
        // 先确认配置目录仍可写, 避免权限失效时恢复旧索引并误认为目录正常
        val root = directoryAccess.resolveRootBlocking(context)
        val cacheKey = rootKeyForResolvedRoot(root)
        val captured = snapshotCacheStore.captureSnapshot(
            context = context,
            restorePersisted = true
        )
        val cachedSnapshot = captured.snapshot
        if (!forceRefresh && !includeMetadataLessAudioForLegacyUpgrade) {
            cachedSnapshot?.let { return@synchronized it }
        }

        val libraryRefresh = treeDirectories.refreshDownloadLibraryEntries(context, root)
        val rootEntries = libraryRefresh.rootEntries.filterNot(StoredEntry::isDirectory)
        val temporaryEntries = temporaryRoot.readTemporaryDirectoryEntries(
            context = context,
            root = root,
            forceRefresh = forceRefresh,
            rootAlreadyRefreshed = true
        )
        val pendingAudioEntries = (rootEntries + temporaryEntries.entries)
            .filter(StoredEntry::isPendingAudioWrite)
            .distinctBy(StoredEntry::reference)
        val pendingAudioLogicalNames = pendingAudioEntries
            .mapTo(hashSetOf()) { entry ->
                ManagedDownloadTreeNaming.canonicalLookupName(entry.logicalName)
            }
        val audioEntries = rootEntries.filter {
            !it.isPendingAudioWrite && it.extension in audioExtensions
        }
        val metadataEntries = (rootEntries + temporaryEntries.entries.filter { entry ->
            entry.name.contains(PENDING_METADATA_SUFFIX, ignoreCase = true)
        }).filter { entry ->
            if (!ManagedDownloadTreeNaming.isMetadataName(entry.name)) {
                return@filter false
            }
            val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                ?: return@filter false
            !ManagedDownloadTreeNaming.isPendingMetadataName(
                actualName = entry.name,
                audioName = audioName
            ) || ManagedDownloadTreeNaming.canonicalLookupName(audioName) in
                pendingAudioLogicalNames
        }
        val snapshotMetadata = readSnapshotMetadata(
            context, metadataEntries, reusableMetadata(context, cacheKey, cachedSnapshot), forceRefresh
        )
        val (metadataEntriesByAudioName, metadataByAudioName, pendingMetadataByAudioName) = snapshotMetadata
        val coverEntries = if (libraryRefresh.sidecarEntriesComplete) {
            libraryRefresh.coverEntries
        } else {
            cachedSnapshot?.coverEntriesByName?.values?.toList()
                ?: libraryRefresh.coverEntries
        }
        val lyricEntries = if (libraryRefresh.sidecarEntriesComplete) {
            libraryRefresh.lyricEntries
        } else {
            cachedSnapshot?.lyricEntriesByName?.values?.toList()
                ?: libraryRefresh.lyricEntries
        }
        val coverEntriesByName = coverEntries.associateBy(StoredEntry::name)
        val lyricEntriesByName = lyricEntries.associateBy(StoredEntry::name)
        val allowMetadataLessAudio = includeMetadataLessAudioForLegacyUpgrade ||
            directoryAccess.shouldIndexMetadataLessAudio()
        val managedAudioNameIndex = ManagedDownloadManagedAudioPolicy.buildNameIndex(
                metadataAudioNames = metadataEntriesByAudioName.keys,
                coverEntryNames = coverEntriesByName.keys,
                lyricEntryNames = lyricEntriesByName.keys,
                allowMetadataLessAudio = allowMetadataLessAudio
        )
        val managedAudioEntries = audioEntries.filter { entry ->
            ManagedDownloadManagedAudioPolicy.shouldTreatAudioAsManaged(
                audioName = entry.name,
                nameIndex = managedAudioNameIndex
            )
        }
        val canonicalAudioEntries = ManagedDownloadStorageLookup.selectCanonicalAudioEntries(
            audioEntries = managedAudioEntries,
            metadataByAudioName = metadataByAudioName
        )
        val skippedForeignAudioCount = audioEntries.size - managedAudioEntries.size
        if (skippedForeignAudioCount > 0) {
            NPLogger.d(
                TAG,
                "跳过非托管音频扫描: total=${audioEntries.size}, managed=${managedAudioEntries.size}, skipped=$skippedForeignAudioCount"
            )
        }
        val snapshot = snapshotIndex.compose(
            audioEntries = canonicalAudioEntries,
            metadataEntries = metadataEntriesByAudioName.values.toList(),
            metadataByAudioName = metadataByAudioName,
            coverEntries = coverEntries,
            lyricEntries = lyricEntries,
            rootEntriesComplete = libraryRefresh.rootEntriesComplete && temporaryEntries.isComplete,
            rootEmptyConfirmationPending = libraryRefresh.rootEmptyConfirmationPending && temporaryEntries.isComplete,
            sidecarEntriesComplete = libraryRefresh.sidecarEntriesComplete,
            pendingAudioEntries = pendingAudioEntries,
            pendingMetadataByAudioName = pendingMetadataByAudioName
        )
        logRebuiltSnapshot(cacheKey, snapshot, forceRefresh, System.currentTimeMillis() - startedAtMs)
        if (!includeMetadataLessAudioForLegacyUpgrade) {
            val publication = snapshotCacheStore.publishSnapshotIfUnchanged(
                context, cacheKey, snapshot, expectedRevision = captured.revision
            )
            carryMetadata(cacheKey, snapshotMetadata.takeUnless { publication.published })
            // 并发提交或删除优先于本轮扫描，不能把未发布的旧目录视图交给调用方
            return@synchronized publication.snapshot
        }
        // 这次的结果不发布，留给紧接着的预热扫描，免得同一批文件又读一遍
        carryMetadata(cacheKey, snapshotMetadata.takeIf { cachedSnapshot.lacksMetadataFiles() })
        return@synchronized snapshot
    }

    private fun logRebuiltSnapshot(
        rootKey: String,
        snapshot: DownloadLibrarySnapshot,
        forceRefresh: Boolean,
        elapsedMs: Long
    ) {
        NPLogger.d(
            TAG,
            "下载目录扫描完成: root=$rootKey, force=$forceRefresh, audio=${snapshot.audioEntries.size}, " +
                "pending=${snapshot.pendingAudioEntries.size}, metadata=${snapshot.metadataByAudioName.size}, " +
                "covers=${snapshot.coverEntriesByName.size}, lyrics=${snapshot.lyricEntriesByName.size}, " +
                "rootComplete=${snapshot.rootEntriesComplete}, sidecarsComplete=${snapshot.sidecarEntriesComplete}, " +
                "elapsedMs=$elapsedMs"
        )
    }

    private data class SnapshotMetadata(
        val entriesByAudioName: Map<String, StoredEntry>,
        val metadataByAudioName: Map<String, DownloadedAudioMetadata>,
        val pendingMetadataByAudioName: Map<String, DownloadedAudioMetadata>
    )

    /** [current] 是当前索引，[earlier] 是上次运行存下的或刚扫过还没发布的 */
    private class ReusableMetadata(
        private val current: SnapshotMetadata?,
        private val earlier: SnapshotMetadata?
    ) {
        fun unchanged(audioName: String, entry: StoredEntry): DownloadedAudioMetadata? {
            // 这次运行里写过的信息文件以当前索引为准，不能拿更早的内容盖回去
            val source = current?.takeIf { audioName in it.entriesByAudioName } ?: earlier
            val metadata = source?.metadataByAudioName?.get(audioName)
            val cachedEntry = source?.entriesByAudioName?.get(audioName)
            return metadata?.takeIf { canReuseCachedDownloadedMetadata(cachedEntry, entry, it) }
        }
    }

    // 冷启动时当前索引只是预览，看不出信息文件变没变；拿上次存下的来比对，才不会每次启动都重读整库
    private fun reusableMetadata(
        context: Context,
        cacheKey: String,
        cachedSnapshot: DownloadLibrarySnapshot?
    ): ReusableMetadata {
        val earlier = if (cachedSnapshot.lacksMetadataFiles()) {
            carriedMetadata.get()?.takeIf { it.first == cacheKey }?.second
                ?: snapshotCacheStore.readSavedSnapshot(context, cacheKey)?.toSnapshotMetadata()
        } else {
            null
        }
        return ReusableMetadata(cachedSnapshot?.toSnapshotMetadata(), earlier)
    }

    private fun carryMetadata(cacheKey: String, metadata: SnapshotMetadata?) {
        carriedMetadata = SoftReference(metadata?.let { cacheKey to it })
    }

    private fun DownloadLibrarySnapshot?.lacksMetadataFiles(): Boolean = this == null || isNameOnlyPreview()

    private fun DownloadLibrarySnapshot.toSnapshotMetadata() =
        SnapshotMetadata(metadataEntriesByAudioName, metadataByAudioName, pendingMetadataByAudioName)

    private fun readSnapshotMetadata(
        context: Context,
        metadataEntries: List<StoredEntry>,
        reusable: ReusableMetadata,
        forceRefresh: Boolean
    ): SnapshotMetadata {
        val metadataEntriesByAudioName = metadataEntries
            .mapNotNull { entry ->
                ManagedDownloadTreeNaming.metadataAudioName(entry.name)?.let { audioName ->
                    audioName to entry
                }
            }
            .groupBy { it.first }
            .mapValues { (audioName, entries) ->
                entries.minWithOrNull(
                    compareBy(
                        { ManagedDownloadTreeNaming.metadataNameOrdinal(it.second.name, audioName) ?: Int.MAX_VALUE },
                        { it.second.name }
                    )
                )!!.second
        }
        val reusedMetadata = metadataEntriesByAudioName
            .mapNotNull { (audioName, entry) -> reusable.unchanged(audioName, entry)?.let { audioName to it } }
            .toMap()
        val parsedMetadata = metadata.parseDownloadedAudioMetadataBatch(
            context = context,
            entries = metadataEntriesByAudioName.filterKeys { it !in reusedMetadata }.toList(),
            requireAvailable = true
        )
        // 同一首歌对得上好几份信息文件时取排在前面的，所以沿用的和重读的要按目录里的顺序放回去
        val metadataByAudioName = linkedMapOf<String, DownloadedAudioMetadata>()
        metadataEntriesByAudioName.keys.forEach { audioName ->
            (reusedMetadata[audioName] ?: parsedMetadata[audioName])?.let { metadataByAudioName[audioName] = it }
        }
        val pendingMetadataEntriesByAudioName = metadataEntries
            .mapNotNull { entry ->
                if (!entry.name.contains(PENDING_METADATA_SUFFIX, ignoreCase = true)) {
                    return@mapNotNull null
                }
                ManagedDownloadTreeNaming.metadataAudioName(entry.name)?.let { audioName ->
                    audioName to entry
                }
            }
            .groupBy { it.first }
            .mapValues { (audioName, entries) ->
                entries.minWithOrNull(
                    compareBy(
                        { ManagedDownloadTreeNaming.metadataNameOrdinal(it.second.name, audioName) ?: Int.MAX_VALUE },
                        { it.second.name }
                    )
                )!!.second
            }
        val pendingMetadataEntriesToParse = pendingMetadataEntriesByAudioName
            .mapNotNull { (audioName, entry) ->
                if (metadataEntriesByAudioName[audioName] == entry) {
                    return@mapNotNull null
                }
                audioName to entry
            }
        val pendingMetadataByAudioName = buildMap {
            pendingMetadataEntriesByAudioName.forEach { (audioName, entry) ->
                val metadata = if (metadataEntriesByAudioName[audioName] == entry) {
                    metadataByAudioName[audioName]
                } else {
                    null
                }
                if (metadata != null) {
                    put(audioName, metadata)
                }
            }
            metadata.parseDownloadedAudioMetadataBatch(
                context = context,
                entries = pendingMetadataEntriesToParse,
                requireAvailable = true
            ).forEach { (audioName, metadata) ->
                if (metadata != null) {
                    put(audioName, metadata)
                }
            }
        }
        if (forceRefresh && reusedMetadata.isNotEmpty()) {
            NPLogger.d(
                TAG,
                "刷新下载目录复用未变化 metadata: reused=${reusedMetadata.size}, total=${metadataEntries.size}"
            )
        }
        return SnapshotMetadata(metadataEntriesByAudioName, metadataByAudioName, pendingMetadataByAudioName)
    }
}

internal fun canReuseCachedDownloadedMetadata(
    cachedEntry: StoredEntry?,
    currentEntry: StoredEntry,
    cachedMetadata: DownloadedAudioMetadata?
): Boolean {
    return canReuseCachedDownloadedMetadataImpl(cachedEntry, currentEntry, cachedMetadata)
}

internal fun selectReusableCachedDownloadedMetadata(
    currentEntries: Map<String, StoredEntry>,
    cachedSnapshot: DownloadLibrarySnapshot?
): Map<String, DownloadedAudioMetadata> {
    return selectReusableCachedDownloadedMetadataImpl(currentEntries, cachedSnapshot)
}

internal fun shouldSkipRedundantForcedSidecarRefresh(
    requestedSnapshot: DownloadLibrarySnapshot,
    activeSnapshot: DownloadLibrarySnapshot?,
    respectThrottle: Boolean
): Boolean {
    return shouldSkipRedundantForcedSidecarRefreshImpl(requestedSnapshot, activeSnapshot, respectThrottle)
}

internal fun emptyDownloadLibrarySnapshot(): DownloadLibrarySnapshot {
    return emptyDownloadLibrarySnapshotImpl()
}

internal fun canReuseCachedDownloadedMetadataImpl(
    cachedEntry: StoredEntry?,
    currentEntry: StoredEntry,
    cachedMetadata: DownloadedAudioMetadata?
): Boolean {
    return cachedMetadata != null &&
        cachedEntry != null &&
        cachedEntry.reference == currentEntry.reference &&
        cachedEntry.sizeKnown && currentEntry.sizeKnown &&
        cachedEntry.sizeBytes == currentEntry.sizeBytes &&
        cachedEntry.lastModifiedMs > 0L &&
        cachedEntry.lastModifiedMs == currentEntry.lastModifiedMs
}

internal fun selectReusableCachedDownloadedMetadataImpl(
    currentEntries: Map<String, StoredEntry>,
    cachedSnapshot: DownloadLibrarySnapshot?
): Map<String, DownloadedAudioMetadata> {
    if (cachedSnapshot == null) return emptyMap()
    return currentEntries.mapNotNull { (audioName, currentEntry) ->
        val cachedEntry = cachedSnapshot.metadataEntriesByAudioName[audioName]
        val cachedMetadata = cachedSnapshot.metadataByAudioName[audioName]
        if (
            canReuseCachedDownloadedMetadata(
                cachedEntry = cachedEntry,
                currentEntry = currentEntry,
                cachedMetadata = cachedMetadata
            )
        ) {
            audioName to checkNotNull(cachedMetadata)
        } else {
            null
        }
    }.toMap()
}

internal fun shouldSkipRedundantForcedSidecarRefreshImpl(
    requestedSnapshot: DownloadLibrarySnapshot,
    activeSnapshot: DownloadLibrarySnapshot?,
    respectThrottle: Boolean
): Boolean {
    return !respectThrottle &&
        activeSnapshot === requestedSnapshot &&
        requestedSnapshot.sidecarEntriesComplete
}

internal fun emptyDownloadLibrarySnapshotImpl(): DownloadLibrarySnapshot {
    return composeSnapshot(
        audioEntries = emptyList(),
        metadataEntries = emptyList(),
        metadataByAudioName = emptyMap(),
        coverEntries = emptyList(),
        lyricEntries = emptyList()
    )
}
