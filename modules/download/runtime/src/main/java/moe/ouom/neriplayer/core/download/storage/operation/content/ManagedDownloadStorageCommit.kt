package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.naming.boundManagedDownloadFileName
import moe.ouom.neriplayer.core.download.pendingAudioWriteNames
import moe.ouom.neriplayer.core.download.policy.publication.publicationOwnerId
import moe.ouom.neriplayer.core.download.policy.size.ManagedDownloadSizePolicy
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.SAF_COMMITTED_SIZE_TOLERANCE_BYTES
import moe.ouom.neriplayer.core.download.storage.STREAM_COPY_BUFFER_SIZE_BYTES
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageMutationLocks
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadCommitIo
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadCommitVerifier
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult
import moe.ouom.neriplayer.data.model.stableKey
import org.json.JSONObject

private val audioCommitLocks = Array(64) { Mutex() }
internal val audioPublicationLocks = Array(64) { Mutex() }
private val audioNamePreparationLocks = Array(64) { Any() }
private const val AUDIO_COMMIT_SNAPSHOT_ATTEMPTS = 3

internal data class CommittedSeedMetadata(val entry: StoredEntry?, val content: String)

internal fun pendingMetadataCleanupRootEntries(
    children: Collection<QueriedTreeChild>,
    audioName: String
): List<StoredEntry> = children.asSequence()
    .filter { child ->
        !child.isDirectory && (
            ManagedDownloadPendingAudioWriteNames.isArtifactName(child.name) ||
                (child.name.contains(".pending", ignoreCase = true) &&
                    ManagedDownloadTreeNaming.isPendingMetadataName(child.name, audioName))
            )
    }
    .map(ManagedDownloadStoredEntryMapper::fromTreeChild)
    .toList()

private fun openCommittedAudioInput(context: Context, entry: StoredEntry): InputStream {
    return if (entry.reference.startsWith("/")) {
        File(entry.reference).inputStream()
    } else {
        context.contentResolver.openInputStream(entry.reference.toUri())
            ?: throw IOException("下载 operation 的已提交音频暂时不可读取: ${entry.name}")
    }
}

internal fun equalAudioStreams(first: InputStream, second: InputStream): Boolean {
    val firstBuffer = ByteArray(64 * 1024)
    val secondBuffer = ByteArray(firstBuffer.size)
    while (true) {
        val count = first.read(firstBuffer)
        if (count < 0) return second.read() < 0
        if (count == 0) {
            val single = first.read()
            if (single != second.read()) return false
            if (single < 0) return true
            continue
        }
        var read = 0
        while (read < count) {
            val current = second.read(secondBuffer, read, count - read)
            if (current < 0) return false
            if (current == 0) {
                val single = second.read()
                if (single < 0) return false
                secondBuffer[read++] = single.toByte()
            } else {
                read += current
            }
        }
        for (index in 0 until count) if (firstBuffer[index] != secondBuffer[index]) return false
    }
}

internal fun retargetAudioMetadata(content: String, audioName: String): String =
    JSONObject(content).put("audioFileName", audioName).toString()

internal data class PreparedTreeAudioPublication(
    val created: DocumentFile? = null,
    val recovered: StoredEntry? = null
)

internal class ManagedDownloadStorageAudioCommit(
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val coreMetadata: ManagedDownloadStorageCoreMetadata,
    private val deletion: ManagedDownloadStorageDeletion,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val snapshotBuilder: ManagedDownloadStorageSnapshotBuilder,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val fileBackend: (File) -> FileStorageBackend,
    private val metadataCodec: ManagedDownloadMetadataCodec
) {
    internal suspend fun saveAudioFromTemp(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null,
        transferSizeVerified: Boolean = false,
        seedMetadataJson: String? = null,
        pendingMetadataJson: String? = null
    ): StoredEntry = saveAudioFromTempImpl(context, tempFile, fileName, mimeType, expectedSizeBytes, transferSizeVerified, seedMetadataJson, pendingMetadataJson)

    internal suspend fun saveAudioFromTempImpl(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null,
        transferSizeVerified: Boolean = false,
        seedMetadataJson: String? = null,
        pendingMetadataJson: String? = null
    ): StoredEntry = withContext(Dispatchers.IO) {
        saveAudioFromTempBlocking(
            context = context,
            tempFile = tempFile,
            fileName = fileName,
            mimeType = mimeType,
            expectedSizeBytes = expectedSizeBytes,
            transferSizeVerified = transferSizeVerified,
            seedMetadataJson = seedMetadataJson,
            pendingMetadataJson = pendingMetadataJson
        )
    }

    internal suspend fun saveAudioFromTempBlocking(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long?,
        transferSizeVerified: Boolean,
        seedMetadataJson: String?,
        pendingMetadataJson: String?
    ): StoredEntry {
        val actualSizeBytes = tempFile.length().coerceAtLeast(0L)
        if (actualSizeBytes <= 0L) {
            throw IOException("下载文件为空: ${tempFile.name}")
        }
        if (shouldRejectTransferSize(
                expectedSizeBytes = expectedSizeBytes,
                actualSizeBytes = actualSizeBytes,
                transferSizeVerified = transferSizeVerified
            )
        ) {
            throw IOException("下载文件大小不匹配: $actualSizeBytes/$expectedSizeBytes")
        }
        if (
            transferSizeVerified &&
            expectedSizeBytes != null &&
            !ManagedDownloadSizePolicy.isTransferSizeComplete(
                expectedSizeBytes = expectedSizeBytes,
                actualSizeBytes = actualSizeBytes
            )
        ) {
            NPLogger.d(
                TAG,
                "提交阶段忽略传输期长度提示: file=${tempFile.name}, " +
                    "actual=$actualSizeBytes, expected=$expectedSizeBytes, " +
                    "transferAlreadyVerified=$transferSizeVerified"
            )
        }
        val boundedFileName = boundManagedDownloadFileName(fileName)
        val root = directoryAccess.resolveRootBlocking(context)
        val rootIdentity = when (root) {
            is RootHandle.FileRoot -> root.dir.absolutePath
            is RootHandle.TreeRoot -> root.tree.uri.toString()
        }
        val seedMetadata = seedMetadataJson?.let(metadataCodec::parseDownloadedAudioMetadataJson)
        val owner = seedMetadata?.operationId?.takeIf(String::isNotBlank) ?: boundedFileName
        val lockIndex = ("$rootIdentity|$owner".hashCode() and Int.MAX_VALUE) % audioCommitLocks.size
        return audioCommitLocks[lockIndex].withLock {
            val snapshot = completeSnapshotForAudioCommit(context, root)
            val existingAudio = findExistingAudioForCommit(context, snapshot, seedMetadata, tempFile)
            var committedSeedMetadata: CommittedSeedMetadata? = null
            val storedEntry = if (existingAudio != null) {
                if (existingAudio.isPendingAudioWrite) {
                    val inheritedSeed = seedMetadataJson?.let {
                        inheritPendingPublicationOwner(context, root, existingAudio, it)
                    }
                    committedSeedMetadata = coreMetadata.writeSeedMetadataAfterAudioCommit(
                        context, root, existingAudio.logicalName, inheritedSeed
                    )
                }
                existingAudio
            } else when (root) {
                is RootHandle.FileRoot -> {
                    val (audioEntry, finalName) = writePendingFileAudio(
                        context, root, snapshot, boundedFileName, pendingMetadataJson ?: seedMetadataJson,
                        tempFile, actualSizeBytes
                    )
                    committedSeedMetadata = coreMetadata.writeSeedMetadataAfterAudioCommit(
                        context = context,
                        root = root,
                        audioName = finalName,
                        seedMetadataJson = seedMetadataJson
                    )
                    audioEntry
                }

                is RootHandle.TreeRoot -> {
                    val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
                        context = context,
                        root = root,
                        create = true
                    ) as? RootHandle.TreeRoot
                        ?: throw IOException("无法准备下载 .tmp 目录")
                    val finalName = prepareAudioNameAndMetadata(context, root, snapshot, boundedFileName, pendingMetadataJson ?: seedMetadataJson)
                    val createdPendingName = buildPendingAudioWriteName(finalName)
                    val audioEntry = try {
                        val entry = writeSafFileThroughBackend(
                            context = context,
                            parent = temporaryRoot.tree,
                            displayName = createdPendingName,
                            mimeType = mimeTypeFromName(finalName, mimeType),
                            expectedSizeBytes = actualSizeBytes,
                            sourceFile = tempFile
                        )
                        treeChildRegistry.rememberTreeChild(temporaryRoot.tree, entry)
                        entry
                    } catch (error: Throwable) {
                        treeChildRegistry.forgetTreeChildName(
                            temporaryRoot.tree,
                            createdPendingName
                        )
                        treeChildRegistry.forgetTreeChildName(root.tree, finalName)
                        throw error
                    }
                    committedSeedMetadata = coreMetadata.writeSeedMetadataAfterAudioCommit(
                        context = context,
                        root = root,
                        audioName = audioEntry.logicalName,
                        seedMetadataJson = seedMetadataJson
                    )
                    audioEntry
                }
            }
            if (tempFile.exists() && !tempFile.delete()) {
                NPLogger.w(TAG, "删除下载临时文件失败: ${tempFile.name}")
            }
            publishCommittedAudio(context, storedEntry, committedSeedMetadata)
            storedEntry
        }
    }

    private fun publishCommittedAudio(
        context: Context,
        storedEntry: StoredEntry,
        committedSeedMetadata: CommittedSeedMetadata?
    ) {
        if (!snapshotPublication.updateSnapshotCacheAfterStoredEntryWrite(context, storedEntry, SnapshotEntryBucket.AUDIO)) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
        committedSeedMetadata?.let { written ->
            // SAF 替换可能改变 URI，缓存必须使用实际写回的引用和保留发布凭据后的内容
            val metadata = metadataCodec.parseDownloadedAudioMetadataJson(written.content)
            if (written.entry == null || metadata == null ||
                !snapshotCacheStore.updateAfterMetadataWrite(context, written.entry, metadata)
            ) {
                snapshotPublication.invalidateSnapshotCache(context)
            }
        }
    }

    private suspend fun writePendingFileAudio(
        context: Context,
        root: RootHandle.FileRoot,
        snapshot: DownloadLibrarySnapshot,
        boundedFileName: String,
        pendingMetadataJson: String?,
        tempFile: File,
        actualSizeBytes: Long
    ): Pair<StoredEntry, String> {
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
            context = context,
            root = root,
            create = true
        ) as? RootHandle.FileRoot
            ?: throw IOException("无法准备下载 .tmp 目录")
        val finalName = prepareAudioNameAndMetadata(context, root, snapshot, boundedFileName, pendingMetadataJson)
        val pendingName = buildPendingAudioWriteName(finalName)
        val pendingTarget = File(temporaryRoot.dir, pendingName)
        val audioEntry = try {
            val writeResult = fileBackend(temporaryRoot.dir).writeRecoverable(
                target = StorageTarget.FileTarget(pendingName),
                expectedSizeBytes = actualSizeBytes
            ) { output ->
                tempFile.inputStream().use { input ->
                    input.copyTo(output, STREAM_COPY_BUFFER_SIZE_BYTES)
                }
            }
            val stored = when (writeResult) {
                is StorageWriteResult.Written -> {
                    writeResult.stat.toStoredEntryForBackend(temporaryRoot.dir)
                }
                StorageWriteResult.Missing -> throw IOException(
                    "pending 音频写入目标不存在: $pendingName"
                )
                StorageWriteResult.OutOfScope -> throw IOException(
                    "pending 音频写入目标越界: $pendingName"
                )
                StorageWriteResult.PermissionLost -> throw SecurityException(
                    "pending 音频写入权限丢失: $pendingName"
                )
                is StorageWriteResult.ProviderFailure -> throw IOException(
                    "pending 音频写入失败: $pendingName",
                    writeResult.error
                )
                is StorageWriteResult.Unsupported -> throw IOException(
                    "pending 音频不支持写入: $pendingName (${writeResult.operation})"
                )
            }
            verifyFileCommittedLength(
                target = pendingTarget,
                expectedSizeBytes = actualSizeBytes,
                description = pendingTarget.name
            )
            stored.copy(sizeBytes = actualSizeBytes)
        } catch (error: Throwable) {
            deletePendingFileAndConfirm(pendingTarget)?.let { cleanupError ->
                error.addSuppressed(
                    IOException(
                        "pending 音频写入失败后清理未确认: $pendingName",
                        cleanupError
                    )
                )
            }
            treeChildRegistry.forgetFileChildName(root.dir, finalName)
            throw error
        }
        treeChildRegistry.rememberFileChildName(root.dir, finalName, pendingTarget)
        return audioEntry to finalName
    }

    private fun completeSnapshotForAudioCommit(
        context: Context,
        root: RootHandle
    ): DownloadLibrarySnapshot {
        val expectedRootKey = rootKeyForResolvedRoot(root)
        repeat(AUDIO_COMMIT_SNAPSHOT_ATTEMPTS) { attempt ->
            if (snapshotCacheStore.currentKey(context) != expectedRootKey) {
                throw IOException("下载目录已变化，暂停提交")
            }
            val snapshot = snapshotCacheStore.cachedSnapshot(context, restorePersisted = false)
                ?.takeIf { it.rootEntriesComplete }
                ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context, forceRefresh = true)
            if (snapshotCacheStore.currentKey(context) != expectedRootKey) {
                throw IOException("下载目录已变化，暂停提交")
            }
            if (snapshot.rootEntriesComplete) return snapshot
            // 并发元信息写回可能让完整扫描落败，只重新扫描，不使用被拒绝的旧视图
            if (attempt + 1 < AUDIO_COMMIT_SNAPSHOT_ATTEMPTS) {
                NPLogger.d(TAG, "提交前目录快照不完整，重新核查: attempt=${attempt + 1}")
            }
        }
        throw IOException("无法完整核查下载目录，暂停提交")
    }

    private fun inheritPendingPublicationOwner(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        seedMetadataJson: String
    ): String {
        val metadataEntry = metadata.findMetadataForAudioBlocking(context, audio, root)
            ?: throw IOException("复用 pending 音频缺少身份凭据: ${audio.logicalName}")
        val current = readTextInternal(context, metadataEntry.reference)?.let(metadataCodec::parseDownloadedAudioMetadataJson)
            ?: throw IOException("复用 pending 音频身份凭据不可读: ${audio.logicalName}")
        val seed = JSONObject(seedMetadataJson)
        val owner = current.publicationOwnerId()
        val expectedOwner = seed.optString("audioPublicationOwnerId").takeIf(String::isNotBlank)
        if (owner.isNullOrBlank() || current.stableKey != seed.optString("stableKey") ||
            current.operationId != seed.optString("operationId") || expectedOwner != null && expectedOwner != owner
        ) {
            throw IOException("复用 pending 音频身份已变化: ${audio.logicalName}")
        }
        return seed.put("audioPublicationOwnerId", owner).toString()
    }

    private fun prepareAudioNameAndMetadata(
        context: Context,
        root: RootHandle,
        snapshot: DownloadLibrarySnapshot,
        desiredName: String,
        pendingMetadataJson: String?
    ): String {
        val identity = when (root) {
            is RootHandle.FileRoot -> root.dir.absolutePath
            is RootHandle.TreeRoot -> root.tree.uri.toString()
        }
        val lock = audioNamePreparationLocks[(identity.hashCode() and Int.MAX_VALUE) % audioNamePreparationLocks.size]
        return synchronized(lock) {
            // 完整快照包含 .tmp；新写入由 registry 预留，避免每首都重新枚举整个目录
            val temporaryRoot = temporaryRoot.resolveTemporaryRoot(context, root, create = false)
            val cachedTemporaryEntries = (temporaryRoot as? RootHandle.TreeRoot)?.let {
                treeChildRegistry.peekTreeChildren(it.tree)?.map(ManagedDownloadStoredEntryMapper::fromTreeChild)
            }
            val temporaryEntries = cachedTemporaryEntries ?: this.temporaryRoot.readTemporaryDirectoryEntries(
                context, root, forceRefresh = false
            ).let { listing ->
                if (!listing.isComplete) throw IOException("无法完整核查 pending 凭据，暂停提交")
                listing.entries
            }
            val expectedOwner = pendingMetadataJson?.let(metadataCodec::parseDownloadedAudioMetadataJson)
            val pendingAudioNames = temporaryEntries.filter(StoredEntry::isPendingAudioWrite).mapTo(hashSetOf(), StoredEntry::logicalName)
            val ownedReservation = temporaryEntries.firstOrNull { entry ->
                val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name) ?: return@firstOrNull false
                if (audioName in pendingAudioNames || !ManagedDownloadTreeNaming.isPendingMetadataName(entry.name, audioName) ||
                    !isPendingAudioPromotionFinalNameCandidate(desiredName, audioName) || expectedOwner?.operationId.isNullOrBlank()
                ) return@firstOrNull false
                val owner = readTextInternal(context, entry.reference)?.let(metadataCodec::parseDownloadedAudioMetadataJson)
                    ?: return@firstOrNull false
                owner.operationId == expectedOwner.operationId && owner.stableKey == expectedOwner.stableKey
            }?.let { ManagedDownloadTreeNaming.metadataAudioName(it.name) }
            if (ownedReservation != null) {
                val occupied = when (root) {
                    is RootHandle.FileRoot -> File(root.dir, ownedReservation).exists()
                    is RootHandle.TreeRoot -> treeChildRegistry.cachedTreeChildren(context, root.tree, TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS)
                        .any { ManagedDownloadTreeNaming.isExactTreeStoredName(it.name, ownedReservation) }
                }
                if (occupied) throw IOException("同一 operation 预留名称被占用，保留元信息等待恢复: $ownedReservation")
                when (root) {
                    is RootHandle.FileRoot -> treeChildRegistry.rememberFileChildName(root.dir, ownedReservation)
                    is RootHandle.TreeRoot -> treeChildRegistry.rememberTreeChildName(root.tree, ownedReservation)
                }
                coreMetadata.writeCollisionPendingMetadata(context, root, ownedReservation, pendingMetadataJson)
                return@synchronized ownedReservation
            }
            val reclaimedReferences = reclaimEmptyPublicationTargetForRetry(
                context, root, snapshot, temporaryEntries, desiredName, expectedOwner?.stableKey
            )
            val reservedNames = snapshot.pendingAudioEntries.map(StoredEntry::logicalName) +
                snapshot.metadataEntriesByAudioName.filterValues { it.reference !in reclaimedReferences }.keys +
                temporaryEntries.filterNot { it.reference in reclaimedReferences }.mapNotNull { entry ->
                    if (entry.isPendingAudioWrite) entry.logicalName
                    else ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                }
            val availableName = ManagedDownloadStorageNaming.createUniqueAudioName(reservedNames, desiredName)
            val finalName = when (root) {
                is RootHandle.FileRoot -> treeChildRegistry.reserveUniqueFileChildName(root.dir, availableName)
                is RootHandle.TreeRoot -> treeChildRegistry.reserveUniqueTreeChildName(context, root.tree, availableName)
            }
            try {
                coreMetadata.writeCollisionPendingMetadata(context, root, finalName, pendingMetadataJson)
            } catch (error: Throwable) {
                // 预留名还没落成 pending 元数据就失败了, 必须当场释放; 否则这个名字会被
                // 当成"存活写入者的预留"一直带到后续列举里, 每次重试都白跳一个后缀
                when (root) {
                    is RootHandle.FileRoot -> treeChildRegistry.forgetFileChildName(root.dir, finalName)
                    is RootHandle.TreeRoot -> treeChildRegistry.forgetTreeChildName(root.tree, finalName)
                }
                throw error
            }
            finalName
        }
    }

    private fun reclaimEmptyPublicationTargetForRetry(
        context: Context,
        root: RootHandle,
        snapshot: DownloadLibrarySnapshot,
        temporaryEntries: List<StoredEntry>,
        desiredName: String,
        stableKey: String?
    ): Set<String> {
        if (stableKey.isNullOrBlank()) return emptySet()
        val matchingAudio = snapshot.audioEntries.filter { entry ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(entry.name, desiredName)
        }
        if (matchingAudio.size != 1) return emptySet()
        val audio = matchingAudio.single()
        if (!audio.sizeKnown || audio.sizeBytes != 0L || audio.isDirectory ||
            snapshot.pendingAudioEntries.any { entry ->
                ManagedDownloadTreeNaming.isExactTreeStoredName(entry.logicalName, desiredName)
            }
        ) return emptySet()
        val formalEntry = snapshot.metadataEntriesByAudioName[desiredName]
            ?.takeIf { it.name == "$desiredName$METADATA_SUFFIX" }
            ?: return emptySet()
        val formal = readTextInternal(context, formalEntry.reference)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return emptySet()
        val publication = publicationReceipt.readAudioPublicationMetadata(context, root, desiredName) ?: return emptySet()
        if (!canReclaimEmptyPublicationTarget(formal, publication, stableKey, desiredName, audio.reference)) {
            return emptySet()
        }
        val receipt = publication.getJSONObject("audioPublicationReceipt")
        if (ManagedDownloadReferenceIo.inspect(context, receipt.getString("sourceReference")) !=
            ManagedDownloadReferenceIo.AccessResult.Missing
        ) return emptySet()
        if (audio.reference.startsWith("/")) {
            if (Files.isSymbolicLink(File(audio.reference).toPath()) ||
                receipt.optString("fileIdentity") != publicationFileIdentity(audio.reference)
            ) return emptySet()
        }
        val empty = openCommittedAudioInput(context, audio).use { it.read() < 0 }
        if (!empty) return emptySet()
        val oldOwner = publication.optString("audioPublicationOwnerId")
            .ifBlank { publication.optString("operationId") }
        val oldTemporaryMetadata = temporaryEntries.filter { entry ->
            ManagedDownloadTreeNaming.isPendingMetadataName(entry.name, desiredName) &&
                readTextInternal(context, entry.reference)?.let { content ->
                    runCatching { JSONObject(content) }.getOrNull()?.let { metadata ->
                        metadata.optString("stableKey") == stableKey &&
                            metadata.optString("audioPublicationOwnerId")
                                .ifBlank { metadata.optString("operationId") } == oldOwner
                    }
                } == true
        }
        val references = (listOf(audio, formalEntry) + oldTemporaryMetadata)
            .mapTo(linkedSetOf(), StoredEntry::reference)
        val deleted = deletion.deleteReferencesInternal(
            context = context,
            references = references,
            allowedRoot = root,
            trustedReferences = references,
            invalidateSnapshot = false
        )
        if (!deleted.containsAll(references)) {
            throw IOException("旧的空发布目标清理未确认，保留下载等待恢复: $desiredName")
        }
        NPLogger.d(TAG, "已回收同歌曲的空发布目标: $desiredName")
        return deleted
    }
}

internal suspend fun promotePendingFileAudio(
    root: File,
    pendingName: String,
    finalName: String,
    pendingRoot: File = root
): File? {
    return promotePendingFileAudioImpl(root, pendingName, finalName, pendingRoot)
}

internal suspend fun demotePublishedFileAudio(
    root: File,
    publishedName: String,
    pendingName: String,
    pendingRoot: File = root
): File? {
    return demotePublishedFileAudioImpl(root, publishedName, pendingName, pendingRoot)
}

internal fun verifiedCommittedByteCount(
    expectedSizeBytes: Long,
    reportedSizeBytes: Long?,
    countedSizeBytes: Long?,
    toleranceBytes: Long = 0L
): Long? {
    return ManagedDownloadCommitVerifier.verifiedCommittedByteCount(
        expectedSizeBytes = expectedSizeBytes,
        reportedSizeBytes = reportedSizeBytes,
        countedSizeBytes = countedSizeBytes,
        toleranceBytes = toleranceBytes
    )
}

internal fun shouldRejectTransferSize(
    expectedSizeBytes: Long?,
    actualSizeBytes: Long,
    transferSizeVerified: Boolean
): Boolean {
    return !transferSizeVerified &&
        expectedSizeBytes != null &&
        !ManagedDownloadSizePolicy.isTransferSizeComplete(
            expectedSizeBytes = expectedSizeBytes,
            actualSizeBytes = actualSizeBytes
        )
}

internal suspend fun promotePendingFileAudioImpl(
    root: File,
    pendingName: String,
    finalName: String,
    pendingRoot: File = root
): File? {
    val target = File(root, finalName)
    return FileStorageMutationLocks.withTargetLock(target) {
        val pending = File(pendingRoot, pendingName)
            .takeIf { it.isFile }
            ?: return@withTargetLock null
        when {
            target.isFile -> throw IOException(
                "下载目标已存在且所有权未确认，保留 pending 文件: $finalName"
            )
            target.exists() -> throw IOException(
                "下载目标不是普通文件，保留 pending 文件: $finalName"
            )
            else -> promoteFileTargetWithoutReplacement(pending, target, finalName)
        }
        target.takeIf { it.isFile && it.length() > 0L }
    }
}

internal suspend fun demotePublishedFileAudioImpl(
    root: File,
    publishedName: String,
    pendingName: String,
    pendingRoot: File = root
): File? {
    val published = File(root, publishedName)
    return FileStorageMutationLocks.withTargetLock(published) {
        val source = published.takeIf { it.isFile && it.length() > 0L }
            ?: return@withTargetLock null
        val sourceLength = source.length()
        val pending = File(pendingRoot, pendingName)
        if (pending.exists() || pending == source) {
            return@withTargetLock null
        }
        promoteFileTargetWithoutReplacement(
            pending = source,
            target = pending,
            displayName = pendingName
        )
        pending.takeIf { it.isFile && it.length() == sourceLength }
    }
}

private fun findExistingAudioForCommit(
    context: Context,
    snapshot: DownloadLibrarySnapshot,
    expected: DownloadedAudioMetadata?,
    tempFile: File
): StoredEntry? {
    val stableKey = expected?.stableKey?.takeIf(String::isNotBlank) ?: return null
    val operationId = expected.operationId?.takeIf(String::isNotBlank) ?: return null
    val candidates = (snapshot.pendingAudioEntries + snapshot.audioEntriesByStableKey[stableKey].orEmpty())
        .distinctBy(StoredEntry::reference)
        .filter { entry ->
            val metadata = metadataForAudioEntry(snapshot, entry)
            metadata?.stableKey == stableKey && metadata.operationId == operationId &&
                !(!entry.isPendingAudioWrite && entry.sizeKnown && entry.sizeBytes == 0L)
        }
    candidates.forEach { entry ->
        val sameBytes = openCommittedAudioInput(context, entry).use { committed ->
            tempFile.inputStream().use { downloaded -> equalAudioStreams(committed, downloaded) }
        }
        if (sameBytes) return entry
    }
    if (candidates.isNotEmpty()) {
        throw IOException("下载 operation 已有不同内容的音频，保留原凭据: $operationId")
    }
    return null
}

internal suspend fun writeSafFileThroughBackend(
    context: Context,
    parent: DocumentFile,
    displayName: String,
    mimeType: String,
    expectedSizeBytes: Long,
    sourceFile: File
): StoredEntry {
    val backend = SafStorageBackend(context)
    val result = backend.writeRecoverable(
        target = StorageTarget.SafTarget(
            parent = StorageReference.SafRef(parent.uri),
            displayName = displayName,
            mimeType = mimeType
        )
    ) { output ->
        sourceFile.inputStream().use { input ->
            input.copyTo(output, STREAM_COPY_BUFFER_SIZE_BYTES)
        }
    }
    val stat = when (result) {
        is StorageWriteResult.Written -> result.stat
        StorageWriteResult.Missing -> throw IOException("SAF 目标不存在: $displayName")
        StorageWriteResult.OutOfScope -> throw IOException("SAF 目标越界: $displayName")
        StorageWriteResult.PermissionLost -> throw SecurityException("SAF 写入权限丢失: $displayName")
        is StorageWriteResult.ProviderFailure -> throw IOException(
            "SAF 写入失败: $displayName",
            result.error
        )
        is StorageWriteResult.Unsupported -> throw IOException(
            "SAF 不支持写入: $displayName (${result.operation})"
        )
    }
    val verifiedSize = stat.sizeBytes ?: when (val measured = backend.read(stat.reference) { input ->
        ManagedDownloadCommitIo.countInputStreamBytes(
            input,
            STREAM_COPY_BUFFER_SIZE_BYTES
        )
    }) {
        is StorageLookupResult.Found -> measured.value
        StorageLookupResult.Missing -> throw IOException(
            "SAF 写入目标在读回时不存在: $displayName"
        )
        StorageLookupResult.PermissionLost -> throw SecurityException(
            "SAF 写入目标读回权限丢失: $displayName"
        )
        is StorageLookupResult.ProviderFailure -> throw IOException(
            "SAF 写入目标读回失败: $displayName",
            measured.error
        )
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.Unsupported -> throw IOException(
            "SAF 写入目标不可读: $displayName"
        )
    }
    if (verifiedSize != expectedSizeBytes) {
        throw IOException(
            "SAF 写入大小不匹配: $displayName, expected=$expectedSizeBytes, " +
                "actual=$verifiedSize"
        )
    }
    return stat.toStoredEntryForBackend(fileRoot = null)
        .copy(sizeBytes = verifiedSize)
}

internal fun buildPendingAudioWriteName(fileName: String): String {
    return pendingAudioWriteNames.buildPendingAudioWriteName(fileName)
}

internal fun verifyFileCommittedLength(
    target: File,
    expectedSizeBytes: Long,
    description: String
): Long {
    return ManagedDownloadCommitIo.verifyFileCommittedLength(
        target = target,
        expectedSizeBytes = expectedSizeBytes,
        description = description
    )
}

internal fun verifyDocumentCommittedLength(
    context: Context,
    uri: Uri,
    expectedSizeBytes: Long,
    description: String
): Long {
    return ManagedDownloadCommitIo.verifyDocumentCommittedLength(
        contentResolver = context.contentResolver,
        uri = uri,
        expectedSizeBytes = expectedSizeBytes,
        toleranceBytes = SAF_COMMITTED_SIZE_TOLERANCE_BYTES,
        bufferSizeBytes = STREAM_COPY_BUFFER_SIZE_BYTES,
        description = description,
        onQueryFailure = { error -> NPLogger.w(TAG, "查询 SAF 目标大小失败: $uri, ${error.message}", error) },
        onCountFailure = { error -> NPLogger.w(TAG, "回读 SAF 目标失败: $uri, ${error.message}", error) }
    )
}
