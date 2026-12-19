@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive

import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.sync.SyncData
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Bridge
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Format
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Bridge
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Format
import moe.ouom.neriplayer.data.sync.archive.v5.SyncSharedLegacyStore
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveExpandedLimits
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveMetadataLimits
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveMetadataBudget
import moe.ouom.neriplayer.data.sync.archive.budget.requireV4SharedCapacity

class SyncArchiveRepository private constructor(
    cacheDirectory: File,
    private val beforeNormalization: (SyncData) -> Unit,
    private val legacyRecovery: SyncLegacyLyricRecovery?,
    private val metadataLimits: SyncArchiveMetadataLimits,
    private val expandedLimits: SyncArchiveExpandedLimits = SyncArchiveExpandedLimits.forHeap()
) {
    constructor(cacheDirectory: File, beforeNormalization: (SyncData) -> Unit = {}) :
        this(cacheDirectory, beforeNormalization, null, SyncArchiveMetadataLimits())

    constructor(cacheDirectory: File, legacyRecovery: SyncLegacyLyricRecovery, beforeNormalization: (SyncData) -> Unit = {}) :
        this(cacheDirectory, beforeNormalization, legacyRecovery, SyncArchiveMetadataLimits())

    internal constructor(cacheDirectory: File,
        metadataLimits: SyncArchiveMetadataLimits,
        legacyRecovery: SyncLegacyLyricRecovery? = null,
        expandedLimits: SyncArchiveExpandedLimits = SyncArchiveExpandedLimits.forHeap(),
        beforeNormalization: (SyncData) -> Unit = {}) :
        this(cacheDirectory, beforeNormalization, legacyRecovery, metadataLimits, expandedLimits)

    private val cache = SyncArchiveCache(cacheDirectory)
    private val bridge = SyncArchiveV4Bridge(cacheDirectory, cache)
    private val expanded = SyncArchiveV5Bridge(cacheDirectory, cache::trim)
    private val legacyArchive = SyncLegacyLyricArchive(cache, metadataLimits)
    private val retainedSource = SyncRetainedLegacySource(cacheDirectory)
    private val sharedLegacy = SyncSharedLegacyStore(cacheDirectory)
    private var legacySource: SyncLegacyLyricSource? = null
    private var capturedLegacyObjects = emptyList<SyncArchiveRef>()
    val playbackDatasets by lazy { FileSyncPlaybackDatasetStore(File(cacheDirectory, "playback-staging")) }
    var lastReferencedPaths: Set<String> = emptySet()
        private set

    fun captureLegacyLyrics(data: SyncData) {
        sharedLegacy.clear()
        expanded.forget()
        val captured = try {
            legacyArchive.capture(data)
        } catch (_: SyncArchiveCapacityException) {
            // 旧来源本身就放不进 V4，直接转成共享正文的形式，等发布时走 V5
            sharedLegacy.capture(legacyArchive.candidates(data), expandedLimits.lyricBytes)
            null
        }
        retainedSource.invalidate()
        legacySource = captured?.source
        capturedLegacyObjects = captured?.objects.orEmpty()
    }

    suspend fun prepareCancellable(data: SyncData): SyncPreparedArchive {
        val context = coroutineContext
        return prepare(data) { context.ensureActive() }
    }

    suspend fun prepareCancellable(dataset: SyncDataset): SyncPreparedArchive = prepareV4(dataset, requireShared = false)

    private suspend fun prepareV4(dataset: SyncDataset, requireShared: Boolean): SyncPreparedArchive = prepareSafely {
        val context = coroutineContext
        val original = prepareOriginal(dataset, requireShared) { context.ensureActive() }
        bridge.prepare(original, retainedSource.resolve(legacySource), retainedSource.checksum, lastReferencedPaths) { context.ensureActive() }
    }

    /**
     * 放得下时继续发布 V4，其他设备无需升级；放不下或远端已经是 V5 时才使用 V5。
     *
     * [remoteProtocol] 为空表示远端没有任何备份；[expansionApproved] 表示用户已同意升级，V4 放得下也直接用 V5。
     * [authorizeExpansion] 负责确认其他设备都能读取 V5，未获许可时抛出异常，此时远端保持原样。
     */
    suspend fun prepareAdaptive(dataset: SyncDataset, remoteProtocol: Int?, expansionApproved: Boolean = false,
        authorizeExpansion: suspend () -> Unit): SyncPreparedArchive {
        if (!expansionApproved && (remoteProtocol == null || remoteProtocol < SyncArchiveV5Format.PROTOCOL)) {
            prepareWithinV4(dataset)?.let { return it }
            if (remoteProtocol != null) authorizeExpansion()
        }
        return prepareExpanded(dataset)
    }

    private suspend fun prepareWithinV4(dataset: SyncDataset): SyncPreparedArchive? {
        if (sharedLegacy.current != null) return null
        return try {
            prepareV4(dataset, requireShared = true)
        } catch (_: SyncArchiveCapacityException) {
            if (!compactLegacySource()) return null
            try { prepareV4(dataset, requireShared = true) } catch (_: SyncArchiveCapacityException) { null }
        }
    }

    /** 早期版本写出的来源带有大量只差展示字段的重复候选，去重后往往仍能留在 V4 */
    private suspend fun compactLegacySource(): Boolean {
        val source = legacySource ?: return false
        val context = coroutineContext
        val data = readLegacySource(source) { context.ensureActive() }
        val compacted = legacyArchive.capture(data) ?: return false
        if (compacted.source.rawDataBytes >= source.rawDataBytes) return false
        retainedSource.invalidate()
        legacySource = compacted.source
        capturedLegacyObjects = compacted.objects
        return true
    }

    suspend fun prepareExpanded(dataset: SyncDataset): SyncPreparedArchive = prepareSafely {
        val context = coroutineContext
        val checkActive = { context.ensureActive() }
        legacySource?.let { source ->
            val data = readLegacySource(source, checkActive)
            sharedLegacy.capture(data.lyricOverrides.asSequence(), expandedLimits.lyricBytes, checkActive)
        }
        val budget = SyncArchiveMetadataBudget(expandedLimits.metadata)
        expanded.prepare(SyncArchiveRecords.header(dataset.data), sharedLegacy.current, expandedLimits.lyricBytes, checkActive) { output, lyrics ->
            SyncArchiveRecords.writeDataset(dataset, output, checkActive, budget, lyrics).also {
                sharedLegacy.current?.let { verifyLegacyBudget(it.records, it.rawBytes, it.frames.inputStream().buffered(), budget, checkActive) }
            }
        }.also { cache.trim(it.paths) }
    }

    /** 重新编码会得到新的合法哈希，本机保留的来源如有损坏必须先认出来，不能带着错误内容发布 */
    private fun readLegacySource(source: SyncLegacyLyricSource, checkActive: () -> Unit): SyncData {
        val retained = retainedSource.resolve(source) != null
        val digest = MessageDigest.getInstance("SHA-256")
        val data = DigestInputStream(openLegacySource(source).buffered(), digest).use { legacyArchive.read(source, it, checkActive = checkActive) }
        require(!retained || SyncArchiveCodec.hex(digest.digest()) == retainedSource.checksum) { "Retained legacy lyric checksum mismatch" }
        return data
    }

    private fun openLegacySource(source: SyncLegacyLyricSource): InputStream =
        retainedSource.resolve(source)?.inputStream() ?: bridge.openLegacy(source.root)

    private suspend fun prepareOriginal(dataset: SyncDataset, requireShared: Boolean, checkActive: () -> Unit): SyncPreparedArchive {
        val budget = SyncArchiveMetadataBudget(metadataLimits)
        val chunks = ArrayList<SyncArchiveRef>()
        val objects = LinkedHashMap<String, SyncArchiveRef>()
        val chunker = SyncContentChunker { raw ->
            checkActive()
            val ref = cache.store(raw, index = false)
            chunks.add(ref)
            objects[ref.path] = ref
        }
        val records = chunker.use { SyncArchiveRecords.writeDataset(dataset, it, checkActive, budget) }
        verifyLegacyBudget(budget, checkActive)
        if (requireShared) {
            // 桌面端还会计入帧头，并为每条播放记录先补一个空的歌曲对象
            requireSharedCapacity(records, chunker.totalBytes, budget.writtenObjects + dataset.data.recentPlays.size + 1)
        }
        checkActive()
        val root = buildTree(chunks, objects, checkActive)
        addLegacyObjects(objects)
        val manifest = SyncArchiveManifest(3, SyncArchiveRecords.header(dataset.data), root,
            records, chunker.totalBytes, chunks.size.toLong(), legacySource)
        return SyncPreparedArchive(SyncArchiveCodec.manifest(manifest), protectedPaths(objects.keys), cache, objects.values.toList())
    }

    fun prepare(data: SyncData, checkActive: () -> Unit = {}): SyncPreparedArchive = prepareSafely {
        bridge.prepare(prepareOriginal(data, checkActive), retainedSource.resolve(legacySource), retainedSource.checksum, lastReferencedPaths, checkActive)
    }

    internal fun prepareOriginal(data: SyncData, checkActive: () -> Unit = {}): SyncPreparedArchive {
        val budget = SyncArchiveMetadataBudget(metadataLimits)
        val chunks = ArrayList<SyncArchiveRef>()
        val objects = LinkedHashMap<String, SyncArchiveRef>()
        val chunker = SyncContentChunker { raw ->
            checkActive()
            val ref = cache.store(raw, index = false)
            chunks.add(ref)
            objects[ref.path] = ref
        }
        val records = chunker.use { SyncArchiveRecords.write(data, it, checkActive, budget) }
        verifyLegacyBudget(budget, checkActive)
        checkActive()
        val root = buildTree(chunks, objects, checkActive)
        addLegacyObjects(objects)
        val manifest = SyncArchiveManifest(3, SyncArchiveRecords.header(data), root,
            records, chunker.totalBytes, chunks.size.toLong(), legacySource)
        return SyncPreparedArchive(SyncArchiveCodec.manifest(manifest), protectedPaths(objects.keys), cache, objects.values.toList())
    }

    private fun verifyLegacyBudget(budget: SyncArchiveMetadataBudget, checkActive: () -> Unit) {
        val source = legacySource ?: return
        verifyLegacyBudget(source.recordCount, source.rawDataBytes, openLegacySource(source), budget, checkActive)
    }

    private fun verifyLegacyBudget(records: Long, rawBytes: Long, input: InputStream, budget: SyncArchiveMetadataBudget, checkActive: () -> Unit) {
        input.use { legacyArchive.verifyBudget(records, rawBytes, it, budget, checkActive) }
    }

    /** 桌面端把统计、帧头和嵌套对象都计入总量，超出时它读不回这份归档，即使本机可以 */
    private fun requireSharedCapacity(records: Long, rawBytes: Long, objects: Long) {
        val legacy = legacySource
        requireV4SharedCapacity(records + (legacy?.recordCount ?: 0L), rawBytes + (legacy?.rawDataBytes ?: 0L), objects)
    }

    private inline fun prepareSafely(block: () -> SyncPreparedArchive): SyncPreparedArchive = try {
        block()
    } catch (failure: Throwable) {
        cleanFailedOperation(failure, lastReferencedPaths)
        throw failure
    }

    private fun cleanFailedOperation(failure: Throwable, rollbackPaths: Set<String>) {
        try {
            cache.trim(rollbackPaths + capturedLegacyObjects.map { it.path } + listOfNotNull(legacySource?.root?.path))
        } catch (cleanup: Throwable) {
            failure.addSuppressed(cleanup)
        }
    }

    private fun addLegacyObjects(objects: MutableMap<String, SyncArchiveRef>) {
        capturedLegacyObjects.forEach { objects[it.path] = it }
    }

    private fun protectedPaths(paths: Set<String>): Set<String> = paths + listOfNotNull(legacySource?.root?.path)

    private fun buildTree(chunks: List<SyncArchiveRef>, objects: MutableMap<String, SyncArchiveRef>, checkActive: () -> Unit): SyncArchiveRef? {
        var level = chunks
        while (level.size > 1) {
            level = level.chunked(SyncArchiveLimits.INDEX_FANOUT).map { children ->
                checkActive()
                cache.store(ProtoBuf.encodeToByteArray(SyncArchiveIndex(children)), index = true).also { objects[it.path] = it }
            }
        }
        return level.firstOrNull()
    }

    suspend fun read(content: ByteArray, fetch: suspend (String) -> Result<ByteArray>): Result<SyncData> =
        read(content, verifyRemoteObjects = false, fetch = fetch)

    suspend fun read(content: ByteArray, verifyRemoteObjects: Boolean,
        fetch: suspend (String) -> Result<ByteArray>): Result<SyncData> =
        read(content, verifyRemoteObjects, cachedRemoteVerifier = null, fetch = fetch)

    suspend fun read(content: ByteArray, verifyRemoteObjects: Boolean,
        cachedRemoteVerifier: ((path: String, compressed: ByteArray) -> Boolean)? = null,
        fetch: suspend (String) -> Result<ByteArray>): Result<SyncData> {
        val rollbackPaths = lastReferencedPaths
        lastReferencedPaths = emptySet()
        return try {
            val budget = readBudget(content)
            load(content, verifyRemoteObjects, fetch, cachedRemoteVerifier).use { loaded ->
                val context = coroutineContext
                val data = loaded.main().use {
                    SyncArchiveRecords.read(loaded.header, it, loaded.recordCount,
                        loaded.rawDataBytes, beforeNormalization, budget, loaded.lyrics) { context.ensureActive() }
                }
                val restored = restorePreservedLyrics(data, recoverLegacyLyrics(loaded, budget))
                retainLegacy(loaded)
                cache.trim(loaded.paths)
                lastReferencedPaths = loaded.paths
                Result.success(restored)
            }
        } catch (cancelled: CancellationException) {
            cleanFailedOperation(cancelled, rollbackPaths)
            throw cancelled
        } catch (error: Exception) {
            cleanFailedOperation(error, rollbackPaths)
            Result.failure(error)
        }
    }

    suspend fun readDataset(
        content: ByteArray,
        store: SyncPlaybackDatasetStore,
        sanitizeTrack: (SyncTrackStat) -> SyncTrackStat?,
        sanitizeBucket: (SyncPlaybackStatBucket) -> SyncPlaybackStatBucket?,
        fetch: suspend (String) -> Result<ByteArray>
    ): Result<SyncDataset> = readDataset(content, store, sanitizeTrack, sanitizeBucket,
        verifyRemoteObjects = false, fetch = fetch)

    suspend fun readDataset(
        content: ByteArray,
        store: SyncPlaybackDatasetStore,
        sanitizeTrack: (SyncTrackStat) -> SyncTrackStat?,
        sanitizeBucket: (SyncPlaybackStatBucket) -> SyncPlaybackStatBucket?,
        verifyRemoteObjects: Boolean,
        fetch: suspend (String) -> Result<ByteArray>
    ): Result<SyncDataset> = readDataset(content, store, sanitizeTrack, sanitizeBucket,
        verifyRemoteObjects, cachedRemoteVerifier = null, fetch = fetch)

    suspend fun readDataset(
        content: ByteArray,
        store: SyncPlaybackDatasetStore,
        sanitizeTrack: (SyncTrackStat) -> SyncTrackStat?,
        sanitizeBucket: (SyncPlaybackStatBucket) -> SyncPlaybackStatBucket?,
        verifyRemoteObjects: Boolean,
        cachedRemoteVerifier: ((path: String, compressed: ByteArray) -> Boolean)? = null,
        fetch: suspend (String) -> Result<ByteArray>
    ): Result<SyncDataset> {
        val rollbackPaths = lastReferencedPaths
        lastReferencedPaths = emptySet()
        return try {
            val budget = readBudget(content)
            load(content, verifyRemoteObjects, fetch, cachedRemoteVerifier).use { loaded ->
                val dataset = decodeDataset(loaded, store, sanitizeTrack, sanitizeBucket, budget)
                try {
                    val data = restorePreservedLyrics(dataset.data, recoverLegacyLyrics(loaded, budget))
                    retainLegacy(loaded)
                    val restored = if (data === dataset.data) dataset else SyncDataset(data, dataset.playback,
                        dataset.capturedPlaybackRevision, dataset.playbackMatchesCaptured)
                    Result.success(approveDataset(restored, loaded.paths))
                } catch (failure: Throwable) {
                    try { dataset.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                    throw failure
                }
            }
        } catch (cancelled: CancellationException) {
            cleanFailedOperation(cancelled, rollbackPaths)
            throw cancelled
        } catch (error: Exception) {
            cleanFailedOperation(error, rollbackPaths)
            Result.failure(error)
        }
    }

    private suspend fun load(content: ByteArray, verifyRemote: Boolean,
        fetch: suspend (String) -> Result<ByteArray>,
        cachedRemoteVerifier: ((String, ByteArray) -> Boolean)? = null): SyncLoadedArchive {
        val context = coroutineContext
        if (SyncArchiveV5Format.isManifest(content)) {
            return expanded.load(content, expandedLimits.lyricBytes, verifyRemote, fetch, cachedRemoteVerifier) { context.ensureActive() }
        }
        if (SyncArchiveV4Format.isManifest(content)) {
            return bridge.load(content, verifyRemote, fetch, cachedRemoteVerifier) { context.ensureActive() }
        }
        return loadOriginal(SyncArchiveCodec.readManifest(content), verifyRemote, fetch, cachedRemoteVerifier)
    }

    private suspend fun loadOriginal(manifest: SyncArchiveManifest, verifyRemote: Boolean,
        fetch: suspend (String) -> Result<ByteArray>,
        cachedRemoteVerifier: ((String, ByteArray) -> Boolean)?): SyncLoadedArchive {
        val main = resolve(manifest, verifyRemote, fetch, cachedRemoteVerifier)
        val workspace = bridge.newWorkspace()
        try {
            val legacy = manifest.legacyLyrics?.let {
                materializeLegacy(it, workspace.directory, verifyRemote, fetch, cachedRemoteVerifier)
            }
            return bridge.loaded(manifest, main.paths + legacy?.second.orEmpty(),
                { SyncArchiveInputStream(main.data, cache) }, legacy?.first, workspace)
        } catch (failure: Throwable) {
            try { workspace.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    suspend fun verifyRemoteClosure(content: ByteArray, fetch: suspend (String) -> Result<ByteArray>): Result<Set<String>> =
        verifyRemoteClosure(content, cachedRemoteVerifier = null, fetch = fetch)

    suspend fun verifyRemoteClosure(content: ByteArray, cachedRemoteVerifier: ((path: String, compressed: ByteArray) -> Boolean)?,
        fetch: suspend (String) -> Result<ByteArray>): Result<Set<String>> = try {
        load(content, true, fetch, cachedRemoteVerifier).use { loaded ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            loaded.main().use { while (it.read(buffer) >= 0) coroutineContext.ensureActive() }
            Result.success(loaded.paths)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun materializeLegacy(source: SyncLegacyLyricSource, workspace: File, verifyRemote: Boolean,
        fetch: suspend (String) -> Result<ByteArray>,
        cachedRemoteVerifier: ((String, ByteArray) -> Boolean)?): Pair<File, Set<String>> {
        val refs = resolve(source.manifest(), verifyRemote, fetch, cachedRemoteVerifier)
        val file = File(workspace, "legacy.records")
        SyncArchiveInputStream(refs.data, cache).use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
        return file to refs.paths
    }

    private fun readBudget(content: ByteArray): SyncArchiveMetadataBudget = SyncArchiveMetadataBudget(
        if (SyncArchiveV5Format.isManifest(content)) expandedLimits.metadata else metadataLimits)

    /**
     * 归档能否读取只由归档自身决定，本机账本不计入远端容量。
     *
     * 账本早已在本机内存和快照里，重复计费只会让老设备在远端完全正常时也无法同步。
     */
    private suspend fun recoverLegacyLyrics(loaded: SyncLoadedArchive, budget: SyncArchiveMetadataBudget): List<SyncSong> {
        val source = loaded.legacy ?: return emptyList()
        val context = coroutineContext
        context.ensureActive()
        val recovery = legacyRecovery
        if (recovery != null && recovery.isCompleted(source.receipt)) {
            verifyLegacyBudget(source.records, source.rawBytes, source.file.inputStream().buffered(), budget) { context.ensureActive() }
            return recovery.preservedLyrics().also { context.ensureActive() }
        }
        val data = legacyArchive.read(source, loaded.lyrics, budget) { context.ensureActive() }
        if (recovery == null) beforeNormalization(data) else recovery.recover(source.receipt, data)
        context.ensureActive()
        return (data.lyricOverrides + recovery?.preservedLyrics().orEmpty()).also { context.ensureActive() }
    }

    private fun retainLegacy(loaded: SyncLoadedArchive) {
        val source = loaded.legacy
        val remote = loaded.remote
        retainedSource.retain(source?.original, source?.file)
        legacySource = source?.original
        capturedLegacyObjects = emptyList()
        if (remote == null) {
            sharedLegacy.clear()
            expanded.forget()
        } else {
            sharedLegacy.adopt(source)
            expanded.retain(remote)
        }
    }

    private fun restorePreservedLyrics(data: SyncData, candidates: List<SyncSong>): SyncData {
        if (candidates.isEmpty()) return data
        val preserved = candidates.map { SyncSongLyricMergePolicy.prepareLegacy(it) }
        return SyncSongLyricMergePolicy.converge(data.copy(lyricOverrides = data.lyricOverrides + preserved))
    }

    private suspend fun decodeDataset(
        loaded: SyncLoadedArchive, store: SyncPlaybackDatasetStore,
        sanitizeTrack: (SyncTrackStat) -> SyncTrackStat?, sanitizeBucket: (SyncPlaybackStatBucket) -> SyncPlaybackStatBucket?,
        budget: SyncArchiveMetadataBudget
    ): SyncDataset {
        val context = coroutineContext
        return store.newSink().use { sink ->
            loaded.main().use {
                SyncArchiveRecords.readDataset(loaded.header, it, loaded.recordCount,
                    loaded.rawDataBytes, sink, sanitizeTrack, sanitizeBucket, beforeNormalization, budget, loaded.lyrics) { context.ensureActive() }
            }
        }
    }

    private fun approveDataset(dataset: SyncDataset, paths: Set<String>): SyncDataset {
        cache.trim(paths)
        lastReferencedPaths = paths
        return dataset
    }

    internal suspend fun visit(content: ByteArray, fetch: suspend (String) -> Result<ByteArray>, visitor: (Int, ByteArray) -> Unit) {
        load(content, false, fetch).use { loaded ->
            val context = coroutineContext
            loaded.main().use {
                SyncArchiveRecords.visit(it, loaded.recordCount, loaded.rawDataBytes, { context.ensureActive() }, visitor)
            }
        }
    }

    private suspend fun resolve(manifest: SyncArchiveManifest, verifyRemote: Boolean,
        fetch: suspend (String) -> Result<ByteArray>,
        cachedRemoteVerifier: ((String, ByteArray) -> Boolean)?): Resolved {
        val resolver = SyncArchiveTreeReader(cache, fetch, manifest.chunkCount, manifest.rawDataBytes,
            verifyRemote, cachedRemoteVerifier)
        manifest.root?.let { resolver.walk(it, 0) }
        require(resolver.data.size.toLong() == manifest.chunkCount) { "Sync chunk count mismatch" }
        require(resolver.data.sumOf { it.rawBytes.toLong() } == manifest.rawDataBytes) { "Sync raw byte count mismatch" }
        return Resolved(resolver.data, resolver.paths)
    }

    private data class Resolved(val data: List<SyncArchiveRef>, val paths: Set<String>)

    companion object {
        const val MANIFEST_FILE_NAME = "neriplayer-sync-v3.manifest"
        fun isManifest(content: ByteArray): Boolean = content.size >= 8 && String(content, 0, 6, Charsets.US_ASCII) == "NPSYNC"
        fun protocolVersion(content: ByteArray): Int = when {
            SyncArchiveV5Format.isManifest(content) -> SyncArchiveV5Format.readManifest(content).protocol
            SyncArchiveV4Format.isManifest(content) -> SyncArchiveV4Format.readManifest(content).protocol
            else -> SyncArchiveCodec.readManifest(content).protocol
        }
        fun webDavPublicationContent(content: ByteArray): ByteArray {
            val publicationId = java.util.UUID.randomUUID().toString()
            return if (SyncArchiveV5Format.isManifest(content))
                SyncArchiveV5Format.manifest(SyncArchiveV5Format.readManifest(content).copy(publicationId = publicationId))
            else SyncArchiveV4Format.manifest(SyncArchiveV4Format.readManifest(content).copy(publicationId = publicationId))
        }
        internal fun originalManifest(content: ByteArray): SyncArchiveManifest = if (SyncArchiveV4Format.isManifest(content))
            SyncArchiveV4Format.readManifest(content).original else SyncArchiveCodec.readManifest(content)
    }
}

private class SyncArchiveTreeReader(
    private val cache: SyncArchiveCache,
    private val fetch: suspend (String) -> Result<ByteArray>,
    private val expectedChunks: Long,
    private var remainingBytes: Long,
    private val verifyRemote: Boolean,
    private val cachedRemoteVerifier: ((String, ByteArray) -> Boolean)?
) {
    val data = ArrayList<SyncArchiveRef>()
    val paths = LinkedHashSet<String>()
    private var visits = 0L

    suspend fun walk(ref: SyncArchiveRef, depth: Int) {
        coroutineContext.ensureActive()
        validateTraversal(depth)
        SyncArchiveCodec.validate(ref)
        if (ref.index) {
            readChildren(ref, readObject(ref), depth)
        } else {
            validateLeaf(ref)
            readObject(ref)
            data.add(ref)
        }
    }

    private suspend fun readObject(ref: SyncArchiveRef): ByteArray {
        val requiresProof = verifyRemote && ref.path !in paths
        val cached = readCached(ref, requiresProof)
        coroutineContext.ensureActive()
        val content = cached ?: fetch(ref.path).getOrThrow().also { cache.save(ref, it) }
        paths.add(ref.path)
        return content
    }

    private fun readCached(ref: SyncArchiveRef, requiresProof: Boolean): ByteArray? {
        if (!requiresProof) return cache.cachedCompressed(ref)
        val verifier = cachedRemoteVerifier ?: return null
        val cached = cache.cachedCompressed(ref) ?: return null
        return if (verifier(ref.path, cached)) cached else null
    }

    private fun validateTraversal(depth: Int) {
        require(depth <= SyncArchiveLimits.MAX_TREE_DEPTH) { "Sync index nesting exceeds safe budget" }
        visits++
        require(visits <= Math.multiplyExact(expectedChunks, SyncArchiveLimits.MAX_TREE_DEPTH + 1L)) { "Sync index contains excessive references" }
    }

    private suspend fun readChildren(ref: SyncArchiveRef, content: ByteArray, depth: Int) {
        val node = ProtoBuf.decodeFromByteArray<SyncArchiveIndex>(SyncArchiveCodec.decodeObject(ref, content))
        require(node.children.size in 1..SyncArchiveLimits.INDEX_FANOUT) { "Invalid sync index fanout" }
        node.children.forEach { walk(it, depth + 1) }
    }

    private fun validateLeaf(ref: SyncArchiveRef) {
        require(data.size.toLong() < expectedChunks) { "Unexpected sync data chunk" }
        require(ref.rawBytes.toLong() <= remainingBytes) { "Sync stream exceeds declared byte budget" }
        remainingBytes -= ref.rawBytes
    }
}
