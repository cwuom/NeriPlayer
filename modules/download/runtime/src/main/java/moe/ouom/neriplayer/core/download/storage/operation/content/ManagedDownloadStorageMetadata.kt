package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.ExactRootEntryLookup
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.METADATA_SCAN_PARALLELISM
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedMetadataReadResult
import moe.ouom.neriplayer.core.download.storage.metadata.classifyManagedMetadataRead
import moe.ouom.neriplayer.core.download.storage.metadata.requireAvailableMetadata
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

private const val FULL_LIBRARY_DELETE_METADATA_READ_PARALLELISM = 16
private val fullLibraryDeleteMetadataDispatcher =
    Dispatchers.IO.limitedParallelism(FULL_LIBRARY_DELETE_METADATA_READ_PARALLELISM)

internal suspend fun readDownloadedAudioMetadataWithWorkers(
    entries: Collection<StoredEntry>,
    fullLibraryDelete: Boolean = false,
    workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    readEntry: suspend (StoredEntry) -> ManagedMetadataReadResult
): Map<String, ManagedMetadataReadResult> = coroutineScope {
    val snapshot = entries.toList()
    if (snapshot.isEmpty()) return@coroutineScope emptyMap()
    val parallelism = if (fullLibraryDelete) {
        FULL_LIBRARY_DELETE_METADATA_READ_PARALLELISM
    } else {
        METADATA_SCAN_PARALLELISM
    }
    val nextIndex = AtomicInteger()
    val results = arrayOfNulls<ManagedMetadataReadResult>(snapshot.size)
    // 固定 worker 接续领取下一项，慢 receipt 不阻塞其它 worker，也不为每项创建协程
    List(minOf(parallelism, snapshot.size)) {
        async(workerDispatcher) {
            while (true) {
                currentCoroutineContext().ensureActive()
                val index = nextIndex.getAndIncrement()
                if (index >= snapshot.size) break
                results[index] = readEntry(snapshot[index])
            }
        }
    }.awaitAll()
    currentCoroutineContext().ensureActive()
    snapshot.indices.associate { index ->
        snapshot[index].reference to requireNotNull(results[index])
    }
}

internal class ManagedDownloadStorageMetadata(
    private val metadataScanDispatcher: CoroutineDispatcher,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val metadataCodec: ManagedDownloadMetadataCodec
) {
    internal suspend fun readDownloadedMetadataFromRoot(
        context: Context,
        audio: StoredEntry,
        directoryUri: String?,
        preferPendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): DownloadedAudioMetadata? = readDownloadedMetadataFromRootImpl(context, audio, directoryUri, preferPendingMetadata, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun readDownloadedMetadataFromRootImpl(
        context: Context,
        audio: StoredEntry,
        directoryUri: String?,
        preferPendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): DownloadedAudioMetadata? = withContext(Dispatchers.IO) {
        val root = directoryAccess.resolveRootForOperation(
            context = context,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing,
            unavailableMessage = "迁移前读取源 metadata 的目录不可用"
        ) ?: return@withContext null
        val metadataEntry = if (preferPendingMetadata) {
            val pendingLookup = findPendingMetadataForAudioBlocking(
                context = context,
                root = root,
                audio = audio
            )
            if (pendingLookup.entry != null || !pendingLookup.complete) {
                pendingLookup.entry
            } else {
                findMetadataForAudioBlocking(
                    context = context,
                    audio = audio,
                    rootOverride = root
                )
            }
        } else {
            findMetadataForAudioBlocking(
                context = context,
                audio = audio,
                rootOverride = root
            )
        } ?: return@withContext null
        readTextInternal(context, metadataEntry.reference)
            ?.let(metadataCodec::parseDownloadedAudioMetadataJson)
    }

    internal suspend fun parseDownloadedAudioMetadataEntriesBatch(
        context: Context,
        entries: Collection<StoredEntry>
    ): List<Pair<StoredEntry, DownloadedAudioMetadata?>> {
        val results = readDownloadedAudioMetadataEntriesDetailed(context, entries)
        return entries.map { entry ->
            entry to (results[entry.reference] as? ManagedMetadataReadResult.Found)?.metadata
        }
    }

    internal suspend fun readDownloadedAudioMetadataEntriesDetailed(
        context: Context,
        entries: Collection<StoredEntry>,
        fullLibraryDelete: Boolean = false
    ): Map<String, ManagedMetadataReadResult> {
        return readDownloadedAudioMetadataWithWorkers(
            entries = entries,
            fullLibraryDelete = fullLibraryDelete,
            workerDispatcher = if (fullLibraryDelete) {
                fullLibraryDeleteMetadataDispatcher
            } else {
                metadataScanDispatcher
            }
        ) { entry ->
            try {
                val target = backendReference(context, entry.reference)
                if (target == null) {
                    ManagedMetadataReadResult.Unavailable(IOException("unsupported metadata reference"))
                } else {
                    classifyManagedMetadataRead(target.backend.read(target.reference) { input ->
                        input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    })
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(
                    TAG,
                    "读取清理 metadata 失败，保留 pending 证据: " +
                        "name=${entry.name}, error=${error.message}",
                    error
                )
                ManagedMetadataReadResult.Unavailable(error)
            }
        }
    }

    internal fun parseDownloadedAudioMetadataBatch(
        context: Context,
        entries: Collection<Pair<String, StoredEntry>>,
        requireAvailable: Boolean = false
    ): Map<String, DownloadedAudioMetadata?> {
        if (entries.isEmpty()) return emptyMap()
        return runBlocking(Dispatchers.IO) {
            val results = readDownloadedAudioMetadataEntriesDetailed(context, entries.map { it.second })
            if (requireAvailable) requireAvailableMetadata(results)
            entries.associate { (audioName, entry) ->
                audioName to (results[entry.reference] as? ManagedMetadataReadResult.Found)?.metadata
            }
        }
    }

    internal fun findMetadataForAudioBlocking(
        context: Context,
        audio: StoredEntry,
        rootOverride: RootHandle? = null
    ): StoredEntry? {
        val snapshot = rootOverride?.let { null } ?: snapshotPublication.resolveSnapshotForIndexedLookup(context)
        val canonicalAudioName = ManagedDownloadTreeNaming.canonicalLookupName(audio.name)
        val canonicalLogicalName = ManagedDownloadTreeNaming.canonicalLookupName(audio.logicalName)
        return snapshot?.metadataEntriesByAudioName?.get(audio.logicalName)
            ?: snapshot?.metadataEntriesByCanonicalAudioName?.get(canonicalAudioName)
            ?: snapshot?.metadataEntriesByCanonicalAudioName?.get(canonicalLogicalName)
            ?: findMetadataByDirectLookup(context, audio, rootOverride)
    }

    internal fun findMetadataByDirectLookup(
        context: Context,
        audio: StoredEntry,
        rootOverride: RootHandle? = null
    ): StoredEntry? {
        val logicalAudioName = audio.logicalName
        val metadataName = "$logicalAudioName$METADATA_SUFFIX"
        val pendingMetadataName = "$logicalAudioName$PENDING_METADATA_SUFFIX"
        val root = rootOverride ?: directoryAccess.resolveRootBlocking(context)

        fun findInRoot(candidateRoot: RootHandle): StoredEntry? {
            return when (candidateRoot) {
                is RootHandle.FileRoot -> {
                    val metadataFile = File(candidateRoot.dir, metadataName)
                    if (metadataFile.exists() && metadataFile.isFile) {
                        metadataFile.toStoredEntry()
                    } else {
                        val pendingFile = File(candidateRoot.dir, pendingMetadataName)
                        if (pendingFile.exists() && pendingFile.isFile) {
                            pendingFile.toStoredEntry()
                        } else {
                            candidateRoot.dir.listFiles()
                                ?.asSequence()
                                ?.filter { file ->
                                    ManagedDownloadTreeNaming.metadataNameOrdinal(
                                        file.name,
                                        audio.name
                                    ) != null
                                }
                                ?.minWithOrNull(
                                    compareBy<File>(
                                        {
                                            ManagedDownloadTreeNaming.metadataNameOrdinal(
                                                it.name,
                                                audio.name
                                            ) ?: Int.MAX_VALUE
                                        },
                                        { it.name }
                                    )
                                )
                                ?.takeIf(File::isFile)
                                ?.toStoredEntry()
                        }
                    }
                }

                is RootHandle.TreeRoot -> {
                    fun selectMetadata(
                        children: Collection<QueriedTreeChild>
                    ): StoredEntry? = children.asSequence()
                        .filterNot(QueriedTreeChild::isDirectory)
                        .firstOrNull { child -> child.name == metadataName }
                        ?.toStoredEntry()
                        ?: children.asSequence()
                            .filterNot(QueriedTreeChild::isDirectory)
                            .filter { child ->
                                ManagedDownloadTreeNaming.metadataNameOrdinal(
                                    child.name,
                                    audio.name
                                ) != null
                            }
                            .minWithOrNull(
                                compareBy(
                                    {
                                        ManagedDownloadTreeNaming.metadataNameOrdinal(
                                            it.name,
                                            audio.name
                                        ) ?: Int.MAX_VALUE
                                    },
                                    { it.name }
                                )
                            )
                            ?.toStoredEntry()
                    treeChildRegistry.peekTreeChildren(candidateRoot.tree)
                        ?.let(::selectMetadata)
                        ?: selectMetadata(
                            treeChildRegistry.cachedTreeChildren(
                                context = context,
                                parent = candidateRoot.tree,
                                maxCacheAgeMs = TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
                            )
                        )
                }
            }
        }

        // 正式 metadata 仍在根目录，先查根以兼容旧版本和已提交音频
        findInRoot(root)?.let { return it }
        if (!audio.isPendingAudioWrite) return null

        // 新版本 pending 音频和 pending metadata 同处 .tmp，避免根目录污染
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(context, root, create = false)
        return temporaryRoot?.let(::findInRoot)
    }

    internal fun findPendingMetadataForAudioBlocking(
        context: Context,
        root: RootHandle,
        audio: StoredEntry
    ): ExactRootEntryLookup {
        val pendingName = "${audio.logicalName}$PENDING_METADATA_SUFFIX"

        fun findInSingleRoot(candidateRoot: RootHandle): ExactRootEntryLookup {
            return when (candidateRoot) {
                is RootHandle.FileRoot -> {
                    val entries = candidateRoot.dir.listFiles()
                        ?: return ExactRootEntryLookup(null, false)
                    ExactRootEntryLookup(
                        entry = entries.asSequence()
                            .filter(File::isFile)
                            .filter { file ->
                                ManagedDownloadTreeNaming.isPendingMetadataName(
                                    actualName = file.name,
                                    audioName = audio.logicalName
                                )
                            }
                            .map(ManagedDownloadStoredEntryMapper::fromFile)
                            .minWithOrNull(
                                compareBy(
                                    { entry ->
                                        ManagedDownloadTreeNaming.metadataNameOrdinal(
                                            entry.name,
                                            audio.logicalName
                                        ) ?: Int.MAX_VALUE
                                    },
                                    StoredEntry::name
                                )
                            ),
                        complete = true
                    )
                }

                is RootHandle.TreeRoot -> {
                    val refresh = treeChildRegistry.treeChildrenForWrite(
                        context,
                        candidateRoot.tree
                    )
                    ExactRootEntryLookup(
                        entry = refresh.children.asSequence()
                            .filterNot(QueriedTreeChild::isDirectory)
                            .filter { child ->
                                child.name == pendingName ||
                                    ManagedDownloadTreeNaming.isPendingMetadataName(
                                        actualName = child.name,
                                        audioName = audio.logicalName
                                    )
                            }
                            .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
                            .minWithOrNull(
                                compareBy(
                                    { entry ->
                                        ManagedDownloadTreeNaming.metadataNameOrdinal(
                                            entry.name,
                                            audio.logicalName
                                        ) ?: Int.MAX_VALUE
                                    },
                                    StoredEntry::name
                                )
                            ),
                        complete = refresh.isComplete
                    )
                }
            }
        }

        val rootLookup = findInSingleRoot(root)
        if (!rootLookup.complete || rootLookup.entry != null) return rootLookup
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
            context = context,
            root = root,
            create = false
        ) ?: return ExactRootEntryLookup(null, true)
        return findInSingleRoot(temporaryRoot)
    }

    internal fun findExactEntryInRoot(
        context: Context,
        root: RootHandle,
        name: String
    ): ExactRootEntryLookup {
        return when (root) {
            is RootHandle.FileRoot -> {
                ExactRootEntryLookup(
                    entry = File(root.dir, name)
                        .takeIf { file -> file.isFile }
                        ?.toStoredEntry(),
                    complete = root.dir.isDirectory
                )
            }

            is RootHandle.TreeRoot -> {
                val refresh = treeChildRegistry.treeChildrenForWrite(context, root.tree)
                ExactRootEntryLookup(
                    entry = refresh.children
                        .firstOrNull { child -> !child.isDirectory && child.name == name }
                        ?.toStoredEntry(),
                    complete = refresh.isComplete
                )
            }
        }
    }
}

internal fun rewriteManagedMetadataReferences(
    rawJson: String,
    referenceMap: Map<String, String>
): String {
    return ManagedDownloadMetadataCodec.rewriteManagedMetadataReferences(rawJson, referenceMap)
}

internal fun metadataReferenceForAudio(audio: StoredEntry): String? {
    val reference = audio.reference.takeIf(String::isNotBlank) ?: return null
    if (audio.isPendingAudioWrite) return null
    return "$reference$METADATA_SUFFIX"
}

internal fun parseWorkingResumeMetadataSong(rawJson: String): SongItem? {
    return ManagedDownloadRecoveryFiles.parseWorkingResumeMetadataSong(rawJson)
}

internal fun parseDownloadedAudioMetadataJson(rawJson: String): DownloadedAudioMetadata? {
    return ManagedDownloadMetadataCodec.parseDownloadedAudioMetadataJson(rawJson)
}

internal fun finalizedDownloadedMetadataJson(rawJson: String): String? {
    return ManagedDownloadMetadataCodec.finalizedDownloadedMetadataJson(rawJson)
}

internal fun isMetadataWriteVerified(
    expected: DownloadedAudioMetadata,
    actual: DownloadedAudioMetadata?
): Boolean {
    return ManagedDownloadMetadataCodec.isMetadataWriteVerified(expected, actual)
}

internal fun parseDownloadedAudioMetadata(
    context: Context,
    entry: StoredEntry
): DownloadedAudioMetadata? {
    val raw = readTextInternal(context, entry.reference) ?: return null
    return parseDownloadedAudioMetadataJson(raw)
}

internal fun metadataEntriesForPendingArtifacts(
    entries: Collection<StoredEntry>
): List<StoredEntry> {
    val pendingAudioNames = entries.asSequence()
        .filterNot(StoredEntry::isDirectory)
        .flatMap { entry ->
            buildList {
                if (entry.isPendingAudioWrite && entry.logicalName.isNotBlank()) {
                    add(entry.logicalName)
                }
                val markerIndex = entry.name.lastIndexOf(PENDING_AUDIO_WRITE_MARKER)
                if (markerIndex > 0) {
                    add(entry.name.substring(0, markerIndex))
                }
                val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                if (
                    audioName != null &&
                    ManagedDownloadTreeNaming.isPendingMetadataName(
                        actualName = entry.name,
                        audioName = audioName
                    )
                ) {
                    add(audioName)
                }
            }.asSequence()
        }
        .filter(String::isNotBlank)
        .toSet()
    if (pendingAudioNames.isEmpty()) return emptyList()
    return entries.filter { entry ->
        val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
            ?: return@filter false
        audioName in pendingAudioNames
    }
}
