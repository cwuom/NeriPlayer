package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.CancelledPendingCleanupOutcome
import moe.ouom.neriplayer.core.download.CancelledPendingDownloadOperation
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntriesForOperation
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.TerminalTemporaryWriteCleanupState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.policy.TerminalTemporaryWriteCleanupRetryPolicy
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.core.download.policy.commit.isDurableCoreArtifactState
import moe.ouom.neriplayer.core.download.policy.commit.shouldCleanupCancelledPendingArtifacts
import moe.ouom.neriplayer.core.download.policy.commit.shouldPreserveAudioForCancellationRollback
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.runNonCancellableDownloadRollback
import moe.ouom.neriplayer.core.download.policy.shouldPurgeCancelledDownloadOperation
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deletePendingWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.createdSidecarReferencesForDelete
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest

internal const val TERMINAL_TEMPORARY_WRITE_CLEANUP_COALESCE_MS = 750L

internal suspend fun cleanupOrphanedCompletedSidecars(
    context: Context,
    song: SongItem,
    sidecarReferences: DownloadedSidecarReferences?
) {
    runNonCancellableDownloadRollback {
        val references = listOfNotNull(
            sidecarReferences?.coverReference,
            sidecarReferences?.lyricReference,
            sidecarReferences?.translatedLyricReference,
            sidecarReferences?.romanizedLyricReference
        )
        if (references.isEmpty()) {
            return@runNonCancellableDownloadRollback
        }
        runCatching {
            ManagedDownloadStorage.deleteReferences(context.applicationContext, references)
        }.onFailure { error ->
            NPLogger.e(TAG, "清理孤立下载关联文件失败: ${song.name}, ${error.message}", error)
        }
    }
}

internal class DownloadCommitArtifacts(
    private val scope: CoroutineScope,
    private val audioReferences: AudioDownloadReferences,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val taskStore: DownloadTaskStore,
    private val terminalTemporaryWriteCleanup: TerminalTemporaryWriteCleanupState,
    private val port: DownloadCommitArtifactsPort
) {
    internal suspend fun cleanupFinalizedPendingArtifacts(
        context: Context,
        pendingAudio: StoredEntry,
        finalizedAudio: StoredEntry,
        operationId: String?,
        terminalTemporaryWriteTargets: Collection<String>,
        terminalTemporaryWriteCleanupRecorded: Boolean
    ) {
        try {
            val pendingMetadataDeleted = ManagedDownloadStorage.deletePendingAudioMetadata(
                context = context,
                audioName = finalizedAudio.logicalName
            )
            if (!pendingMetadataDeleted) {
                NPLogger.w(
                    TAG,
                    "最终发布后 pending metadata 清理未确认，保留下次恢复重试: " +
                        "audio=${finalizedAudio.logicalName}"
                )
            }
            val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
            val residualPendingAudio = if (
                normalizedOperationId != null &&
                    pendingAudio.isPendingAudioWrite &&
                    pendingAudio.reference != finalizedAudio.reference
            ) {
                ManagedDownloadStorage.queryStoredEntry(
                    context = context,
                    reference = pendingAudio.reference
                )?.takeIf { entry ->
                    entry.isPendingAudioWrite && entry.logicalName == finalizedAudio.logicalName
                }
            } else {
                null
            }
            residualPendingAudio?.let { residualAudio ->
                val residualMetadata = downloadedAudioMetadataStore.read(context, residualAudio)
                if (
                    residualMetadata?.operationId == normalizedOperationId &&
                        isFinalizedDownloadedMetadata(residualMetadata)
                ) {
                    val deletedReferences = ManagedDownloadStorage.deleteReferences(
                        context = context,
                        references = listOf(residualAudio.reference)
                    )
                    if (residualAudio.reference !in deletedReferences) {
                        NPLogger.w(
                            TAG,
                            "最终发布后 pending 音频清理未确认，保留下次恢复重试: " +
                                "audio=${residualAudio.name}"
                        )
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "最终发布后 pending 半成品清理失败，保留下次恢复重试: " +
                    "audio=${finalizedAudio.logicalName}, error=${error.message}",
                error
            )
        }
        if (!terminalTemporaryWriteCleanupRecorded) {
            NPLogger.w(
                TAG,
                "最终发布后临时写入清理记录仍处于准备态，立即安排恢复重试: " +
                    "targets=${terminalTemporaryWriteTargets.size}"
            )
        }
        scheduleFinalizedTemporaryWriteCleanup(
            context = context,
            targetNames = terminalTemporaryWriteTargets
        )
    }

    internal fun scheduleFinalizedTemporaryWriteCleanup(
        context: Context,
        targetNames: Collection<String>
    ) {
        if (targetNames.isEmpty()) return

        schedulePersistedTerminalTemporaryWriteCleanup(
            context = context,
            targetNames = targetNames
        )
    }

    internal fun schedulePersistedTerminalTemporaryWriteCleanup(
        context: Context,
        targetNames: Collection<String> = emptyList()
    ) {
        val appContext = context.applicationContext
        scope.launch {
            terminalTemporaryWriteCleanup.enqueue(targetNames) {
                scope.launch cleanupLoop@{
                    delay(TERMINAL_TEMPORARY_WRITE_CLEANUP_COALESCE_MS.milliseconds)
                    var failedAttempt = 0
                    var retryPending = false
                    while (true) {
                        val (targets, cleanupRequested) =
                            terminalTemporaryWriteCleanup.takePending()
                        if (cleanupRequested || retryPending) {
                            val cleanupResult = try {
                                ManagedDownloadStorage
                                    .cleanupPersistedTerminalTemporaryWriteArtifacts(appContext)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (error: Exception) {
                                NPLogger.w(
                                    TAG,
                                    "最终发布后临时写入清理执行失败，保留下次恢复重试: " +
                                        "targets=${targets.size}, error=${error.message}",
                                    error
                                )
                                StartupRecoveryResult(
                                    failedCount = targets.size.coerceAtLeast(1)
                                )
                            }
                            val failedCount = cleanupResult.failedCount
                            val retryableFailedCount =
                                cleanupResult.immediatelyRetryableFailedCount
                            if (failedCount > 0) {
                                if (retryableFailedCount == 0) {
                                    NPLogger.w(
                                        TAG,
                                        "最终发布后临时写入清理等待权限或目录恢复: " +
                                            "targets=${targets.size}, failed=$failedCount, " +
                                            "external=${cleanupResult.externalSignalRequiredCount}"
                                    )
                                    failedAttempt = 0
                                } else {
                                    failedAttempt += 1
                                    val retryDelayMs =
                                        TerminalTemporaryWriteCleanupRetryPolicy
                                            .delayMsForFailedAttempt(failedAttempt)
                                    if (retryDelayMs != null) {
                                        NPLogger.w(
                                            TAG,
                                            "最终发布后临时写入清理未完全确认，延后重试: " +
                                                "targets=${targets.size}, " +
                                                "failed=$retryableFailedCount, " +
                                                "attempt=$failedAttempt/" +
                                                "${TerminalTemporaryWriteCleanupRetryPolicy.MAX_FAILED_ATTEMPTS}, " +
                                                "delayMs=$retryDelayMs"
                                        )
                                        retryPending = true
                                        delay(retryDelayMs.milliseconds)
                                        continue
                                    }
                                    NPLogger.w(
                                        TAG,
                                        "最终发布后临时写入清理重试次数已用尽，保留下次恢复: " +
                                            "targets=${targets.size}, " +
                                            "failed=$retryableFailedCount, " +
                                            "attempts=$failedAttempt"
                                    )
                                    failedAttempt = 0
                                }
                            } else {
                                failedAttempt = 0
                            }
                            retryPending = false
                        }
                        val hasMoreCleanupRequests =
                            terminalTemporaryWriteCleanup.retireIfIdle()
                        if (!hasMoreCleanupRequests) return@cleanupLoop
                    }
                }
            }
        }
    }

    internal fun recordCreatedSidecarsForFullDelete(
        context: Context,
        song: SongItem,
        operationId: String,
        completed: DownloadedSidecarReferences?
    ) {
        if (!PersistentDownloadedSongDeleteIntentStore.hasPending(context)) return
        val references = createdSidecarReferencesForDelete(
            completed,
            audioReferences.peekPartialSidecarReferences(song.stableKey(), operationId)
        )
        if (references.isEmpty()) return
        val recorded = runCatching {
            PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(
                context,
                ManagedDownloadStorage.currentSnapshotCacheKey(context),
                references
            )
        }.getOrDefault(false)
        if (!recorded) {
            NPLogger.w(TAG, "全选删除未能记录刚写出的侧载引用: count=${references.size}")
        }
    }

    internal suspend fun handleCancelledCompletedDownload(
        context: Context,
        song: SongItem,
        songKey: String,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences?,
        expectedAttemptId: Long? = null,
        operationId: String? = null,
        expectedArtifactLeaseId: String? = null
    ): Boolean {
        if (!downloadCancellation.isCancelled(songKey)) {
            return false
        }

        val currentState: String? = operationId?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { id -> DownloadExecutionRoomStore.state(context.applicationContext, id) }
        val durableCoreCommitted = isDurableCoreArtifactState(currentState) ||
            currentState == "COMMITTING"
        val storedMetadata = storedAudio?.let { audio ->
            downloadedAudioMetadataStore.read(context.applicationContext, audio)
        }
        val preserveCommittedAudio = storedAudio != null &&
            (durableCoreCommitted || shouldPreserveAudioForCancellationRollback(
                    audioIsPending = storedAudio.isPendingAudioWrite,
                    metadataReadable = storedMetadata != null,
                    downloadFinalized = storedMetadata?.downloadFinalized,
                    artifactState = storedMetadata?.artifactState,
                    metadataOperationId = storedMetadata?.operationId,
                    operationId = operationId
                ))
        if (preserveCommittedAudio) {
            NPLogger.d(
                TAG,
                "core commit 后收到迟到取消，保留完整音频: " +
                    "song=${song.name}, operationState=$currentState, " +
                    "metadataState=${storedMetadata?.artifactState}"
            )
        } else {
            NPLogger.d(TAG, "下载最终入库阶段检测到取消，开始回滚: ${song.name}")
            runCatching {
                port.rollbackCancelledDownload(
                    context = context,
                    song = song,
                    storedAudio = storedAudio,
                    sidecarReferences = sidecarReferences,
                    operationId = operationId
                )
            }.onFailure { error ->
                NPLogger.e(TAG, "下载最终入库回滚失败: ${song.name}, ${error.message}", error)
            }
        }
        downloadCancellation.unmarkCancelled(songKey)
        if (preserveCommittedAudio) {
            runCatching {
                managedDownloadArtifactCoordinator.markDegradedComplete(
                    context = context,
                    song = song,
                    expectedLeaseId = expectedArtifactLeaseId,
                    errorCode = "CANCEL_AFTER_CORE_COMMIT"
                )
            }.onFailure { error ->
                NPLogger.w(TAG, "写入 core audio 保留状态失败: ${error.message}")
            }
        } else {
            runCatching {
                if (expectedArtifactLeaseId != null) {
                    managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                        context = context,
                        song = song,
                        expectedLeaseId = expectedArtifactLeaseId,
                        requestedState = ManagedDownloadArtifactState.CANCELLED,
                        errorCode = "USER_CANCELLED"
                    )
                } else {
                    managedDownloadArtifactCoordinator.markCancelled(
                        context = context,
                        song = song,
                        expectedLeaseId = null
                    )
                }
            }.onFailure { error ->
                NPLogger.w(TAG, "写入下载 artifact 取消状态失败: ${error.message}")
            }
        }
        expectedArtifactLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        taskStore.removeDownloadTask(
            songKey,
            expectedAttemptId = expectedAttemptId
        )
        forgetPendingDownloadQueueEntriesForOperation(
            context = context,
            songKey = songKey,
            operationId = operationId
        )
        return true
    }

    internal suspend fun rollbackStaleCompletedDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences?,
        operationId: String? = null
    ) {
        if (storedAudio == null && (sidecarReferences?.isEmpty != false)) {
            return
        }
        runCatching {
            port.rollbackCancelledDownload(
                context = context,
                song = song,
                storedAudio = storedAudio,
                sidecarReferences = sidecarReferences,
                operationId = operationId
            )
        }.onFailure { error ->
            NPLogger.e(TAG, "过期下载结果回滚失败: ${song.name}, ${error.message}", error)
        }
    }

    internal suspend fun cleanupDownloadArtifactsBeforeFreshStart(
        context: Context,
        song: SongItem,
        forceStorageRefresh: Boolean,
        preserveExistingAudio: Boolean = false
    ) {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        deletePendingWorkingDownloadArtifacts(appContext, setOf(songKey))
        if (preserveExistingAudio) return
        port.cleanupUnfinalizedDownloadForRetry(
            context = appContext,
            song = song,
            forceStorageRefresh = forceStorageRefresh
        )
    }

    internal suspend fun cleanupCancelledDownloadArtifacts(
        context: Context,
        song: SongItem,
        operationId: String? = null,
        keepCancellationOperation: Boolean = false,
        cleanupRootPendingArtifacts: Boolean = true
    ): Boolean {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        // 已有 operation 身份时只能由 planner 按 operation 删除，
        // 按 stableKey 扫描会误删替代请求刚写入的 staging 文件
        if (operationId.isNullOrBlank()) {
            deletePendingWorkingDownloadArtifacts(appContext, setOf(songKey))
        }
        val rootCleanupSucceeded = if (cleanupRootPendingArtifacts) {
            cleanupCancelledPendingDownloadArtifacts(
                context = appContext,
                song = song,
                operationId = operationId
            )
        } else {
            true
        }
        if (!rootCleanupSucceeded) {
            NPLogger.w(
                TAG,
                "取消下载目录清理未确认，保留 Room 取消凭据等待恢复: " +
                    "song=${song.name}, operationId=${operationId ?: "unknown"}"
            )
        }
        if (shouldPurgeCancelledDownloadOperation(
                keepCancellationOperation = keepCancellationOperation,
                cleanupSucceeded = rootCleanupSucceeded
            )
        ) {
            if (operationId.isNullOrBlank()) {
                DownloadExecutionRoomStore.purgeCancelled(appContext, setOf(songKey))
            } else {
                DownloadExecutionRoomStore.purgeCancelledOperationIds(
                    context = appContext,
                    operationIds = setOf(operationId)
                )
            }
        }
        return rootCleanupSucceeded
    }

    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        song: SongItem,
        operationId: String?
    ): Boolean {
        val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank) ?: return true
        val operationState = DownloadExecutionRoomStore.state(context, normalizedOperationId)
        val stopRequestedByUser = DownloadExecutionRoomStore.isStopped(
            context,
            normalizedOperationId
        )
        if (!shouldCleanupCancelledPendingArtifacts(operationState, stopRequestedByUser)) {
            NPLogger.d(
                TAG,
                "跳过非取消终态的 pending 清理: song=${song.name}, " +
                    "operationId=$normalizedOperationId, state=$operationState, " +
                    "stopped=$stopRequestedByUser"
            )
            return true
        }
        val deleteLease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(
            context.applicationContext
        ) ?: run {
            NPLogger.w(
                TAG,
                "目录迁移进行中，延后取消 pending 清理: " +
                    "song=${song.name}, operationId=$normalizedOperationId"
            )
            return false
        }
        val result = try {
            ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(
                context = context,
                stableKey = song.stableKey(),
                operationId = normalizedOperationId
            )
        } finally {
            deleteLease.close()
        }
        if (result.failedCount > 0) {
            NPLogger.w(
                TAG,
                "取消下载 pending 半成品未完全清理，保留下次恢复处理: " +
                    "song=${song.name}, operationId=$normalizedOperationId, " +
                    "failed=${result.failedCount}"
            )
            schedulePersistedTerminalTemporaryWriteCleanup(context)
        }
        return result.failedCount == 0
    }

    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        operationRequests: Collection<DownloadExecutionRequest>,
        cancellationGenerations: Map<String, Long?>,
        onProgress: ((completedItems: Int, totalItems: Int) -> Unit)? = null,
        protectedReferencesOut: MutableSet<String>? = null,
        boundedRoomWait: Boolean = false
    ): CancelledPendingCleanupOutcome {
        val operations = operationRequests
            .distinctBy(DownloadExecutionRequest::operationId)
            .mapNotNull { request ->
                val songKey = request.song.stableKey()
                if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGenerations[songKey])) {
                    return@mapNotNull null
                }
                val state = if (boundedRoomWait) {
                    withDownloadClearRoomTimeout(
                        operation = "read cancellation operation state"
                    ) {
                        DownloadExecutionRoomStore.state(context, request.operationId)
                    }
                } else {
                    DownloadExecutionRoomStore.state(context, request.operationId)
                }
                val stopRequestedByUser = if (boundedRoomWait) {
                    withDownloadClearRoomTimeout(
                        operation = "read cancellation stop marker"
                    ) {
                        DownloadExecutionRoomStore.isStopped(
                            context,
                            request.operationId
                        )
                    }
                } else {
                    DownloadExecutionRoomStore.isStopped(
                        context,
                        request.operationId
                    )
                }
                if (!shouldCleanupCancelledPendingArtifacts(state, stopRequestedByUser)) {
                    return@mapNotNull null
                }
                CancelledPendingDownloadOperation(
                    stableKey = songKey,
                    operationId = request.operationId
                )
        }
        if (operations.isEmpty()) {
            return CancelledPendingCleanupOutcome()
        }
        val result = ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(
            context = context,
            operations = operations,
            onProgress = onProgress ?: { _, _ -> }
        )
        protectedReferencesOut?.addAll(result.protectedReferences)
        if (result.failedCount == 0) {
            return CancelledPendingCleanupOutcome()
        }
        val affectedSongKeys = result.failedStableKeys
        NPLogger.w(
            TAG,
            "批量取消 pending 半成品未完全清理，保持清空栅栏并重试: " +
                "operations=${operations.size}, failed=${result.failedCount}, " +
                "failedSongs=${affectedSongKeys.size}"
        )
        schedulePersistedTerminalTemporaryWriteCleanup(context)
        return CancelledPendingCleanupOutcome(
            residualSongKeys = affectedSongKeys,
            failedCount = result.failedCount
        )
    }
}

internal interface DownloadCommitArtifactsPort {
    suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences? = null,
        operationId: String? = null
    )

    suspend fun cleanupUnfinalizedDownloadForRetry(
        context: Context,
        song: SongItem,
        forceStorageRefresh: Boolean
    )
}
