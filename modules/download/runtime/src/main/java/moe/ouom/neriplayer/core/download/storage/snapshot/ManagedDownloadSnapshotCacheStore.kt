package moe.ouom.neriplayer.core.download.storage.snapshot

import android.content.Context
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactPlanner
import moe.ouom.neriplayer.core.download.storage.SNAPSHOT_CACHE_PERSIST_DEBOUNCE_MS
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket
import moe.ouom.neriplayer.core.download.StoredEntry

internal interface ManagedDownloadSnapshotPersistenceStore {
    suspend fun restore(
        expectedKey: String? = null
    ): Pair<String, DownloadLibrarySnapshot>?

    suspend fun persist(
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot
    ): Boolean

    /** 返回存下的索引是否真的已经不在了 */
    suspend fun clear(): Boolean
}

/** 下载还没收尾时的临时文件，删掉它们不影响已下载的歌；文件夹名和歌名里也可能带着这些标记，要按完整后缀认 */
private fun isTemporaryReference(reference: String): Boolean {
    val name = reference.replace("%2F", "/", ignoreCase = true).substringAfterLast('/').replace("%20", " ")
    val audioName = ManagedDownloadTreeNaming.metadataAudioName(name)
    return ManagedDownloadPendingAudioWriteNames.isArtifactName(name) ||
        audioName != null && ManagedDownloadTreeNaming.isPendingMetadataName(name, audioName)
}

internal class ManagedDownloadSnapshotCacheStore(
    private val scope: CoroutineScope,
    private val cacheKeyProvider: (Context) -> String,
    persistenceStoreProvider: (Context) -> ManagedDownloadSnapshotPersistenceStore =
        { context -> ManagedDownloadSnapshotRoomStore(context) }
) {
    private val persistenceStoreProvider = SharedSnapshotPersistence(persistenceStoreProvider)

    data class SnapshotRead(
        val snapshot: DownloadLibrarySnapshot?,
        val revision: Long,
        val cacheKey: String
    )

    data class SnapshotPublication(
        val snapshot: DownloadLibrarySnapshot,
        val published: Boolean
    )

    data class SnapshotSelection(
        val snapshot: DownloadLibrarySnapshot,
        val accepted: Boolean
    )

    private data class SnapshotCache(
        val key: String,
        val snapshot: DownloadLibrarySnapshot
    )

    @Volatile
    private var snapshotCache: SnapshotCache? = null

    @Volatile
    private var snapshotPersistJob: Job? = null

    @Volatile
    private var snapshotClearJob: Job? = null

    @Volatile
    private var snapshotClearInFlight: Boolean = false

    @Volatile
    private var snapshotGeneration: Long = 0L

    @Volatile
    private var snapshotRevision: Long = 0L

    private val coverRevisionState = MutableStateFlow(0L)
    val coverRevision: StateFlow<Long> = coverRevisionState.asStateFlow()

    private val snapshotMutationLock = Any()
    private val snapshotPersistenceLock = Any()
    // 索引带着整库歌词，冷启动时多个入口同时读取会把同一份文件解析好几遍
    private val snapshotRestoreLock = Any()
    // Room 和磁盘清理必须与延迟写入串行，避免旧快照在 invalidate 后复活
    private val snapshotPersistenceIoMutex = Mutex()

    fun currentKey(context: Context): String {
        return cacheKeyProvider(context.applicationContext)
    }

    fun peekSnapshot(): DownloadLibrarySnapshot? {
        return synchronized(snapshotMutationLock) { snapshotCache?.snapshot }
    }

    fun snapshotRevision(): Long = snapshotRevision

    /** 删过歌或整份作废过就会变，在这之前扫到的内容不能再沿用 */
    @Volatile
    var removalRevision: Long = 0L
        private set

    /** 存下的索引已经反映到第几次删除 */
    @Volatile
    private var savedRemovalRevision: Long = 0L

    fun captureSnapshot(
        context: Context,
        restorePersisted: Boolean = true
    ): SnapshotRead {
        val appContext = context.applicationContext
        cachedSnapshot(appContext, restorePersisted)
        return synchronized(snapshotMutationLock) {
            val cacheKey = currentKey(appContext)
            SnapshotRead(
                snapshot = snapshotCache?.takeIf { it.key == cacheKey }?.snapshot,
                revision = snapshotRevision,
                cacheKey = cacheKey
            )
        }
    }

    fun ensureReady(context: Context): Boolean {
        val appContext = context.applicationContext
        val cacheKey = currentKey(appContext)
        val currentCache = snapshotCache
        if (currentCache?.key == cacheKey) {
            return true
        }
        return restorePersisted(appContext, expectedKey = cacheKey) != null
    }

    fun cachedSnapshot(
        context: Context,
        restorePersisted: Boolean = true
    ): DownloadLibrarySnapshot? {
        val appContext = context.applicationContext
        val cacheKey = currentKey(appContext)
        snapshotCache
            ?.takeIf { it.key == cacheKey }
            ?.snapshot
            ?.let { return it }
        if (!restorePersisted) {
            return null
        }
        return restorePersisted(appContext, expectedKey = cacheKey)
    }

    /** 只读出上次存下的索引供比对，不改动当前索引 */
    fun readSavedSnapshot(context: Context, cacheKey: String): DownloadLibrarySnapshot? {
        if (Looper.getMainLooper()?.let { it == Looper.myLooper() } == true) return null
        if (synchronized(snapshotPersistenceLock) { snapshotClearInFlight }) return null
        return runCatching {
            runBlocking { persistenceStoreProvider(context.applicationContext).restore(cacheKey)?.second }
        }.onFailure { error ->
            NPLogger.w("ManagedDownloadStorage", "读取存下的下载索引失败，改为重读信息文件: ${error.message}", error)
        }.getOrNull()
    }

    fun putSnapshot(
        context: Context,
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot
    ) {
        synchronized(snapshotMutationLock) {
            putSnapshotLocked(context.applicationContext, cacheKey, snapshot)
        }
    }

    fun putSnapshotIfUnchanged(
        context: Context,
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot,
        expectedRevision: Long
    ): Boolean {
        return publishSnapshotIfUnchanged(
            context = context,
            cacheKey = cacheKey,
            snapshot = snapshot,
            expectedRevision = expectedRevision
        ).published
    }

    fun publishSnapshotIfUnchanged(
        context: Context,
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot,
        expectedRevision: Long
    ): SnapshotPublication {
        val appContext = context.applicationContext
        return synchronized(snapshotMutationLock) {
            val activeKey = currentKey(appContext)
            if (snapshotRevision != expectedRevision || activeKey != cacheKey) {
                return@synchronized SnapshotPublication(
                    snapshot = currentSnapshotOrPartialLocked(activeKey),
                    published = false
                )
            }
            putSnapshotLocked(appContext, cacheKey, snapshot)
            SnapshotPublication(snapshot = snapshot, published = true)
        }
    }

    fun selectSnapshotIfUnchanged(
        context: Context,
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot,
        expectedRevision: Long
    ): SnapshotSelection {
        val appContext = context.applicationContext
        return synchronized(snapshotMutationLock) {
            val activeKey = currentKey(appContext)
            if (snapshotRevision != expectedRevision || activeKey != cacheKey) {
                return@synchronized SnapshotSelection(
                    snapshot = currentSnapshotOrPartialLocked(activeKey),
                    accepted = false
                )
            }
            SnapshotSelection(snapshot = snapshot, accepted = true)
        }
    }

    fun currentSnapshotOrPartial(
        context: Context
    ): DownloadLibrarySnapshot {
        val appContext = context.applicationContext
        return synchronized(snapshotMutationLock) {
            currentSnapshotOrPartialLocked(currentKey(appContext))
        }
    }

    private fun currentSnapshotOrPartialLocked(
        activeKey: String
    ): DownloadLibrarySnapshot {
        return snapshotCache
            ?.takeIf { it.key == activeKey }
            ?.snapshot
            ?: partialSnapshot()
    }

    private fun putSnapshotLocked(
        context: Context,
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot
    ) {
        replaceSnapshotLocked(SnapshotCache(key = cacheKey, snapshot = snapshot))
        schedulePersist(context.applicationContext, cacheKey)
    }

    private fun replaceSnapshotLocked(replacement: SnapshotCache?) {
        val coverChanged = coverLookupChanged(snapshotCache, replacement)
        snapshotCache = replacement
        snapshotRevision += 1L
        if (coverChanged) {
            coverRevisionState.value += 1L
        }
    }

    private fun coverLookupChanged(previous: SnapshotCache?, replacement: SnapshotCache?): Boolean {
        if (previous == null || replacement == null || previous.key != replacement.key) {
            return previous?.snapshot?.hasCoverLookupEntries() == true ||
                replacement?.snapshot?.hasCoverLookupEntries() == true
        }
        val old = previous.snapshot
        val new = replacement.snapshot
        if (old === new || (!old.hasCoverLookupEntries() && !new.hasCoverLookupEntries())) return false
        return old.audioEntries != new.audioEntries ||
            old.rootEntriesComplete != new.rootEntriesComplete ||
            old.coverEntriesByName != new.coverEntriesByName ||
            !hasSameCoverLookupMetadata(old.metadataByAudioName, new.metadataByAudioName) ||
            hasChangedMetadataCoverReferences(old, new)
    }

    private fun DownloadLibrarySnapshot.hasCoverLookupEntries(): Boolean =
        audioEntries.isNotEmpty() || coverEntriesByName.isNotEmpty()

    private fun hasSameCoverLookupMetadata(
        previous: Map<String, DownloadedAudioMetadata>,
        replacement: Map<String, DownloadedAudioMetadata>
    ): Boolean {
        if (previous === replacement) return true
        if (previous.size != replacement.size) return false
        // 规范化后的文件名或引用相同，查找时会优先选取先出现的元数据
        val replacementEntries = replacement.entries.iterator()
        return previous.entries.all { (name, metadata) ->
            val entry = replacementEntries.next()
            name == entry.key && metadata.hasSameCoverLookupInputs(entry.value)
        }
    }

    private fun DownloadedAudioMetadata.hasSameCoverLookupInputs(other: DownloadedAudioMetadata): Boolean =
        stableKey == other.stableKey &&
            songId == other.songId &&
            mediaUri == other.mediaUri &&
            channelId == other.channelId &&
            audioId == other.audioId &&
            subAudioId == other.subAudioId &&
            audioFileName == other.audioFileName &&
            coverPath == other.coverPath &&
            downloadFinalized == other.downloadFinalized &&
            audioPublicationPending == other.audioPublicationPending &&
            metadataEmbeddingState == other.metadataEmbeddingState

    private fun hasChangedMetadataCoverReferences(
        previous: DownloadLibrarySnapshot,
        replacement: DownloadLibrarySnapshot
    ): Boolean {
        if (previous.knownReferences.hasSameIterationOrder(replacement.knownReferences) &&
            previous.lyricEntriesByName.values.hasSameIterationOrder(replacement.lyricEntriesByName.values)
        ) {
            return false
        }
        // 旧快照的封面引用也可能通过其它目录中的同一文件解析
        return previous.metadataByAudioName.values.any { metadata ->
            val reference = metadata.coverPath ?: return@any false
            ManagedDownloadArtifactPlanner.trustedMetadataReference(reference, previous) !=
                ManagedDownloadArtifactPlanner.trustedMetadataReference(reference, replacement)
        }
    }

    private fun <T> Collection<T>.hasSameIterationOrder(other: Collection<T>): Boolean {
        if (this === other) return true
        if (size != other.size) return false
        val entries = other.iterator()
        return all { it == entries.next() }
    }

    fun restorePersisted(
        context: Context,
        expectedKey: String? = null
    ): DownloadLibrarySnapshot? {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Looper.myLooper() == mainLooper) {
            return null
        }
        val appContext = context.applicationContext
        return synchronized(snapshotRestoreLock) {
            val current = snapshotCache?.takeIf { it.key == expectedKey }
            current?.snapshot ?: restorePersistedLocked(appContext, expectedKey)
        }
    }

    private fun restorePersistedLocked(
        appContext: Context,
        expectedKey: String?
    ): DownloadLibrarySnapshot? {
        val generation = synchronized(snapshotPersistenceLock) {
            if (snapshotClearInFlight) {
                return null
            }
            snapshotGeneration
        }
        val restored = readPersisted(appContext, expectedKey) ?: return null
        NPLogger.d(
            "ManagedDownloadStorage",
            "恢复下载索引: key=${restored.first}, " +
                "audio=${restored.second.audioEntries.size}, rootComplete=${restored.second.rootEntriesComplete}"
        )
        return synchronized(snapshotMutationLock) {
            val restoreStillValid = synchronized(snapshotPersistenceLock) {
                generation == snapshotGeneration && !snapshotClearInFlight
            }
            if (!restoreStillValid) {
                return@synchronized null
            }
            val currentCache = snapshotCache
            if (currentCache?.key == restored.first) {
                currentCache.snapshot
            } else {
                replaceSnapshotLocked(SnapshotCache(key = restored.first, snapshot = restored.second))
                restored.second
            }
        }
    }

    private fun readPersisted(
        appContext: Context,
        expectedKey: String?
    ): Pair<String, DownloadLibrarySnapshot>? {
        return runCatching {
            runBlocking {
                persistenceStoreProvider(appContext).restore(expectedKey)
            }
        }.getOrElse { error ->
            // 只有数据库标记写不进去才需要绕开它直接读文件，读不出内容时重读一遍结果不会变
            NPLogger.w(
                "ManagedDownloadStorage",
                "读取下载索引失败，直接读取磁盘快照: ${error.message}",
                error
            )
            ManagedDownloadSnapshotDiskCache.restore(appContext, expectedKey)
        }
    }

    fun updateAfterMetadataWrite(
        context: Context,
        metadataEntry: StoredEntry,
        metadata: DownloadedAudioMetadata
    ): Boolean {
        val appContext = context.applicationContext
        val cacheKey = currentKey(appContext)
        if (snapshotCache?.key != cacheKey) {
            restorePersisted(appContext, expectedKey = cacheKey)
        }
        return synchronized(snapshotMutationLock) {
            val currentSnapshot = snapshotCache
                ?.takeIf { it.key == cacheKey }
                ?.snapshot
                ?: partialSnapshot()
            val updatedSnapshot = ManagedDownloadSnapshotIndex.applyMetadataWrite(
                snapshot = currentSnapshot,
                metadataEntry = metadataEntry,
                metadata = metadata
            )
            putSnapshotLocked(appContext, cacheKey, updatedSnapshot)
            true
        }
    }

    fun updateAfterStoredEntryWrite(
        context: Context,
        storedEntry: StoredEntry,
        bucket: SnapshotEntryBucket
    ): Boolean {
        val appContext = context.applicationContext
        val cacheKey = currentKey(appContext)
        if (snapshotCache?.key != cacheKey) {
            restorePersisted(appContext, expectedKey = cacheKey)
        }
        return synchronized(snapshotMutationLock) {
            val currentSnapshot = snapshotCache
                ?.takeIf { it.key == cacheKey }
                ?.snapshot
                ?: partialSnapshot()
            val updatedSnapshot = ManagedDownloadSnapshotIndex.applyStoredEntryWrite(
                snapshot = currentSnapshot,
                storedEntry = storedEntry,
                bucket = bucket
            )
            putSnapshotLocked(appContext, cacheKey, updatedSnapshot)
            true
        }
    }

    /**
     * core 提交发生在首次完整目录扫描之前时，先保留已知条目供播放和收尾使用
     * 目录完整性标记保持为 false，避免把局部快照误当成全量扫描结果
     */
    private fun partialSnapshot(): DownloadLibrarySnapshot {
        return ManagedDownloadSnapshotIndex.compose(
            audioEntries = emptyList(),
            metadataEntries = emptyList(),
            metadataByAudioName = emptyMap(),
            coverEntries = emptyList(),
            lyricEntries = emptyList(),
            rootEntriesComplete = false,
            sidecarEntriesComplete = false
        )
    }

    fun updateAfterDelete(
        context: Context,
        deletedReferences: Set<String>,
        temporaryOnly: Boolean = deletedReferences.all(::isTemporaryReference)
    ): Boolean {
        if (deletedReferences.isEmpty()) {
            return true
        }
        val appContext = context.applicationContext
        val cacheKey = currentKey(appContext)
        if (snapshotCache?.key != cacheKey) {
            restorePersisted(appContext, expectedKey = cacheKey)
        }
        var clearJobToStart: Job? = null
        val updated = synchronized(snapshotMutationLock) {
            val currentSnapshot = snapshotCache
                ?.takeIf { it.key == cacheKey }
                ?.snapshot
                ?: run {
                    // 没有可更新的内存快照时必须清掉持久化副本，否则后续恢复会复活已删条目
                    clearJobToStart = invalidateLocked(appContext)
                    return@synchronized true
                }
            val updatedSnapshot = ManagedDownloadSnapshotIndex.applyReferenceDeletes(
                snapshot = currentSnapshot,
                references = deletedReferences
            )
            putSnapshotLocked(appContext, cacheKey, updatedSnapshot)
            if (!temporaryOnly) {
                removalRevision += 1L
                // 没列全的索引不会写进文件，文件里还留着已删条目，只能整份清掉，等扫描完再存
                if (!updatedSnapshot.rootEntriesComplete) clearJobToStart = discardPersistedLocked(appContext)
            }
            true
        }
        startSnapshotClear(clearJobToStart, appContext)
        return updated
    }

    fun invalidate(context: Context? = null) {
        val appContext = context?.applicationContext
        val clearJobToStart = synchronized(snapshotMutationLock) {
            invalidateLocked(appContext)
        }
        startSnapshotClear(clearJobToStart, appContext)
    }

    private fun invalidateLocked(appContext: Context?): Job? {
        replaceSnapshotLocked(null)
        removalRevision += 1L
        return discardPersistedLocked(appContext)
    }

    private fun discardPersistedLocked(appContext: Context?): Job? {
        var clearJobToStart: Job? = null
        // 没有 context 是换目录设置，不是删歌，存下的索引照留
        if (appContext == null) savedRemovalRevision = removalRevision
        synchronized(snapshotPersistenceLock) {
            snapshotGeneration += 1L
            snapshotPersistJob?.cancel()
            snapshotPersistJob = null
            if (appContext != null) {
                snapshotClearInFlight = true
                if (snapshotClearJob?.isCompleted != false) {
                    val clearJob = scope.launch(start = CoroutineStart.LAZY) {
                        snapshotPersistenceIoMutex.withLock { clearPersisted(appContext) }
                    }
                    snapshotClearJob = clearJob
                    clearJobToStart = clearJob
                }
            } else if (snapshotClearJob?.isCompleted != false) {
                snapshotClearJob = null
                snapshotClearInFlight = false
            }
        }
        return clearJobToStart
    }

    private fun startSnapshotClear(clearJob: Job?, appContext: Context?) {
        val job = clearJob ?: return
        job.invokeOnCompletion {
            var shouldReschedulePersist = false
            synchronized(snapshotPersistenceLock) {
                if (snapshotClearJob === job) {
                    snapshotClearJob = null
                    snapshotClearInFlight = false
                    shouldReschedulePersist = true
                }
            }
            if (shouldReschedulePersist && appContext != null) {
                val currentCache = synchronized(snapshotMutationLock) { snapshotCache }
                currentCache?.let { schedulePersist(appContext, it.key) }
            }
        }
        job.start()
    }

    private fun schedulePersist(
        context: Context,
        expectedKey: String
    ) {
        val appContext = context.applicationContext
        synchronized(snapshotPersistenceLock) {
            snapshotPersistJob?.cancel()
            snapshotPersistJob = scope.launch {
                delay(SNAPSHOT_CACHE_PERSIST_DEBOUNCE_MS.milliseconds)
                val clearJob = synchronized(snapshotPersistenceLock) {
                    snapshotClearJob?.takeUnless(Job::isCompleted)
                }
                clearJob?.join()
                snapshotPersistenceIoMutex.withLock { persistCurrentSnapshot(appContext, expectedKey) }
            }
        }
    }

    private suspend fun persistCurrentSnapshot(context: Context, expectedKey: String) {
        val (currentCache, removals) = synchronized(snapshotMutationLock) {
            synchronized(snapshotPersistenceLock) {
                snapshotCache?.takeIf { it.key == expectedKey && !snapshotClearInFlight } to removalRevision
            }
        }
        if (currentCache == null) return
        if (currentCache.snapshot.rootEntriesComplete) {
            val persisted = persistenceStoreProvider(context).persist(currentCache.key, currentCache.snapshot)
            if (persisted) savedRemovalRevision = removals
        } else if (removals != savedRemovalRevision) {
            // 启动预览和没列全的扫描随时能重来，不写进文件；但文件里还留着已删的歌时要清掉
            clearPersisted(context)
        }
    }

    /** 没删成就不算数，下次保存时会再清一遍 */
    private suspend fun clearPersisted(context: Context) {
        val removals = removalRevision
        if (persistenceStoreProvider(context).clear()) savedRemovalRevision = removals
    }
}
