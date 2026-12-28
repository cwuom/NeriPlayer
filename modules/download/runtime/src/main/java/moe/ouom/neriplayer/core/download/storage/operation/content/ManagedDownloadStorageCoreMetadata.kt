package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import android.content.Context
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.pendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.facade.isDurableCoreMetadata
import moe.ouom.neriplayer.core.download.storage.facade.writeTextThroughBackend
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.pendingMetadataEntryNames
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.temporaryWriteOwnerNameForOperation
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageStat
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult
import moe.ouom.neriplayer.data.model.stableKey
import org.json.JSONObject

internal fun pendingMetadataCleanupFileEntries(
    children: Array<out File>,
    audioName: String
): List<StoredEntry> = children.asSequence()
    .filter { file ->
        val name = file.name
        (pendingAudioWriteNames.isPendingAudioWriteName(name) && pendingAudioWriteNames.logicalAudioName(name) == audioName) ||
            (name.contains(".pending", ignoreCase = true) && ManagedDownloadTreeNaming.isPendingMetadataName(name, audioName))
    }
    .map(ManagedDownloadStoredEntryMapper::fromFile)
    .filterNot(StoredEntry::isDirectory)
    .toList()

internal class ManagedDownloadStorageCoreMetadata(
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val deletion: ManagedDownloadStorageDeletion,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val metadataCodec: ManagedDownloadMetadataCodec
) {
    internal suspend fun writePendingAudioMetadata(
        context: Context,
        audioName: String,
        json: String,
        operationId: String? = null
    ): Boolean = writePendingAudioMetadataImpl(context, audioName, json, operationId)

    internal suspend fun deletePendingAudioMetadata(
        context: Context,
        audioName: String
    ): Boolean = deletePendingAudioMetadataImpl(context, audioName)

    internal suspend fun writePendingAudioMetadataImpl(
        context: Context,
        audioName: String,
        json: String,
        operationId: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val root = directoryAccess.resolveRootBlocking(appContext)
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
            context = appContext,
            root = root,
            create = true
        ) ?: throw IOException("无法准备下载 .tmp 目录")
        val backendResult = writeTextThroughBackend(
            context = appContext,
            root = temporaryRoot,
            displayName = "$audioName$PENDING_METADATA_SUFFIX",
            content = json,
            temporaryWriteOwnerName = temporaryWriteOwnerNameForOperation(
                displayName = "$audioName$PENDING_METADATA_SUFFIX",
                operationId = operationId
            )
        )
        val written = when (backendResult) {
            is StorageWriteResult.Written -> backendResult.stat.toStoredEntryForBackend(
                fileRoot = (temporaryRoot as? RootHandle.FileRoot)?.dir
            )
            StorageWriteResult.Missing -> {
                NPLogger.w(TAG, "pending metadata target is missing; refusing raw writer fallback")
                null
            }
            else -> {
                NPLogger.w(TAG, "pending metadata typed write failed: $backendResult")
                null
            }
        }
        written != null
    }

    internal suspend fun deletePendingAudioMetadataImpl(
        context: Context,
        audioName: String
    ): Boolean = withContext(Dispatchers.IO) {
        val normalizedName = audioName.trim().takeIf(String::isNotBlank)
            ?: return@withContext false
        val root = directoryAccess.resolveRootBlocking(context)
        deletePendingAudioMetadataBlocking(context, root, normalizedName)
    }

    internal fun deletePendingAudioMetadataBlocking(
        context: Context,
        root: RootHandle,
        audioName: String
    ): Boolean {
        val rootEntries = when (root) {
            is RootHandle.FileRoot -> {
                pendingMetadataCleanupFileEntries(root.dir.listFiles() ?: return false, audioName)
            }
            is RootHandle.TreeRoot -> {
                val refresh = treeChildRegistry.peekTreeChildren(root.tree)?.let { children ->
                    ManagedDownloadTreeChildRegistry.TreeChildrenRefresh(
                        children = children.toList(),
                        isComplete = true
                    )
                } ?: treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                if (!refresh.isComplete) {
                    return false
                }
                pendingMetadataCleanupRootEntries(refresh.children, audioName)
            }
        }
        val temporary = temporaryRoot.readTemporaryDirectoryEntries(
            context = context,
            root = root,
            forceRefresh = true,
            rootAlreadyRefreshed = true
        )
        if (!temporary.isComplete) return false
        val entries = rootEntries + temporary.entries
        if (entries.any { entry ->
                !entry.isDirectory &&
                    entry.isPendingAudioWrite &&
                    entry.logicalName == audioName
            }
        ) {
            return false
        }
        val pendingNames = pendingMetadataEntryNames(
            audioName = audioName,
            candidateNames = entries.filterNot(StoredEntry::isDirectory).map(StoredEntry::name)
        ).toSet()
        val pendingEntries = entries.filter { entry -> entry.name in pendingNames }
        if (pendingEntries.isEmpty()) {
            return true
        }
        val references = pendingEntries.mapTo(linkedSetOf(), StoredEntry::reference)
        val deletedReferences = deletion.deleteReferencesInternal(
            context = context,
            references = references,
            allowedRoot = root,
            trustedReferences = references.toSet(),
            invalidateSnapshot = false
        )
        if (deletedReferences.isNotEmpty()) {
            deletion.forgetDeletedReferencesFromCaches(deletedReferences)
            snapshotCacheStore.updateAfterDelete(context, deletedReferences.toSet(), temporaryOnly = true)
        }
        return deletedReferences.containsAll(references)
    }

    internal fun writeSeedMetadataAfterAudioCommit(
        context: Context,
        root: RootHandle,
        audioName: String,
        seedMetadataJson: String?
    ): CommittedSeedMetadata? {
        val incoming = seedMetadataJson?.takeIf(String::isNotBlank)
            ?.let { retargetAudioMetadata(it, audioName) } ?: return null
        val content = preserveAudioPublicationReceipt(publicationReceipt.readAudioPublicationMetadata(context, root, audioName)?.toString(), incoming)
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(context, root, create = true)
            ?: throw IOException("无法保存 core pending 元信息")
        val pendingWritten = commitWriter.writeRootText(
            context = context,
            root = temporaryRoot,
            displayName = "$audioName$PENDING_METADATA_SUFFIX",
            content = content
        ) ?: throw IOException("无法确认 core pending 元信息: $audioName")
        if (readTextInternal(context, pendingWritten.reference) != content) {
            throw IOException("core pending 元信息读回不一致: $audioName")
        }
        val formalWritten = try {
            commitWriter.writeRootText(
                context = context,
                root = root,
                displayName = "$audioName$METADATA_SUFFIX",
                content = content
            )
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "音频已提交但 seed metadata 写入失败，保留音频等待收尾重试: " +
                    "audio=$audioName, error=${error.message}",
                error
            )
            null
        }
        return CommittedSeedMetadata(formalWritten, content)
    }

    internal fun writeCollisionPendingMetadata(
        context: Context,
        root: RootHandle,
        actualAudioName: String,
        pendingMetadataJson: String?
    ) {
        val content = pendingMetadataJson?.takeIf(String::isNotBlank)
            ?.let { retargetAudioMetadata(it, actualAudioName) } ?: return
        val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
            context = context,
            root = root,
            create = true
        ) ?: throw IOException("无法准备下载 .tmp 目录")
        val metadataEntry = commitWriter.writeRootText(
            context = context,
            root = temporaryRoot,
            displayName = "$actualAudioName$PENDING_METADATA_SUFFIX",
            content = content
        )
        if (metadataEntry == null || readTextInternal(context, metadataEntry.reference) != content) {
            throw IOException(
                "无法为冲突后的下载音频写入 pending metadata: $actualAudioName"
            )
        }
    }

    internal fun promotePendingCoreMetadata(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        metadataEntry: StoredEntry,
        rawMetadata: String,
        metadata: DownloadedAudioMetadata,
        finalAudioName: String
    ): Boolean {
        val rewrittenMetadata = rewritePendingMetadataAudioFileName(
            rawMetadata = rawMetadata,
            finalAudioName = finalAudioName
        ) ?: return false
        val expectedMetadata = metadataCodec.parseDownloadedAudioMetadataJson(rewrittenMetadata)
            ?.takeIf(::isDurableCoreMetadata)
            ?.takeIf { candidate ->
                resolveStagedPendingPromotionFinalName(
                    requestedName = audio.logicalName,
                    stagedMetadata = candidate,
                    expectedStableKey = metadata.stableKey,
                    expectedOperationId = metadata.operationId
                ) == finalAudioName
            }
            ?: return false
        val finalMetadataName = "$finalAudioName$METADATA_SUFFIX"
        val sourceIsFinalMetadata =
            !ManagedDownloadTreeNaming.isPendingMetadataName(
                metadataEntry.name,
                audio.logicalName
            ) &&
                ManagedDownloadTreeNaming.isExactTreeStoredName(
                    metadataEntry.name,
                    finalMetadataName
                )
        if (root is moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle.FileRoot) {
            // 上次独占创建写到一半被杀留下的半截文件先清掉，不然下面会把它当成别的歌占着名字
            moe.ouom.neriplayer.core.download.storage.commit.recoverInterruptedExclusiveCreate(
                java.io.File(root.dir, finalMetadataName)
            )
        }
        val existingLookup = this.metadata.findExactEntryInRoot(
            context = context,
            root = root,
            name = finalMetadataName
        )
        if (!existingLookup.complete) {
            NPLogger.w(
                TAG,
                "迁移前 metadata 目标枚举不完整，保留 pending 凭据: " +
                    "name=$finalMetadataName"
            )
            return false
        }
        val existing = if (sourceIsFinalMetadata) metadataEntry else existingLookup.entry
        if (existing != null) {
            val existingMetadata = readTextInternal(context, existing.reference)
                ?.let(metadataCodec::parseDownloadedAudioMetadataJson)
            if (
                existingMetadata == null ||
                    !matchesPendingPromotionIdentity(
                        stagedMetadata = existingMetadata,
                        expectedStableKey = metadata.stableKey,
                        expectedOperationId = metadata.operationId
                    ) ||
                    (
                        !sourceIsFinalMetadata &&
                            resolveStagedPendingPromotionFinalName(
                                requestedName = audio.logicalName,
                                stagedMetadata = existingMetadata,
                                expectedStableKey = metadata.stableKey,
                                expectedOperationId = metadata.operationId
                            ) != finalAudioName
                        )
            ) {
                NPLogger.w(
                    TAG,
                    "迁移前发现不同歌曲占用 metadata 名称，保留两份凭据: " +
                        "name=$finalMetadataName"
                )
                return false
            }
        }
        val written = commitWriter.writeRootText(
            context = context,
            root = root,
            displayName = finalMetadataName,
            content = rewrittenMetadata,
            expectedAbsent = existing == null,
            knownTargetEntry = existing
        ) ?: return false
        if (!ManagedDownloadTreeNaming.isExactTreeStoredName(written.name, finalMetadataName)) {
            NPLogger.w(
                TAG,
                "迁移前 metadata 写入返回非目标名称，保留 pending 凭据: " +
                    "expected=$finalMetadataName, actual=${written.name}"
            )
            snapshotPublication.invalidateSnapshotCache(context)
            return false
        }
        if (
            readTextInternal(context, written.reference)
                ?.let(metadataCodec::parseDownloadedAudioMetadataJson)
                ?.takeIf(::isDurableCoreMetadata)
                ?.takeIf { candidate ->
                    candidate.audioFileName == finalAudioName &&
                        resolveStagedPendingPromotionFinalName(
                            requestedName = audio.logicalName,
                            stagedMetadata = candidate,
                            expectedStableKey = metadata.stableKey,
                            expectedOperationId = metadata.operationId
                        ) == finalAudioName &&
                        isMetadataWriteVerified(expectedMetadata, candidate)
                } == null
        ) {
            return false
        }
        snapshotPublication.invalidateSnapshotCache(context)
        return true
    }

    internal suspend fun cleanupPendingCoreMetadataAfterAudioPromotion(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        metadataEntry: StoredEntry
    ) {
        if (!ManagedDownloadTreeNaming.isPendingMetadataName(metadataEntry.name, audio.logicalName)) {
            return
        }
        val sourceReleased = isPendingAudioPromotionSourceReleased(
            context = context,
            root = root,
            audio = audio
        )
        cleanupPendingCoreMetadataAfterAudioPromotion(
            context = context,
            root = root,
            audio = audio,
            metadataEntry = metadataEntry,
            sourceReleased = sourceReleased
        )
    }

    internal fun cleanupPendingCoreMetadataAfterAudioPromotion(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        metadataEntry: StoredEntry,
        sourceReleased: Boolean
    ) {
        if (!sourceReleased) {
            NPLogger.w(
                TAG,
                "迁移前音频已提升但 pending 音频清理未确认，保留配对 metadata: " +
                    "audio=${audio.name}"
            )
            return
        }
        val deletedReferences = deletion.deleteReferencesInternal(
            context = context,
            references = listOf(metadataEntry.reference),
            allowedRoot = root,
            trustedReferences = setOf(metadataEntry.reference),
            invalidateSnapshot = false
        )
        if (metadataEntry.reference !in deletedReferences) {
            NPLogger.w(
                TAG,
                "迁移前音频已提升但 pending metadata 清理未确认，保留后续恢复: " +
                    "name=${metadataEntry.name}"
            )
            return
        }
        deletion.forgetDeletedReferencesFromCaches(setOf(metadataEntry.reference))
        snapshotPublication.invalidateSnapshotCache(context)
    }

    internal suspend fun resolvePendingCorePromotionFinalName(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        metadataEntry: StoredEntry,
        metadata: DownloadedAudioMetadata
    ): String? {
        val rootRefresh = treeDirectories.refreshRootEntries(context, root)
        if (!rootRefresh.isComplete) {
            return null
        }
        val expectedStableKey = metadata.stableKey?.trim()?.takeIf(String::isNotBlank)
            ?: return null
        val expectedSizeBytes = pendingAudioPromotionExpectedSizeForPlanning(
            context = context,
            root = root,
            audio = audio
        )
        val directTargets = rootRefresh.entries.filter { entry ->
            !entry.isDirectory &&
                ManagedDownloadTreeNaming.isExactTreeStoredName(
                    entry.name,
                    audio.logicalName
                )
        }
        val directTarget = directTargets.singleOrNull()
        val directTargetConflicts = directTarget == null && directTargets.isNotEmpty() ||
            directTarget?.let { entry ->
                entry.extension !in audioExtensions ||
                    expectedSizeBytes == null ||
                    entry.sizeBytes <= 0L ||
                    entry.sizeBytes != expectedSizeBytes
            } == true
        val stagedNames = rootRefresh.entries
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .mapNotNull { entry ->
                val stagedAudioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                    ?: return@mapNotNull null
                if (ManagedDownloadTreeNaming.isPendingMetadataName(entry.name, stagedAudioName)) {
                    return@mapNotNull null
                }
                val stagedMetadata = readTextInternal(context, entry.reference)
                    ?.let(metadataCodec::parseDownloadedAudioMetadataJson)
                    ?.takeIf(::isDurableCoreMetadata)
                    ?: return@mapNotNull null
                val finalAudioName = resolveStagedPendingPromotionFinalName(
                    requestedName = audio.logicalName,
                    stagedMetadata = stagedMetadata,
                    expectedStableKey = expectedStableKey,
                    expectedOperationId = metadata.operationId
                ) ?: return@mapNotNull null
                finalAudioName.takeIf { candidate ->
                    ManagedDownloadTreeNaming.isExactTreeStoredName(
                        stagedAudioName,
                        candidate
                    )
                }
            }
            .distinct()
            .toList()
        val renamedStagedNames = stagedNames.filterNot { candidate ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(
                candidate,
                audio.logicalName
            )
        }
        if (renamedStagedNames.size > 1) {
            NPLogger.w(
                TAG,
                "迁移前发现同一 pending 凭据对应多个最终名称，保留等待恢复: " +
                    "audio=${audio.logicalName}, candidates=$renamedStagedNames"
            )
            return null
        }
        renamedStagedNames.singleOrNull()?.let { return it }
        if (!directTargetConflicts) {
            return audio.logicalName
        }
        val temporary = temporaryRoot.readTemporaryDirectoryEntries(
            context = context,
            root = root,
            forceRefresh = true,
            rootAlreadyRefreshed = true
        )
        if (!temporary.isComplete) {
            return null
        }
        val sourceReferences = setOf(audio.reference, metadataEntry.reference)
        return resolvePendingAudioPromotionFinalName(
            enumerationComplete = true,
            existingNames = (rootRefresh.entries + temporary.entries)
                .asSequence()
                .filterNot(StoredEntry::isDirectory)
                .filterNot { entry -> entry.reference in sourceReferences }
                .map(StoredEntry::name)
                .toList(),
            requestedName = audio.logicalName
        )
    }
}

internal fun resolveStagedPendingPromotionFinalName(
    requestedName: String,
    stagedMetadata: DownloadedAudioMetadata,
    expectedStableKey: String?,
    expectedOperationId: String?
): String? {
    return resolveStagedPendingPromotionFinalNameImpl(requestedName, stagedMetadata, expectedStableKey, expectedOperationId)
}

internal fun resolvePendingAudioPromotionFinalName(
    enumerationComplete: Boolean,
    existingNames: Collection<String>,
    requestedName: String
): String? {
    return resolvePendingAudioPromotionFinalNameImpl(enumerationComplete, existingNames, requestedName)
}

internal fun rewritePendingMetadataAudioFileName(
    rawMetadata: String,
    finalAudioName: String
): String? {
    return rewritePendingMetadataAudioFileNameImpl(rawMetadata, finalAudioName)
}

internal fun resolveStagedPendingPromotionFinalNameImpl(
    requestedName: String,
    stagedMetadata: DownloadedAudioMetadata,
    expectedStableKey: String?,
    expectedOperationId: String?
): String? {
    if (!matchesPendingPromotionIdentity(
            stagedMetadata = stagedMetadata,
            expectedStableKey = expectedStableKey,
            expectedOperationId = expectedOperationId
        )
    ) {
        return null
    }
    return stagedMetadata.audioFileName?.takeIf { candidate ->
        isPendingAudioPromotionFinalNameCandidate(
            requestedName = requestedName,
            candidateName = candidate
        )
    }
}

internal fun resolvePendingAudioPromotionFinalNameImpl(
    enumerationComplete: Boolean,
    existingNames: Collection<String>,
    requestedName: String
): String? {
    if (
        !enumerationComplete ||
            requestedName.isBlank() ||
            requestedName != requestedName.trim() ||
            requestedName == "." ||
            requestedName == ".." ||
            '/' in requestedName ||
            '\\' in requestedName
    ) {
        return null
    }
    if (existingNames.any { actualName ->
            isTreePromotionBackupName(actualName, requestedName)
        }
    ) {
        return null
    }
    val baseName = requestedName.substringBeforeLast('.', requestedName)
    val extension = requestedName.substringAfterLast('.', "")
    for (index in 0 until 10_000) {
        val candidate = when (index) {
            0 -> requestedName
            else -> if (extension.isBlank()) {
                "$baseName ($index)"
            } else {
                "$baseName ($index).$extension"
            }
        }
        if (existingNames.none { actualName ->
                isPendingAudioPromotionNameOccupied(
                    actualName = actualName,
                    candidateName = candidate
                )
            }
        ) {
            return candidate
        }
    }
    return null
}

internal fun rewritePendingMetadataAudioFileNameImpl(
    rawMetadata: String,
    finalAudioName: String
): String? {
    if (
        finalAudioName.isBlank() ||
            finalAudioName != finalAudioName.trim() ||
            finalAudioName == "." ||
            finalAudioName == ".." ||
            '/' in finalAudioName ||
            '\\' in finalAudioName
    ) {
        return null
    }
    return runCatching {
        JSONObject(rawMetadata)
            .put("audioFileName", finalAudioName)
            .toString()
    }.getOrNull()
}

internal suspend fun isPendingAudioPromotionSourceReleased(
    context: Context,
    root: RootHandle,
    audio: StoredEntry
): Boolean {
    return when (root) {
        is RootHandle.FileRoot -> {
            val pending = File(audio.reference)
            !pending.exists()
        }

        is RootHandle.TreeRoot -> {
            val reference = runCatching { StorageReference.SafRef(audio.reference.toUri()) }
                .getOrNull() ?: return false
            when (val stat = SafStorageBackend(context).stat(reference)) {
                StorageLookupResult.Missing -> true
                is StorageLookupResult.Found -> {
                    !stat.value.isDirectory &&
                        !ManagedDownloadPendingAudioWriteNames.isArtifactName(
                            stat.value.displayName
                        )
                }

                StorageLookupResult.PermissionLost,
                is StorageLookupResult.ProviderFailure,
                StorageLookupResult.OutOfScope,
                is StorageLookupResult.Unsupported -> false
            }
        }
    }
}

internal suspend fun pendingAudioPromotionExpectedSizeForPlanning(
    context: Context,
    root: RootHandle,
    audio: StoredEntry
): Long? {
    return when (root) {
        is RootHandle.FileRoot -> File(audio.reference)
            .takeIf(File::isFile)
            ?.length()
            ?.takeIf { size -> size > 0L }

        is RootHandle.TreeRoot -> {
            val reference = runCatching { StorageReference.SafRef(audio.reference.toUri()) }
                .getOrNull() ?: return null
            val backend = SafStorageBackend(context)
            when (val stat = backend.stat(reference)) {
                is StorageLookupResult.Found -> stat.value
                    .takeUnless(StorageStat::isDirectory)
                    ?.let { current ->
                        try {
                            resolveCurrentTreePendingAudioSize(
                                backend = backend,
                                reference = reference,
                                reportedSizeBytes = current.sizeBytes,
                                description = audio.name
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            NPLogger.w(
                                TAG,
                                "迁移前 pending 音频大小读回失败，保留凭据: " +
                                    "audio=${audio.logicalName}, error=${error.message}",
                                error
                            )
                            null
                        }
                    }

                StorageLookupResult.Missing,
                StorageLookupResult.PermissionLost,
                is StorageLookupResult.ProviderFailure,
                StorageLookupResult.OutOfScope,
                is StorageLookupResult.Unsupported -> null
            }
        }
    }
}

internal fun matchesPendingPromotionIdentity(
    stagedMetadata: DownloadedAudioMetadata,
    expectedStableKey: String?,
    expectedOperationId: String?
): Boolean {
    val normalizedStableKey = expectedStableKey?.trim()?.takeIf(String::isNotBlank)
        ?: return false
    if (stagedMetadata.stableKey?.trim() != normalizedStableKey) {
        return false
    }
    val normalizedOperationId = expectedOperationId?.trim()?.takeIf(String::isNotBlank)
        ?: return true
    return stagedMetadata.operationId?.trim() == normalizedOperationId
}

internal fun isPendingAudioPromotionFinalNameCandidate(
    requestedName: String,
    candidateName: String
): Boolean {
    if (
        candidateName.isBlank() ||
            candidateName != candidateName.trim() ||
            candidateName == "." ||
            candidateName == ".." ||
            '/' in candidateName ||
            '\\' in candidateName
    ) {
        return false
    }
    return ManagedDownloadTreeNaming.isExactTreeStoredName(candidateName, requestedName) ||
        ManagedDownloadTreeNaming.matchesProviderNumberedName(candidateName, requestedName)
}

internal fun isPendingAudioPromotionNameOccupied(
    actualName: String,
    candidateName: String
): Boolean {
    if (isTreePromotionBackupName(actualName, candidateName)) {
        return true
    }
    val pendingAudioName = actualName
        .takeIf(ManagedDownloadPendingAudioWriteNames::isArtifactName)
        ?.let(pendingAudioWriteNames::logicalAudioName)
    val metadataAudioName = ManagedDownloadTreeNaming.metadataAudioName(actualName)
    return sequenceOf(actualName, pendingAudioName, metadataAudioName)
        .filterNotNull()
        .any { name ->
            ManagedDownloadTreeNaming.isExactTreeStoredName(name, candidateName) ||
                ManagedDownloadTreeNaming.matchesProviderNumberedName(name, candidateName)
        }
}
