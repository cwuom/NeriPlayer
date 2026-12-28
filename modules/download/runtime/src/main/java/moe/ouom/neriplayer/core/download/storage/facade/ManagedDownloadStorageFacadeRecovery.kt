package moe.ouom.neriplayer.core.download.storage.facade

import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.CancelledPendingDownloadOperation
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadParsedMetadataEntry
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadPendingArtifactCleanupPlanner
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.metadataEntriesForPendingArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.content.resolveTrustedManagedReferences
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.recordTerminalTemporaryWriteCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.terminalTemporaryWriteCleanupTargets
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.terminalTemporaryWriteIdentity
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.stableKey

internal class ManagedDownloadStorageCancelledCleanup(
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val deletion: ManagedDownloadStorageDeletion,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val terminalCleanup: ManagedDownloadStorageTerminalCleanup
) {
    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        stableKey: String,
        operationId: String,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StartupRecoveryResult = cleanupCancelledPendingDownloadArtifacts(
        context = context,
        operations = listOf(CancelledPendingDownloadOperation(stableKey, operationId)),
        directoryUri = directoryUri,
        useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing
    )

    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        operations: Collection<CancelledPendingDownloadOperation>,
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> },
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StartupRecoveryResult = cleanupCancelledPendingDownloadArtifactsImpl(context, operations, onProgress, directoryUri, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun cleanupUnownedPendingDownloadArtifactsForClear(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> }
    ): StartupRecoveryResult = cleanupUnownedPendingDownloadArtifactsForClearImpl(context, protectedReferences, onProgress)

    internal suspend fun cleanupCancelledPendingDownloadArtifactsImpl(
        context: Context,
        operations: Collection<CancelledPendingDownloadOperation>,
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> },
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StartupRecoveryResult = withContext(Dispatchers.IO) {
        fun reportProgress(completedItems: Int, totalItems: Int) {
            runCatching {
                onProgress(
                    completedItems.coerceAtLeast(0),
                    totalItems.coerceAtLeast(0)
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "取消清理进度回调失败，继续执行清理: ${error.message}",
                    error
                )
            }
        }
        val normalizedOperations = operations.mapNotNull { operation ->
            val stableKey = operation.stableKey.trim().takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val operationId = operation.operationId.trim().takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            CancelledPendingDownloadOperation(stableKey, operationId)
        }.distinct()
        if (normalizedOperations.isEmpty()) {
            return@withContext StartupRecoveryResult()
        }
        val normalizedDirectoryUri = directoryUri
            ?.trim()
            ?.takeIf(String::isNotBlank)
        try {
            val root = directoryAccess.resolveRootForOperation(
                context = context,
                directoryUri = normalizedDirectoryUri,
                useDefaultRootWhenDirectoryUriMissing =
                    useDefaultRootWhenDirectoryUriMissing,
                unavailableMessage = "取消清理源目录不可用，保留 pending 凭据"
            ) ?: return@withContext StartupRecoveryResult(
                failedCount = normalizedOperations.size
            )
            // 清空是破坏性操作，不能依赖可能遗漏刚写入 pending 的旧缓存
            val refresh = treeDirectories.refreshRootEntries(context, root)
            if (!refresh.isComplete) {
                NPLogger.w(
                    TAG,
                    "取消清理跳过不完整下载目录枚举: operations=${normalizedOperations.size}"
                )
                return@withContext StartupRecoveryResult(
                    failedCount = normalizedOperations.size
                )
            }
            val temporary = temporaryRoot.readPendingRecoveryEntries(
                context = context,
                root = root,
                forceRefresh = true,
                migrationSource = useDefaultRootWhenDirectoryUriMissing
            )
            if (!temporary.isComplete) {
                NPLogger.w(
                    TAG,
                    "取消清理跳过不完整 .tmp 目录枚举: operations=${normalizedOperations.size}"
                )
                return@withContext StartupRecoveryResult(
                    failedCount = normalizedOperations.size
                )
            }
            val rootEntries = (refresh.entries + temporary.entries)
                .filterNot(StoredEntry::isDirectory)
            val plan = planCancelledRootCleanup(context, rootEntries, normalizedOperations)
            if (plan.referencesToDelete.isEmpty()) {
                // 单个 operation 不能把目录中其他任务的 pending 当成自己的清理失败
                reportProgress(0, 0)
                return@withContext StartupRecoveryResult(
                    protectedCount = plan.protectedPendingEntryCount,
                    protectedReferences = plan.protectedPendingReferences
                )
            }
            deleteCancelledPendingEntries(context, root, rootEntries, normalizedOperations.size, plan, ::reportProgress)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: SecurityException) {
            NPLogger.w(
                TAG,
                "取消下载 pending 半成品清理缺少权限，保留等待恢复: " +
                    "operations=${normalizedOperations.size}, error=${error.message}",
                error
            )
            StartupRecoveryResult(failedCount = normalizedOperations.size)
        } catch (error: ManagedDownloadRootUnavailableException) {
            NPLogger.w(
                TAG,
                "取消下载 pending 半成品清理缺少目录，保留等待恢复: " +
                    "operations=${normalizedOperations.size}, error=${error.message}",
                error
            )
            StartupRecoveryResult(failedCount = normalizedOperations.size)
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "取消下载 pending 半成品清理失败，保留等待恢复: " +
                    "operations=${normalizedOperations.size}, error=${error.message}",
                error
            )
            StartupRecoveryResult(failedCount = normalizedOperations.size)
        }
    }

    private data class CancelledCleanupPlan(
        val parsedMetadataEntries: List<ManagedDownloadParsedMetadataEntry>,
        val referencesToDelete: Set<String>,
        val protectedPendingReferences: Set<String>,
        val deleteReferencesByStableKey: Map<String, Set<String>>,
        val protectedPendingEntryCount: Int
    )

    private data class CancelledTargets(
        val pendingAudioEntries: List<StoredEntry>,
        val pendingAudioReferences: Set<String>,
        val pendingMetadataEntries: List<StoredEntry>,
        val pendingMetadataReferences: Set<String>,
        val pendingAudioByLogicalName: Map<String, List<StoredEntry>>,
        val metadataIdentityByReference: Map<String, String?>
    )

    private suspend fun planCancelledRootCleanup(
        context: Context,
        rootEntries: List<StoredEntry>,
        normalizedOperations: List<CancelledPendingDownloadOperation>
    ): CancelledCleanupPlan {
        // 先读取正式和待提交元数据。核心提交后的种子元数据已经在根目录
        // 而待提交音频仍在 .tmp，只读待提交元数据
        // 会把这对可恢复音频误判为普通取消残留
        val metadataEntriesToParse = metadataEntriesForPendingArtifacts(rootEntries)
        val parsedMetadataEntries = metadata.parseDownloadedAudioMetadataEntriesBatch(
            context = context,
            entries = metadataEntriesToParse
        ).mapNotNull { (entry, metadata) ->
            metadata?.let { value -> ManagedDownloadParsedMetadataEntry(entry, value) }
        }
        val cleanupPlans = normalizedOperations.map { operation ->
            operation to ManagedDownloadPendingArtifactCleanupPlanner.planCancelledOperation(
                rootEntries = rootEntries,
                parsedMetadataEntries = parsedMetadataEntries,
                stableKey = operation.stableKey,
                operationId = operation.operationId
            )
        }
        val referencesToDelete = cleanupPlans.flatMapTo(linkedSetOf()) { (_, plan) ->
            plan.referencesToDelete
        }
        val protectedPendingReferences = cleanupPlans.flatMapTo(linkedSetOf()) { (_, plan) ->
            plan.protectedReferences
        }
        val deleteReferencesByStableKey = cleanupPlans
            .groupBy({ (operation, _) -> operation.stableKey }, { (_, plan) -> plan })
            .mapValues { (_, plans) ->
                plans.flatMapTo(linkedSetOf()) { plan -> plan.referencesToDelete }
            }
        val isPendingArtifact: (StoredEntry) -> Boolean = { entry ->
            entry.isPendingAudioWrite ||
                entry.name.contains(PENDING_AUDIO_WRITE_MARKER) ||
                entry.name.contains(PENDING_METADATA_SUFFIX, ignoreCase = true) ||
                ManagedDownloadTreeNaming.isPendingMetadataName(
                    entry.name,
                    ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                        ?: ""
                )
        }
        val protectedPendingEntryCount = rootEntries
            .asSequence()
            .filter(isPendingArtifact)
            .count { entry -> entry.reference in protectedPendingReferences }
        return CancelledCleanupPlan(
            parsedMetadataEntries, referencesToDelete, protectedPendingReferences, deleteReferencesByStableKey,
            protectedPendingEntryCount
        )
    }

    private fun selectCancelledTargets(
        rootEntries: List<StoredEntry>,
        entriesToDelete: List<StoredEntry>,
        parsedMetadataEntries: List<ManagedDownloadParsedMetadataEntry>
    ): CancelledTargets {
        val pendingAudioEntries = entriesToDelete.filter(StoredEntry::isPendingAudioWrite)
        val pendingAudioReferences = pendingAudioEntries
            .mapTo(linkedSetOf(), StoredEntry::reference)
        val pendingMetadataEntries = entriesToDelete.filter { entry ->
            val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
            audioName != null && ManagedDownloadTreeNaming.isPendingMetadataName(
                actualName = entry.name,
                audioName = audioName
            )
        }
        val pendingMetadataReferences = pendingMetadataEntries
            .mapTo(linkedSetOf(), StoredEntry::reference)
        val pendingAudioByLogicalName = rootEntries
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .filter { entry ->
                entry.isPendingAudioWrite ||
                    entry.name.contains(PENDING_AUDIO_WRITE_MARKER)
            }
            .flatMap { entry ->
                linkedSetOf<String>().apply {
                    if (entry.isPendingAudioWrite) {
                        add(entry.logicalName)
                    }
                    val markerIndex = entry.name.lastIndexOf(PENDING_AUDIO_WRITE_MARKER)
                    if (markerIndex > 0) {
                        add(entry.name.substring(0, markerIndex))
                    }
                }.map { logicalName -> logicalName to entry }
            }
            .groupBy(
                keySelector = { (logicalName, _) -> logicalName },
                valueTransform = { (_, entry) -> entry }
            )
        val metadataIdentityByReference = parsedMetadataEntries
            .filter { parsed -> parsed.entry.reference in pendingMetadataReferences }
            .associate { parsed ->
                parsed.entry.reference to terminalTemporaryWriteIdentity(parsed.metadata)
            }

        return CancelledTargets(
            pendingAudioEntries, pendingAudioReferences, pendingMetadataEntries, pendingMetadataReferences,
            pendingAudioByLogicalName, metadataIdentityByReference
        )
    }

    private fun recordTerminalCleanupFor(
        context: Context,
        root: RootHandle,
        metadataIdentityByReference: Map<String, String?>,
        entries: Collection<StoredEntry>
    ): Boolean {
        val targets = terminalTemporaryWriteCleanupTargets(
            entries = entries,
            temporaryWriteIdentityByMetadataReference = metadataIdentityByReference
        )
        if (targets.isEmpty()) return true
        val recorded = recordTerminalTemporaryWriteCleanup(
            context = context,
            root = root,
            targets = targets
        )
        if (!recorded) {
            NPLogger.w(
                TAG,
                "取消下载未能持久化临时写入清理记录，保留 pending 证据: " +
                    "targets=${targets.size}"
            )
        }
        return recorded
    }

    private suspend fun deleteCancelledPendingEntries(
        context: Context,
        root: RootHandle,
        rootEntries: List<StoredEntry>,
        operationCount: Int,
        plan: CancelledCleanupPlan,
        reportProgress: (completedItems: Int, totalItems: Int) -> Unit
    ): StartupRecoveryResult {
        val (parsedMetadataEntries, referencesToDelete) = plan
        reportProgress(0, referencesToDelete.size)
        val entriesToDelete = rootEntries.filter { entry ->
            entry.reference in referencesToDelete
        }
        val deletePolicy = deletion.buildManagedDeletePolicy(
            context = context,
            allowedRoot = root,
            trustedReferences = referencesToDelete
        )
        val trustedReferences = resolveTrustedManagedReferences(
            references = referencesToDelete,
            deletePolicy = deletePolicy
        )
        val completedReferences = AtomicInteger(0)
        val (pendingAudioEntries, pendingAudioReferences, pendingMetadataEntries, pendingMetadataReferences,
            pendingAudioByLogicalName, metadataIdentityByReference) =
            selectCancelledTargets(rootEntries, entriesToDelete, parsedMetadataEntries)
        if (!recordTerminalCleanupFor(context, root, metadataIdentityByReference, pendingAudioEntries)) {
            return StartupRecoveryResult(
                failedCount = pendingAudioReferences.size
            )
        }
        val trustedAudioReferences = trustedReferences.filter { reference ->
            reference.externalReference in pendingAudioReferences
        }
        val deletedAudioReferences = deletion.deleteReferencesInternalConcurrently(
            context = context,
            references = trustedAudioReferences,
            deletePolicy = deletePolicy,
            invalidateSnapshot = true,
            onDeleteAttemptFinished = { _, _ ->
                reportProgress(
                    completedReferences.incrementAndGet(),
                    referencesToDelete.size
                )
            }
        )
        val unresolvedAudioReferences = pendingAudioReferences - deletedAudioReferences
        if (unresolvedAudioReferences.isNotEmpty()) {
            NPLogger.w(
                TAG,
                "取消清理 pending 音频未确认删除，延后 metadata: " +
                    "pending=${pendingAudioReferences.size}, " +
                    "deleted=${deletedAudioReferences.size}, " +
                    "unresolved=${unresolvedAudioReferences.size}"
            )
        }
        val metadataEntriesReadyForDeletion = pendingMetadataEntries.filter { entry ->
            val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                ?: return@filter false
            pendingAudioByLogicalName[audioName].orEmpty().all { audio ->
                audio.reference in deletedAudioReferences
            }
        }
        val metadataReferencesReadyForDeletion = metadataEntriesReadyForDeletion
            .mapTo(hashSetOf(), StoredEntry::reference)
        val deferredMetadataReferences = pendingMetadataReferences
            .asSequence()
            .filterNot { reference -> reference in metadataReferencesReadyForDeletion }
            .toSet()
        val metadataTargetsRecorded = recordTerminalCleanupFor(context, root, metadataIdentityByReference, metadataEntriesReadyForDeletion)
        if (!metadataTargetsRecorded) {
            return StartupRecoveryResult(
                failedCount = deferredMetadataReferences.size +
                    metadataEntriesReadyForDeletion.size
            )
        }
        val trustedMetadataReferences = trustedReferences.filter { reference ->
            reference.externalReference in metadataReferencesReadyForDeletion
        }
        val deletedMetadataReferences = deletion.deleteReferencesInternalConcurrently(
            context = context,
            references = trustedMetadataReferences,
            deletePolicy = deletePolicy,
            invalidateSnapshot = true,
            onDeleteAttemptFinished = { _, _ ->
                reportProgress(
                    completedReferences.incrementAndGet(),
                    referencesToDelete.size
                )
            }
        )
        val unresolvedMetadataReferences = pendingMetadataReferences -
            deletedMetadataReferences
        if (unresolvedMetadataReferences.isNotEmpty()) {
            NPLogger.w(
                TAG,
                "取消清理 pending metadata 未完全删除，保留凭据: " +
                    "pending=${pendingMetadataReferences.size}, " +
                    "deleted=${deletedMetadataReferences.size}, " +
                    "unresolved=${unresolvedMetadataReferences.size}"
            )
        }
        val deletedReferences = deletedAudioReferences + deletedMetadataReferences
        val temporaryCleanup = when {
            pendingAudioEntries.isEmpty() && metadataEntriesReadyForDeletion.isEmpty() ->
                StartupRecoveryResult()
            else -> terminalCleanup.cleanupPersistedTerminalTemporaryWriteArtifacts(context)
        }
        reportProgress(referencesToDelete.size, referencesToDelete.size)
        return summarizeCancelledCleanup(plan, operationCount, deletedReferences, deferredMetadataReferences, temporaryCleanup)
    }

    private fun summarizeCancelledCleanup(
        plan: CancelledCleanupPlan,
        operationCount: Int,
        deletedReferences: Set<String>,
        deferredMetadataReferences: Set<String>,
        temporaryCleanup: StartupRecoveryResult
    ): StartupRecoveryResult {
        val (_, referencesToDelete, protectedPendingReferences, deleteReferencesByStableKey,
            protectedPendingEntryCount) = plan
        val failedReferences = (referencesToDelete - deletedReferences) +
            deferredMetadataReferences
        val failedStableKeys = resolveFailedStableKeys(
            referencesByStableKey = deleteReferencesByStableKey,
            failedReferences = failedReferences
        )
        val failedCount = failedReferences.size + temporaryCleanup.failedCount
        NPLogger.d(
            TAG,
            "取消下载 pending 半成品清理完成: operations=$operationCount, " +
                "cleaned=${deletedReferences.size + temporaryCleanup.cleanedCount}, " +
                "failed=$failedCount, protected=$protectedPendingEntryCount"
        )
        return StartupRecoveryResult(
            cleanedCount = deletedReferences.size + temporaryCleanup.cleanedCount,
            failedCount = failedCount,
            externalSignalRequiredCount = temporaryCleanup.externalSignalRequiredCount,
            protectedCount = protectedPendingEntryCount,
            protectedReferences = protectedPendingReferences,
            failedStableKeys = failedStableKeys
        )
    }

    internal suspend fun cleanupUnownedPendingDownloadArtifactsForClearImpl(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> }
    ): StartupRecoveryResult = withContext(Dispatchers.IO) {
        fun reportProgress(completedItems: Int, totalItems: Int) {
            try {
                onProgress(
                    completedItems.coerceAtLeast(0),
                    totalItems.coerceAtLeast(0)
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(TAG, "孤儿 pending 清理进度回调失败: ${error.message}", error)
            }
        }

        val root = try {
            directoryAccess.resolveRootBlocking(context)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            NPLogger.w(TAG, "清空时无法解析下载根目录，保留临时文件: ${error.message}", error)
            return@withContext StartupRecoveryResult(failedCount = 1)
        }
        val refresh = try {
            treeDirectories.refreshRootEntries(context, root)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            NPLogger.w(TAG, "清空时无法枚举下载根目录，保留临时文件: ${error.message}", error)
            return@withContext StartupRecoveryResult(failedCount = 1)
        }
        if (!refresh.isComplete) {
            NPLogger.w(TAG, "清空时根目录枚举不完整，保留 pending 证据")
            return@withContext StartupRecoveryResult(failedCount = 1)
        }
        val temporary = temporaryRoot.readTemporaryDirectoryEntries(
            context = context,
            root = root,
            forceRefresh = true,
            rootAlreadyRefreshed = true
        )
        if (!temporary.isComplete) {
            NPLogger.w(TAG, "清空时 .tmp 枚举不完整，保留 pending 证据")
            return@withContext StartupRecoveryResult(failedCount = 1)
        }

        deleteUnownedPendingEntries(context, root, refresh.entries, temporary.entries, protectedReferences, ::reportProgress)
    }

    private suspend fun deleteUnownedPendingEntries(
        context: Context,
        root: RootHandle,
        rootEntries: List<StoredEntry>,
        temporaryEntries: List<StoredEntry>,
        protectedReferences: Set<String>,
        reportProgress: (completedItems: Int, totalItems: Int) -> Unit
    ): StartupRecoveryResult {
        val normalizedProtected = protectedReferences
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        val temporaryReferences = temporaryEntries
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .mapTo(linkedSetOf(), StoredEntry::reference)
        val allEntries = (rootEntries + temporaryEntries)
            .filterNot(StoredEntry::isDirectory)
            .distinctBy(StoredEntry::reference)
        val isPendingArtifact: (StoredEntry) -> Boolean = { entry ->
            entry.isPendingAudioWrite ||
                entry.name.contains(PENDING_AUDIO_WRITE_MARKER) ||
                entry.name.contains(PENDING_METADATA_SUFFIX, ignoreCase = true) ||
                ManagedDownloadTreeNaming.isPendingMetadataName(
                    actualName = entry.name,
                    audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name) ?: ""
                )
        }
        val pendingEntries = allEntries.filter(isPendingArtifact)
        if (pendingEntries.isEmpty()) {
            return StartupRecoveryResult()
        }
        val parsedMetadataByReference = linkedMapOf<String, DownloadedAudioMetadata>()
        val unreadableMetadataReferences = linkedSetOf<String>()
        val metadataEntriesToParse = metadataEntriesForPendingArtifacts(allEntries)
        metadata.parseDownloadedAudioMetadataEntriesBatch(
            context = context,
            entries = metadataEntriesToParse
        ).forEach { (entry, metadata) ->
            if (metadata == null) {
                unreadableMetadataReferences += entry.reference
            } else {
                parsedMetadataByReference[entry.reference] = metadata
            }
        }
        val entryByReference = allEntries.associateBy(StoredEntry::reference)
        val orphanPlan = ManagedDownloadPendingArtifactCleanupPlanner
            .planUnownedForExplicitClear(
                entries = allEntries,
                temporaryReferences = temporaryReferences,
                parsedMetadataEntries = parsedMetadataByReference.mapNotNull {
                    (reference, metadata) ->
                    entryByReference[reference]?.let { entry ->
                        ManagedDownloadParsedMetadataEntry(entry, metadata)
                    }
                },
                unreadableMetadataReferences = unreadableMetadataReferences,
                protectedReferences = normalizedProtected
            )
        val protectedPendingReferences = orphanPlan.protectedReferences
        val referencesToDelete = orphanPlan.referencesToDelete

        val unresolvedCount = pendingEntries.count { entry ->
            entry.reference !in protectedPendingReferences &&
                entry.reference !in referencesToDelete
        }
        val deletePolicy = deletion.buildManagedDeletePolicy(
            context = context,
            allowedRoot = root,
            trustedReferences = referencesToDelete
        )
        val trustedReferences = resolveTrustedManagedReferences(
            references = referencesToDelete,
            deletePolicy = deletePolicy
        )
        reportProgress(0, trustedReferences.size + unresolvedCount)
        val completed = AtomicInteger(0)
        val deletedReferences = deletion.deleteReferencesInternalConcurrently(
            context = context,
            references = trustedReferences,
            deletePolicy = deletePolicy,
            invalidateSnapshot = true,
            onDeleteAttemptFinished = { _, _ ->
                reportProgress(
                    completed.incrementAndGet(),
                    trustedReferences.size + unresolvedCount
                )
            }
        )
        val failedCount = (trustedReferences.size - deletedReferences.size) + unresolvedCount
        reportProgress(
            trustedReferences.size + unresolvedCount,
            trustedReferences.size + unresolvedCount
        )
        NPLogger.d(
            TAG,
            "清空孤儿 pending 临时文件收敛完成: pending=${pendingEntries.size}, " +
                "deleted=${deletedReferences.size}, protected=${protectedPendingReferences.size}, " +
                "blocked=${pendingEntries.count { it.reference in unreadableMetadataReferences }}, " +
                "unresolved=$unresolvedCount, failed=$failedCount"
        )
        return StartupRecoveryResult(
            cleanedCount = deletedReferences.size,
            failedCount = failedCount,
            protectedCount = pendingEntries.count { it.reference in protectedPendingReferences },
            protectedReferences = protectedPendingReferences
        )
    }
}
