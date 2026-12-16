package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import android.content.Context
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS
import moe.ouom.neriplayer.core.download.storage.backend.ManagedTemporaryWriteCleanupResult
import moe.ouom.neriplayer.core.download.storage.backend.ManagedTemporaryWriteCleanupSkipReason
import moe.ouom.neriplayer.core.download.storage.backend.StorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.cleanupTerminalTemporaryWrites
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.facade.writeTextThroughBackend
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.isMetadataWriteVerified
import moe.ouom.neriplayer.core.download.storage.operation.content.parseDownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.parseDownloadedAudioMetadataJson
import moe.ouom.neriplayer.core.download.storage.operation.content.readTextInternal
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntryForBackend
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.recovery.PersistentTerminalTemporaryWriteCleanupJournal
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupConsumeResult
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupFinalizationPreparation
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupJournalEntry
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupJournalSnapshot
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupPreparationSnapshot
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupRoot
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupRootType
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupTarget
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageConfidence
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult
import org.json.JSONObject

internal class ManagedDownloadStorageTerminalCleanup(
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val fileBackend: (File) -> StorageBackend,
    private val safBackend: (Context) -> StorageBackend,
    private val metadataCodec: ManagedDownloadMetadataCodec
) {
    internal suspend fun cleanupPersistedTerminalTemporaryWriteArtifacts(
        context: Context
    ): StartupRecoveryResult = cleanupPersistedTerminalTemporaryWriteArtifactsImpl(context)

    internal suspend fun cleanupPersistedTerminalTemporaryWriteArtifactsImpl(
        context: Context
    ): StartupRecoveryResult = withContext(Dispatchers.IO) {
        val preparationRecovery = recoverPreparedTerminalTemporaryWriteFinalizations(context)
        val terminalRecovery = when (
            val snapshot = PersistentTerminalTemporaryWriteCleanupJournal.snapshot(context)
        ) {
            is TerminalTemporaryWriteCleanupJournalSnapshot.Unavailable -> {
                NPLogger.w(
                    TAG,
                    "终态临时写入清理记录不可读取，保留等待恢复: ${snapshot.reason}"
                )
                StartupRecoveryResult(failedCount = 1)
            }

            is TerminalTemporaryWriteCleanupJournalSnapshot.Available -> {
                var cleanedCount = 0
                var failedCount = 0
                var externalSignalRequiredCount = 0
                snapshot.entries.forEach { entry ->
                    val root = resolveTerminalTemporaryWriteCleanupRoot(context, entry)
                    if (root == null) {
                        failedCount += entry.targetNames.size
                        externalSignalRequiredCount += entry.targetNames.size
                        NPLogger.w(
                            TAG,
                            "终态临时写入清理目录不可恢复，保留等待恢复: " +
                                "root=${entry.root.identity}, targets=${entry.targetNames.size}"
                        )
                        return@forEach
                    }
                    val recovery = cleanupPersistedTerminalTemporaryWriteEntry(
                        context = context,
                        entry = entry,
                        root = root
                    )
                    cleanedCount += recovery.cleanedCount
                    failedCount += recovery.failedCount
                    externalSignalRequiredCount += recovery.externalSignalRequiredCount
                }
                StartupRecoveryResult(
                    cleanedCount = cleanedCount,
                    failedCount = failedCount,
                    externalSignalRequiredCount = externalSignalRequiredCount
                )
            }
        }
        StartupRecoveryResult(
            cleanedCount = preparationRecovery.cleanedCount + terminalRecovery.cleanedCount,
            failedCount = preparationRecovery.failedCount + terminalRecovery.failedCount,
            externalSignalRequiredCount =
                preparationRecovery.externalSignalRequiredCount +
                    terminalRecovery.externalSignalRequiredCount
        )
    }

    private suspend fun cleanPersistedTerminalWriteTargets(
        context: Context,
        currentRoot: RootHandle,
        currentEntry: TerminalTemporaryWriteCleanupJournalEntry
    ): StartupRecoveryResult {
        return try {
            cleanupTerminalTemporaryWriteArtifactsBlocking(
                context = context,
                root = currentRoot,
                targets = currentEntry.targets
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: SecurityException) {
            NPLogger.w(
                TAG,
                "终态临时写入清理缺少权限，保留等待恢复: " +
                    "root=${currentEntry.root.identity}, " +
                    "targets=${currentEntry.targetNames.size}, error=${error.message}",
                error
            )
            StartupRecoveryResult(
                failedCount = currentEntry.targetNames.size,
                externalSignalRequiredCount = currentEntry.targetNames.size
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "终态临时写入清理失败，保留等待恢复: " +
                    "root=${currentEntry.root.identity}, " +
                    "targets=${currentEntry.targetNames.size}, error=${error.message}",
                error
            )
            StartupRecoveryResult(failedCount = currentEntry.targetNames.size)
        }
    }

    internal suspend fun cleanupPersistedTerminalTemporaryWriteEntry(
        context: Context,
        entry: TerminalTemporaryWriteCleanupJournalEntry,
        root: RootHandle
    ): StartupRecoveryResult {
        var cleanedCount = 0
        var failedCount = 0
        var externalSignalRequiredCount = 0
        var currentEntry = entry
        var currentRoot = root

        fun aggregate(extraFailedCount: Int = 0): StartupRecoveryResult {
            return StartupRecoveryResult(
                cleanedCount = cleanedCount,
                failedCount = failedCount + extraFailedCount,
                externalSignalRequiredCount = externalSignalRequiredCount
            )
        }

        for (attempt in 0 until TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS) {
            val recovery = cleanPersistedTerminalWriteTargets(context, currentRoot, currentEntry)
            cleanedCount += recovery.cleanedCount
            failedCount += recovery.failedCount
            externalSignalRequiredCount += recovery.externalSignalRequiredCount
            if (recovery.failedCount > 0) {
                return aggregate()
            }

            when (
                PersistentTerminalTemporaryWriteCleanupJournal.consumeWithResult(
                    context = context,
                    entry = currentEntry
                )
            ) {
                TerminalTemporaryWriteCleanupConsumeResult.CONSUMED -> return aggregate()
                TerminalTemporaryWriteCleanupConsumeResult.REFRESHED_TARGETS_RETAINED -> {
                    NPLogger.d(
                        TAG,
                        "终态临时写入旧代次已清理，新代次记录留给后续任务: " +
                            "root=${currentEntry.root.identity}, " +
                            "targets=${currentEntry.targetNames.size}"
                    )
                    return aggregate()
                }
                TerminalTemporaryWriteCleanupConsumeResult.FAILED -> Unit
            }

            // 当前记录缺失通常表示另一个清理 Worker 已经消费它，目标集合变化或日志不可读
            // 仍属于失败，必须留给下一轮恢复
            val rebasedEntry =
                PersistentTerminalTemporaryWriteCleanupJournal.currentEntryIfTargetsMatch(
                    context = context,
                    entry = currentEntry
                )
            if (rebasedEntry == null) {
                if (PersistentTerminalTemporaryWriteCleanupJournal.consume(context, currentEntry)) {
                    return aggregate()
                }
                NPLogger.w(
                    TAG,
                    "终态临时写入清理已完成但记录未确认消费，保留等待恢复: " +
                        "root=${currentEntry.root.identity}, " +
                        "targets=${currentEntry.targetNames.size}, " +
                        "attempt=${attempt + 1}/" +
                        TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS
                )
                return aggregate(currentEntry.targetNames.size)
            }
            if (rebasedEntry.generationId == currentEntry.generationId) {
                // 目录代次没有变化时再次列举 SAF 不能提高比较安全性，保留记录等待持久重试
                NPLogger.w(
                    TAG,
                    "终态临时写入清理记录消费写入失败，保留等待恢复: " +
                        "root=${currentEntry.root.identity}, " +
                        "targets=${currentEntry.targetNames.size}"
                )
                return aggregate(currentEntry.targetNames.size)
            }
            if (attempt + 1 >= TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS) {
                NPLogger.w(
                    TAG,
                    "终态临时写入清理代际持续变化，保留等待恢复: " +
                        "root=${currentEntry.root.identity}, " +
                        "targets=${currentEntry.targetNames.size}, " +
                        "attempts=${attempt + 1}"
                )
                return aggregate(currentEntry.targetNames.size)
            }
            val rebasedRoot = resolveTerminalTemporaryWriteCleanupRoot(context, rebasedEntry)
            if (rebasedRoot == null) {
                NPLogger.w(
                    TAG,
                    "终态临时写入清理代际已刷新但目录不可恢复，保留等待恢复: " +
                        "root=${rebasedEntry.root.identity}, " +
                        "targets=${rebasedEntry.targetNames.size}"
                )
                return aggregate(rebasedEntry.targetNames.size)
            }
            NPLogger.d(
                TAG,
                "终态临时写入清理检测到同目标代际刷新，重新验证后消费: " +
                    "root=${rebasedEntry.root.identity}, " +
                    "targets=${rebasedEntry.targetNames.size}, " +
                    "attempt=${attempt + 2}/" +
                    TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS
            )
            currentEntry = rebasedEntry
            currentRoot = rebasedRoot
        }
        return aggregate(entry.targetNames.size)
    }

    internal suspend fun ensureTerminalTemporaryWriteFinalizationIdentity(
        context: Context,
        root: RootHandle,
        metadataEntry: StoredEntry,
        metadata: DownloadedAudioMetadata,
        rawMetadata: String
    ): DownloadedAudioMetadata? {
        if (
            metadata.operationId?.trim()?.isNotEmpty() == true ||
                metadata.terminalTemporaryWriteCleanupToken?.trim()?.isNotEmpty() == true
        ) {
            return metadata
        }
        val token = UUID.randomUUID().toString()
        val json = runCatching {
            JSONObject(rawMetadata)
                .put("terminalTemporaryWriteCleanupToken", token)
                .toString()
        }.getOrNull() ?: return null
        val updatedMetadata = metadataCodec.parseDownloadedAudioMetadataJson(json) ?: return null
        val backendResult = writeTextThroughBackend(
            context = context,
            root = root,
            displayName = metadataEntry.name,
            content = json,
            temporaryWriteOwnerName = temporaryWriteOwnerNameForIdentity(
                displayName = metadataEntry.name,
                identity = updatedMetadata.terminalTemporaryWriteCleanupToken
            )
        )
        val writtenMetadata = when (backendResult) {
            is StorageWriteResult.Written -> backendResult.stat.toStoredEntryForBackend(
                fileRoot = (root as? RootHandle.FileRoot)?.dir
            )

            else -> null
        }
        if (writtenMetadata == null) {
            snapshotPublication.invalidateSnapshotCache(context)
            return null
        }
        val storedMetadata = readTextInternal(context, writtenMetadata.reference)
            ?.let(metadataCodec::parseDownloadedAudioMetadataJson)
        if (!isMetadataWriteVerified(expected = updatedMetadata, actual = storedMetadata)) {
            snapshotPublication.invalidateSnapshotCache(context)
            NPLogger.w(
                TAG,
                "最终发布身份写入读回校验失败，保留 pending 证据: ${metadataEntry.name}"
            )
            return null
        }
        snapshotPublication.invalidateSnapshotCache(context)
        return updatedMetadata
    }

    internal fun recoverPreparedTerminalTemporaryWriteFinalizations(
        context: Context
    ): StartupRecoveryResult {
        return try {
            when (
                val snapshot = PersistentTerminalTemporaryWriteCleanupJournal.preparationSnapshot(
                    context
                )
            ) {
                is TerminalTemporaryWriteCleanupPreparationSnapshot.Unavailable -> {
                    NPLogger.w(
                        TAG,
                        "最终发布准备记录不可读取，保留等待恢复: ${snapshot.reason}"
                    )
                    StartupRecoveryResult(failedCount = 1)
                }

                is TerminalTemporaryWriteCleanupPreparationSnapshot.Available -> {
                    var failedCount = 0
                    var externalSignalRequiredCount = 0
                    snapshot.entries.groupBy { preparation -> preparation.root }
                        .forEach rootGroup@{ (_, preparations) ->
                            val root = resolveTerminalTemporaryWriteCleanupRoot(
                                context,
                                preparations.first()
                            )
                            if (root == null) {
                                val blockedTargets = preparations.sumOf { it.targetNames.size }
                                failedCount += blockedTargets
                                externalSignalRequiredCount += blockedTargets
                                NPLogger.w(
                                    TAG,
                                    "最终发布准备目录不可恢复，保留等待恢复: " +
                                        "root=${preparations.first().root.identity}, " +
                                        "targets=$blockedTargets"
                                )
                                return@rootGroup
                            }
                            val refresh = treeDirectories.refreshRootEntries(context, root)
                            if (!refresh.isComplete) {
                                val blockedTargets = preparations.sumOf { it.targetNames.size }
                                failedCount += blockedTargets
                                NPLogger.w(
                                    TAG,
                                    "最终发布准备恢复跳过不完整目录枚举: " +
                                        "targets=$blockedTargets"
                                )
                                return@rootGroup
                            }
                            val rootEntries = refresh.entries.filterNot(StoredEntry::isDirectory)
                            preparations.forEach preparation@{ preparation ->
                                if (!isPreparedTerminalTemporaryWriteFinalizationReady(
                                        context = context,
                                        preparation = preparation,
                                        rootEntries = rootEntries
                                    )
                                ) {
                                    return@preparation
                                }
                                if (!completeTerminalTemporaryWriteFinalization(context, preparation)) {
                                    failedCount += preparation.targetNames.size
                                    NPLogger.w(
                                        TAG,
                                        "最终发布准备未能转换为终态清理记录，保留等待恢复: " +
                                            "audio=${preparation.finalAudioName}"
                                    )
                                }
                            }
                        }
                    StartupRecoveryResult(
                        failedCount = failedCount,
                        externalSignalRequiredCount = externalSignalRequiredCount
                    )
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: SecurityException) {
            NPLogger.w(TAG, "最终发布准备恢复缺少权限，保留等待恢复: ${error.message}", error)
            StartupRecoveryResult(failedCount = 1, externalSignalRequiredCount = 1)
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "最终发布准备恢复失败，保留等待恢复: ${error.message}",
                error
            )
            StartupRecoveryResult(failedCount = 1)
        }
    }

    internal suspend fun cleanupTerminalTemporaryWriteArtifactsBlocking(
        context: Context,
        root: RootHandle,
        targets: Collection<TerminalTemporaryWriteCleanupTarget>
    ): StartupRecoveryResult {
        val normalizedTargets = targets
            .mapNotNull(::normalizeTerminalTemporaryWriteCleanupTarget)
            .distinct()
        if (normalizedTargets.isEmpty()) {
            return StartupRecoveryResult()
        }
        val backend: StorageBackend
        val targetForCleanupTarget: (TerminalTemporaryWriteCleanupTarget) -> StorageTarget
        when (root) {
            is RootHandle.FileRoot -> {
                backend = fileBackend(root.dir)
                targetForCleanupTarget = { target ->
                    StorageTarget.FileTarget(
                        logicalPath = target.displayName,
                        temporaryWriteOwnerName = target.temporaryWriteOwnerName
                    )
                }
            }

            is RootHandle.TreeRoot -> {
                backend = safBackend(context)
                targetForCleanupTarget = { target ->
                    StorageTarget.SafTarget(
                        parent = StorageReference.SafRef(root.tree.uri),
                        displayName = target.displayName,
                        mimeType = "application/octet-stream",
                        temporaryWriteOwnerName = target.temporaryWriteOwnerName
                    )
                }
            }
        }
        var cleanedCount = 0
        var failedCount = 0
        var externalSignalRequiredCount = 0
        when (
            val result = backend.cleanupTerminalTemporaryWrites(
                normalizedTargets.map(targetForCleanupTarget)
            )
        ) {
            is ManagedTemporaryWriteCleanupResult.Completed -> {
                cleanedCount += result.deletedCount
                failedCount += terminalTemporaryWriteCleanupFailureCount(
                    result = result,
                    targetCount = normalizedTargets.size
                )
                externalSignalRequiredCount +=
                    terminalTemporaryWriteCleanupExternalSignalRequiredCount(
                        result = result,
                        targetCount = normalizedTargets.size
                    )
                if (result.retainedActiveCount > 0) {
                    NPLogger.d(
                        TAG,
                        "终态临时写入清理跳过活跃写入: targets=${normalizedTargets.size}, " +
                            "count=${result.retainedActiveCount}"
                    )
                }
                if (result.failures.isNotEmpty()) {
                    NPLogger.w(
                        TAG,
                        "终态临时写入未完全清理: targets=${normalizedTargets.size}, " +
                            "failed=${result.failures.size}"
                    )
                }
            }

            is ManagedTemporaryWriteCleanupResult.Skipped -> {
                failedCount += terminalTemporaryWriteCleanupFailureCount(
                    result = result,
                    targetCount = normalizedTargets.size
                )
                externalSignalRequiredCount +=
                    terminalTemporaryWriteCleanupExternalSignalRequiredCount(
                        result = result,
                        targetCount = normalizedTargets.size
                    )
                NPLogger.w(
                    TAG,
                    "终态临时写入清理跳过非完整目录枚举: " +
                        "targets=${normalizedTargets.size}, reason=${result.reason}"
                )
            }
        }
        if (cleanedCount > 0) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
        return StartupRecoveryResult(
            cleanedCount = cleanedCount,
            failedCount = failedCount,
            externalSignalRequiredCount = externalSignalRequiredCount
        )
    }
}

internal fun matchesTerminalTemporaryWriteFinalizationIdentity(
    metadata: DownloadedAudioMetadata,
    preparation: TerminalTemporaryWriteCleanupFinalizationPreparation
): Boolean {
    return matchesTerminalTemporaryWriteFinalizationIdentityImpl(metadata, preparation)
}

internal fun terminalTemporaryWriteCleanupTargets(
    entries: Collection<StoredEntry>,
    temporaryWriteIdentityByMetadataReference: Map<String, String?> = emptyMap()
): List<TerminalTemporaryWriteCleanupTarget> {
    return terminalTemporaryWriteCleanupTargetsImpl(entries, temporaryWriteIdentityByMetadataReference)
}

internal fun temporaryWriteOwnerNameForOperation(
    displayName: String,
    operationId: String?
): String? = temporaryWriteOwnerNameForIdentity(
    displayName = displayName,
    identity = operationId
)

internal fun terminalTemporaryWriteTargetNames(
    entries: Collection<StoredEntry>
): List<String> {
    return terminalTemporaryWriteCleanupTargets(entries)
        .map(TerminalTemporaryWriteCleanupTarget::displayName)
        .distinct()
}

internal fun terminalTemporaryWriteCleanupFailureCount(
    result: ManagedTemporaryWriteCleanupResult,
    targetCount: Int
): Int {
    return terminalTemporaryWriteCleanupFailureCountImpl(result, targetCount)
}

internal fun terminalTemporaryWriteCleanupExternalSignalRequiredCount(
    result: ManagedTemporaryWriteCleanupResult,
    targetCount: Int
): Int {
    return terminalTemporaryWriteCleanupExternalSignalRequiredCountImpl(result, targetCount)
}

internal fun pendingMetadataEntryNames(
    audioName: String,
    candidateNames: Collection<String>
): List<String> {
    return pendingMetadataEntryNamesImpl(audioName, candidateNames)
}

internal fun matchesTerminalTemporaryWriteFinalizationIdentityImpl(
    metadata: DownloadedAudioMetadata,
    preparation: TerminalTemporaryWriteCleanupFinalizationPreparation
): Boolean {
    val expectedOperationId = preparation.expectedOperationId
    val expectedFinalizationToken = preparation.expectedFinalizationToken
    return (
        expectedOperationId != null && metadata.operationId == expectedOperationId
    ) || (
        expectedFinalizationToken != null &&
            metadata.terminalTemporaryWriteCleanupToken == expectedFinalizationToken
    )
}

internal fun terminalTemporaryWriteCleanupTargetsImpl(
    entries: Collection<StoredEntry>,
    temporaryWriteIdentityByMetadataReference: Map<String, String?> = emptyMap()
): List<TerminalTemporaryWriteCleanupTarget> {
    return entries.flatMap { entry ->
        when {
            entry.isPendingAudioWrite -> {
                listOf(
                    TerminalTemporaryWriteCleanupTarget(displayName = entry.name),
                    TerminalTemporaryWriteCleanupTarget(displayName = entry.logicalName)
                )
            }

            else -> {
                val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                if (
                    audioName != null &&
                    ManagedDownloadTreeNaming.isPendingMetadataName(entry.name, audioName)
                ) {
                    listOfNotNull(
                        TerminalTemporaryWriteCleanupTarget(displayName = audioName),
                        TerminalTemporaryWriteCleanupTarget(displayName = entry.name),
                        temporaryWriteOwnerNameForIdentity(
                            displayName = entry.name,
                            identity = temporaryWriteIdentityByMetadataReference[entry.reference]
                        )?.let { temporaryWriteOwnerName ->
                            TerminalTemporaryWriteCleanupTarget(
                                displayName = entry.name,
                                temporaryWriteOwnerName = temporaryWriteOwnerName
                            )
                        }
                    )
                } else {
                    emptyList()
                }
            }
        }
    }.mapNotNull(::normalizeTerminalTemporaryWriteCleanupTarget)
        .distinct()
}

internal fun terminalTemporaryWriteCleanupFailureCountImpl(
    result: ManagedTemporaryWriteCleanupResult,
    targetCount: Int
): Int {
    val normalizedTargetCount = targetCount.coerceAtLeast(1)
    return when (result) {
        is ManagedTemporaryWriteCleanupResult.Completed -> {
            result.failures.size + result.retainedActiveCount
        }

        is ManagedTemporaryWriteCleanupResult.Skipped -> normalizedTargetCount
    }
}

internal fun terminalTemporaryWriteCleanupExternalSignalRequiredCountImpl(
    result: ManagedTemporaryWriteCleanupResult,
    targetCount: Int
): Int {
    val normalizedTargetCount = targetCount.coerceAtLeast(1)
    return when (result) {
        is ManagedTemporaryWriteCleanupResult.Completed -> {
            result.failures.count { failure ->
                failure == StorageMutationResult.PermissionLost ||
                    failure == StorageMutationResult.OutOfScope
            }
        }

        is ManagedTemporaryWriteCleanupResult.Skipped -> when (val reason = result.reason) {
            is ManagedTemporaryWriteCleanupSkipReason.IncompleteDirectory -> when (
                reason.confidence
            ) {
                StorageConfidence.PermissionLost,
                StorageConfidence.OutOfScope -> normalizedTargetCount

                StorageConfidence.Complete,
                StorageConfidence.Missing,
                is StorageConfidence.ProviderFailure -> 0
            }

            ManagedTemporaryWriteCleanupSkipReason.TargetParentMismatch -> 0
        }
    }
}

internal fun pendingMetadataEntryNamesImpl(
    audioName: String,
    candidateNames: Collection<String>
): List<String> {
    return candidateNames
        .filter { name -> ManagedDownloadTreeNaming.isPendingMetadataName(name, audioName) }
        .distinct()
        .sorted()
}

internal fun recordTerminalTemporaryWriteCleanup(
    context: Context,
    root: RootHandle,
    targets: Collection<TerminalTemporaryWriteCleanupTarget>
): Boolean {
    return PersistentTerminalTemporaryWriteCleanupJournal.enqueueTargets(
        context = context,
        root = terminalTemporaryWriteCleanupJournalRoot(root),
        targets = targets
    )
}

internal fun prepareTerminalTemporaryWriteFinalization(
    context: Context,
    root: RootHandle,
    pendingAudio: StoredEntry,
    metadata: DownloadedAudioMetadata,
    targets: Collection<TerminalTemporaryWriteCleanupTarget>
): TerminalTemporaryWriteCleanupFinalizationPreparation? {
    return PersistentTerminalTemporaryWriteCleanupJournal.prepareFinalizationTargets(
        context = context,
        root = terminalTemporaryWriteCleanupJournalRoot(root),
        pendingAudioName = pendingAudio.name,
        finalAudioName = pendingAudio.logicalName,
        expectedOperationId = metadata.operationId,
        targets = targets,
        expectedFinalizationToken = metadata.terminalTemporaryWriteCleanupToken
    )
}

internal fun completeTerminalTemporaryWriteFinalization(
    context: Context,
    preparation: TerminalTemporaryWriteCleanupFinalizationPreparation
): Boolean {
    return PersistentTerminalTemporaryWriteCleanupJournal.completeFinalization(
        context = context,
        preparation = preparation
    )
}

internal fun isPreparedTerminalTemporaryWriteFinalizationReady(
    context: Context,
    preparation: TerminalTemporaryWriteCleanupFinalizationPreparation,
    rootEntries: List<StoredEntry>
): Boolean {
    val finalAudioExists = rootEntries.any { entry ->
        !entry.isPendingAudioWrite && entry.name == preparation.finalAudioName
    }
    if (!finalAudioExists) {
        return false
    }
    if (rootEntries.any { entry ->
            entry.isPendingAudioWrite && entry.logicalName == preparation.finalAudioName
        }
    ) {
        return false
    }
    return rootEntries.asSequence()
        .filter { entry ->
            ManagedDownloadTreeNaming.metadataAudioName(entry.name) ==
                preparation.finalAudioName
        }
        .mapNotNull { entry -> parseDownloadedAudioMetadata(context, entry) }
        .any { metadata ->
            isFinalizedDownloadedMetadata(metadata) &&
                matchesTerminalTemporaryWriteFinalizationIdentity(
                    metadata = metadata,
                    preparation = preparation
                ) &&
                metadata.audioFileName == preparation.finalAudioName
        }
}

internal fun terminalTemporaryWriteCleanupJournalRoot(
    root: RootHandle
): TerminalTemporaryWriteCleanupRoot {
    return when (root) {
        is RootHandle.FileRoot -> TerminalTemporaryWriteCleanupRoot(
            type = TerminalTemporaryWriteCleanupRootType.FILE,
            identity = root.dir.absolutePath
        )

        is RootHandle.TreeRoot -> TerminalTemporaryWriteCleanupRoot(
            type = TerminalTemporaryWriteCleanupRootType.TREE,
            identity = root.tree.uri.toString()
        )
    }
}

internal fun resolveTerminalTemporaryWriteCleanupRoot(
    context: Context,
    entry: TerminalTemporaryWriteCleanupJournalEntry
): RootHandle? {
    return when (entry.root.type) {
        TerminalTemporaryWriteCleanupRootType.FILE -> {
            File(entry.root.identity)
                .takeIf(File::isAbsolute)
                ?.let(RootHandle::FileRoot)
        }

        TerminalTemporaryWriteCleanupRootType.TREE -> {
            val treeUri = entry.root.identity.toUri()
            if (treeUri.scheme != "content") {
                return null
            }
            DocumentFile.fromTreeUri(context, treeUri)?.let(RootHandle::TreeRoot)
        }
    }
}

internal fun resolveTerminalTemporaryWriteCleanupRoot(
    context: Context,
    preparation: TerminalTemporaryWriteCleanupFinalizationPreparation
): RootHandle? {
    return resolveTerminalTemporaryWriteCleanupRoot(
        context = context,
        root = preparation.root
    )
}

internal fun resolveTerminalTemporaryWriteCleanupRoot(
    context: Context,
    root: TerminalTemporaryWriteCleanupRoot
): RootHandle? {
    return when (root.type) {
        TerminalTemporaryWriteCleanupRootType.FILE -> {
            File(root.identity)
                .takeIf(File::isAbsolute)
                ?.let(RootHandle::FileRoot)
        }

        TerminalTemporaryWriteCleanupRootType.TREE -> {
            val treeUri = root.identity.toUri()
            if (treeUri.scheme != "content") {
                return null
            }
            DocumentFile.fromTreeUri(context, treeUri)?.let(RootHandle::TreeRoot)
        }
    }
}

internal fun terminalTemporaryWriteCleanupTargetsForFinalization(
    pendingAudio: StoredEntry,
    metadata: DownloadedAudioMetadata
): List<TerminalTemporaryWriteCleanupTarget> {
    val audioName = pendingAudio.logicalName
    val pendingMetadataName = "$audioName$PENDING_METADATA_SUFFIX"
    return buildList {
        if (pendingAudio.isPendingAudioWrite) {
            add(TerminalTemporaryWriteCleanupTarget(displayName = pendingAudio.name))
        }
        add(TerminalTemporaryWriteCleanupTarget(displayName = audioName))
        add(TerminalTemporaryWriteCleanupTarget(displayName = "$audioName$METADATA_SUFFIX"))
        add(TerminalTemporaryWriteCleanupTarget(displayName = pendingMetadataName))
        temporaryWriteOwnerNameForIdentity(
            displayName = pendingMetadataName,
            identity = terminalTemporaryWriteIdentity(metadata)
        )?.let { temporaryWriteOwnerName ->
            add(
                TerminalTemporaryWriteCleanupTarget(
                    displayName = pendingMetadataName,
                    temporaryWriteOwnerName = temporaryWriteOwnerName
                )
            )
        }
    }.mapNotNull(::normalizeTerminalTemporaryWriteCleanupTarget)
        .distinct()
}

internal fun temporaryWriteOwnerNameForIdentity(
    displayName: String,
    identity: String?
): String? {
    val normalizedDisplayName = normalizeTerminalTemporaryWriteTargetName(displayName)
        ?: return null
    val normalizedIdentity = identity?.trim()?.takeIf(String::isNotBlank) ?: return null
    return "$normalizedDisplayName\u0000$normalizedIdentity"
}

internal fun terminalTemporaryWriteIdentity(metadata: DownloadedAudioMetadata): String? {
    return metadata.operationId?.trim()?.takeIf(String::isNotBlank)
        ?: metadata.terminalTemporaryWriteCleanupToken
            ?.trim()
            ?.takeIf(String::isNotBlank)
}

internal fun normalizeTerminalTemporaryWriteCleanupTarget(
    target: TerminalTemporaryWriteCleanupTarget
): TerminalTemporaryWriteCleanupTarget? {
    val displayName = normalizeTerminalTemporaryWriteTargetName(target.displayName) ?: return null
    return target.copy(
        displayName = displayName,
        temporaryWriteOwnerName = target.temporaryWriteOwnerName
            ?.trim()
            ?.takeIf(String::isNotBlank)
    )
}

internal fun normalizeTerminalTemporaryWriteTargetName(rawName: String): String? {
    val name = rawName.trim().takeIf(String::isNotBlank) ?: return null
    if (name == "." || name == ".." || '/' in name || '\\' in name) {
        return null
    }
    return name
}
