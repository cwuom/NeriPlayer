package moe.ouom.neriplayer.core.download.manager.facade

import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.state.isPostCoreDownloadOperationState
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.rememberPendingDownloadQueue
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadConfirmedTransfer
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadPostCoreOperationRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferAdmission
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.commit.requiresDownloadFinalizationRecovery
import moe.ouom.neriplayer.core.download.presentation.resolveDownloadPreserveStaging
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey

private sealed interface DownloadOperationAdmission {
    data class Rejected(val result: DownloadExecutionResult) : DownloadOperationAdmission

    data class Accepted(
        val request: DownloadExecutionRequest,
        val attemptId: Long,
        val preserveStaging: Boolean,
        val requestGeneration: Long
    ) : DownloadOperationAdmission
}

internal fun shouldRestartPostCoreOperationForFreshTransferImpl(
    operationState: String?,
    artifactClaim: ManagedDownloadArtifactClaim
): Boolean {
    val acquiredArtifact = when (artifactClaim) {
        is ManagedDownloadArtifactClaim.Acquired -> artifactClaim.artifact
        else -> null
    }
    return requiresDownloadFinalizationRecovery(operationState) &&
        acquiredArtifact != null &&
        acquiredArtifact.audioReference.isNullOrBlank()
}

internal class DownloadExecution(
    private val admission: DownloadAdmission,
    private val batchRequests: DownloadBatchRequests,
    private val catalogDeletion: DownloadCatalogDeletion,
    private val deleteWaitingTasks: DownloadDeleteWaitingTasks,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadRuntime: DownloadRuntime,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val downloadPostCoreOperationRecovery: DownloadPostCoreOperationRecovery,
    private val downloadConfirmedTransfer: DownloadConfirmedTransfer,
    private val downloadTransferAdmission: DownloadTransferAdmission,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun startDownloadImpl(
        context: Context,
        song: SongItem,
        operationId: String,
        preserveStaging: Boolean = false,
        preparedAttemptId: Long? = null
    ): DownloadExecutionResult {
        val songKey = song.stableKey()
        val admissionTicket = admission.openDownloadAdmissionTicketOrNull(
            context = context,
            stableKey = songKey,
            operationId = operationId
        )
            ?: return DownloadExecutionResult.Cancelled
        if (!admission.isDownloadAdmissionTicketCurrent(
                context = context,
                admissionTicket = admissionTicket,
                stableKey = songKey,
                operationId = operationId
            )
        ) {
            return DownloadExecutionResult.Cancelled
        }
        return executeDownloadOperationImpl(
            context = context,
            song = song,
            operationId = operationId,
            preserveStaging = preserveStaging,
            preparedAttemptId = preparedAttemptId,
            admissionTicket = admissionTicket
        )
    }

    internal suspend fun executeDownloadOperationImpl(
        context: Context,
        song: SongItem,
        operationId: String,
        preserveStaging: Boolean = false,
        preparedAttemptId: Long? = null,
        admissionTicket: Long? = null
    ): DownloadExecutionResult {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        val capturedAdmissionTicket = admissionTicket
            ?: admission.openDownloadAdmissionTicketOrNull(
                context = appContext,
                stableKey = songKey,
                operationId = operationId
            )
            ?: return DownloadExecutionResult.Cancelled
        if (!admission.isDownloadAdmissionTicketCurrent(
                context = appContext,
                admissionTicket = capturedAdmissionTicket,
                stableKey = songKey,
                operationId = operationId
            )
        ) {
            return DownloadExecutionResult.Cancelled
        }
        if (
            ManagedDownloadDirectoryMutationFence.deferOperationIfActive(
                context = appContext,
                operationId = operationId
            )
        ) {
            return DownloadExecutionResult.AlreadyHandled
        }
        recoverExecutionPostCoreIfPresent(
            appContext, song, operationId, songKey, preparedAttemptId, capturedAdmissionTicket
        )?.let { return it }
        downloadAdmissionGate.awaitOpen()
        if (!catalogDeletion.awaitDownloadedSongDeletion(setOf(songKey))) {
            if (!admission.isDownloadAdmissionTicketCurrent(
                    context = appContext,
                    admissionTicket = capturedAdmissionTicket,
                    stableKey = songKey,
                    operationId = operationId
                )
            ) {
                return DownloadExecutionResult.Cancelled
            }
            deleteWaitingTasks.markDownloadWaitingForDeleteCleanup(
                context = appContext,
                songKey = songKey,
                operationId = operationId,
                expectedAttemptId = preparedAttemptId,
                admissionTicket = capturedAdmissionTicket
            )
            deleteWaitingTasks.scheduleDeleteCleanupRetry(
                context = appContext,
                songKeys = setOf(songKey),
                admissionTicket = capturedAdmissionTicket
            )
            return DownloadExecutionResult.Retry
        }
        var executionAdmission: DownloadOperationAdmission? = null
        // 清空快速阶段可能已经释放内存闸门，但持久栅栏仍会阻止旧请求回流
        val admitted = admission.admitDownloadMutation(
            context = appContext,
            admissionTicket = capturedAdmissionTicket,
            stableKey = songKey,
            operationId = operationId
        ) {
            executionAdmission = admitPersistedDownloadOperation(
                appContext, song, operationId, songKey, preparedAttemptId, preserveStaging
            )
        }
        if (!admitted) {
            return DownloadExecutionResult.Cancelled
        }
        val execution = when (val persisted = executionAdmission) {
            null -> return DownloadExecutionResult.Retry
            is DownloadOperationAdmission.Rejected -> return persisted.result
            is DownloadOperationAdmission.Accepted -> persisted
        }
        val persistedRequest = execution.request
        val effectiveAttemptId = execution.attemptId
        val requestGeneration = execution.requestGeneration
        downloadConfirmedTransfer.startDownloadConfirmed(
            context = appContext,
            song = song,
            cleanupBeforeStart = !execution.preserveStaging,
            requestGeneration = requestGeneration,
            admissionTicket = capturedAdmissionTicket,
            deferForNetworkPolicy = false,
            operationId = operationId,
            preparedAttemptId = effectiveAttemptId,
            artifactLeaseOwnerId = persistedRequest.artifactLeaseId,
            downloadAudioQuality = persistedRequest.downloadAudioQuality
        )
        return downloadPostCoreOperationRecovery.executionResultForOperation(
            context = appContext,
            operationId = operationId,
            songKey = songKey,
            expectedAttemptId = effectiveAttemptId
        )
    }

    private suspend fun recoverExecutionPostCoreIfPresent(
        appContext: Context,
        song: SongItem,
        operationId: String,
        songKey: String,
        preparedAttemptId: Long?,
        capturedAdmissionTicket: Long
    ): DownloadExecutionResult? {
        val operationStateBeforeDeletion = DownloadExecutionRoomStore.state(
            context = appContext,
            operationId = operationId
        )
        val restartMissingPostCoreArtifact = if (
            requiresDownloadFinalizationRecovery(operationStateBeforeDeletion)
        ) {
            // 重开判断必须和目录扫描/增强收尾共用歌曲锁，避免在另一条协程
            // 已经把 pending 提升为正式音频时仍按“无引用”重新传输
            downloadRuntime.withSongExecutionLock(songKey) {
                downloadPostCoreOperationRecovery.reopenMissingPostCoreArtifactForFreshTransfer(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedAttemptId = preparedAttemptId
                )
            }
        } else {
            false
        }
        if (
            operationStateBeforeDeletion in setOf(
                "COMPLETED",
                "FINALIZED",
                "CORE_COMMITTED",
                "ASSETS_ENRICHING",
                "DEGRADED_COMPLETE"
            ) && !restartMissingPostCoreArtifact
        ) {
            val recoveredPostCore = if (
                requiresDownloadFinalizationRecovery(operationStateBeforeDeletion)
            ) {
                downloadPostCoreOperationRecovery.recoverPostCoreDownloadOperation(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedAttemptId = preparedAttemptId,
                    admissionTicket = capturedAdmissionTicket
                )
            } else {
                true
            }
            if (!recoveredPostCore &&
                requiresDownloadFinalizationRecovery(
                    DownloadExecutionRoomStore.state(appContext, operationId)
                )
            ) {
                // 收尾已交给独立队列或启动 artifact 恢复。不能让当前宿主把
                // CORE_COMMITTED/ASSETS_ENRICHING/DEGRADED_COMPLETE 覆盖为 RETRYABLE，
                // 否则下一次重启会把收尾任务错误显示成普通“等待重试”并重新走传输调度
                return DownloadExecutionResult.AlreadyHandled
            }
            return downloadPostCoreOperationRecovery.executionResultForOperation(
                context = appContext,
                operationId = operationId,
                songKey = songKey,
                expectedAttemptId = preparedAttemptId
            )
        }
        return null
    }

    private suspend fun admitPersistedDownloadOperation(
        appContext: Context,
        song: SongItem,
        operationId: String,
        songKey: String,
        preparedAttemptId: Long?,
        preserveStaging: Boolean
    ): DownloadOperationAdmission {
        val persistedRequest = DownloadExecutionRoomStore.read(appContext, operationId)
            ?.takeIf { request -> request.song.stableKey() == songKey }
            ?: return DownloadOperationAdmission.Rejected(DownloadExecutionResult.MissingOperation)
        if (!DownloadExecutionRoomStore.isExecutionOwned(appContext, operationId, songKey)) {
            return DownloadOperationAdmission.Rejected(
                downloadPostCoreOperationRecovery.executionResultForOperation(
                    context = appContext,
                    operationId = operationId,
                    songKey = songKey,
                    expectedAttemptId = preparedAttemptId
                )
            )
        }
        if (
            downloadTransferAdmission.deferDownloadOperationExecutionForNetworkPolicyIfNeeded(
                context = appContext,
                request = persistedRequest,
                preparedAttemptId = preparedAttemptId
            )
        ) {
            return DownloadOperationAdmission.Rejected(DownloadExecutionResult.NetworkPolicyWaiting)
        }
        val durableAttemptIds = (preparedAttemptId ?: persistedRequest.attemptId)
            ?.takeIf { it > 0L }
            ?.let { attemptId -> mapOf(songKey to attemptId) }
            ?: emptyMap()
        val effectiveAttemptId = taskStore.ensureDownloadTasks(
            songs = listOf(song),
            status = DownloadStatus.QUEUED,
            durableAttemptIds = durableAttemptIds
        )[songKey] ?: return DownloadOperationAdmission.Rejected(DownloadExecutionResult.Retry)
        DownloadExecutionRoomStore.upsert(
            context = appContext,
            request = persistedRequest.copy(attemptId = effectiveAttemptId),
            state = "RUNNING"
        )
        runCatching {
            DownloadExecutionRoomStore.updateState(
                context = appContext,
                operationId = operationId,
                state = "RUNNING"
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "更新下载 operation 状态失败: ${error.message}", error)
        }
        if (!DownloadExecutionRoomStore.isExecutionOwned(appContext, operationId, songKey)) {
            taskStore.removeDownloadTask(
                songKey = songKey,
                expectedAttemptId = effectiveAttemptId
            )
            return DownloadOperationAdmission.Rejected(
                downloadPostCoreOperationRecovery.executionResultForOperation(
                    context = appContext,
                    operationId = operationId,
                    songKey = songKey,
                    expectedAttemptId = effectiveAttemptId
                )
            )
        }
        val admittedPreserveStaging = resolveDownloadPreserveStaging(
            persistedPreserveStaging = persistedRequest.preserveStaging,
            preserveRequested = preserveStaging
        )
        val admittedRequestGeneration = batchRequests.reuseOrBeginDownloadRequestGeneration(
            song = song,
            attemptId = effectiveAttemptId
        )
        // 前面读出请求以后，用户还可能改选音质，开始传输时以存下来的为准
        val storedQuality = DownloadExecutionRoomStore.read(appContext, operationId)?.downloadAudioQuality
        return DownloadOperationAdmission.Accepted(
            persistedRequest.copy(downloadAudioQuality = storedQuality ?: persistedRequest.downloadAudioQuality),
            effectiveAttemptId, admittedPreserveStaging, admittedRequestGeneration
        )
    }

    internal fun stopDownloadOperationImpl(
        context: Context,
        songKey: String,
        expectedAttemptId: Long?,
        rememberForRetry: Boolean,
        operationId: String? = null,
        knownOperationState: String? = null
    ) {
        val appContext = context.applicationContext
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        // 任务卡片可能已经被替代 operation 更新，先按 operation 身份停止旧宿主。
        // 不能让后面的 current attempt 检查把旧网络调用留在执行槽位里
        normalizedOperationId?.let { oldOperationId ->
            if (
                !isPostCoreDownloadOperationState(knownOperationState) &&
                    !audioOperations.isCoreCommitted(oldOperationId)
            ) {
                audioCancellation.pauseOperationDownloadForExecutionHost(oldOperationId)
            } else {
                audioCancellation.clearOperationPauseForExecutionHost(oldOperationId)
                NPLogger.d(
                    TAG,
                    "停止请求跳过已提交 core operation: operationId=$oldOperationId, " +
                        "state=$knownOperationState"
                )
            }
        }
        if (
            isDownloadClearFenceActive(appContext, stableKey = songKey) ||
                !taskStore.isDownloadAttemptCurrent(songKey, expectedAttemptId)
        ) {
            return
        }
        val task = taskStore.findTask(songKey) ?: return
        if (
            task.status != DownloadStatus.QUEUED &&
            task.status != DownloadStatus.DOWNLOADING &&
            task.status != DownloadStatus.WAITING_NETWORK
        ) {
            return
        }
        if (normalizedOperationId == null) {
            audioCancellation.pauseSongDownloadForExecutionHost(songKey)
        }
        if (
            isDownloadClearFenceActive(appContext, stableKey = songKey) ||
                !taskStore.isDownloadAttemptCurrent(songKey, expectedAttemptId)
        ) {
            return
        }
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey = songKey,
            status = DownloadStatus.WAITING_NETWORK,
            expectedAttemptId = task.attemptId
        )
        if (
            rememberForRetry &&
                !isDownloadClearFenceActive(appContext, stableKey = songKey) &&
                taskStore.isDownloadAttemptCurrent(songKey, expectedAttemptId)
        ) {
            rememberPendingDownloadQueue(appContext, listOf(task.song))
        }
    }

    internal fun cancelDownloadOperationFromHostImpl(
        songKey: String,
        operationId: String? = null
    ) {
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        if (normalizedOperationId == null) {
            audioCancellation.cancelSongDownload(songKey)
        } else {
            audioCancellation.cancelOperationDownload(
                songKey = songKey,
                operationIds = setOf(normalizedOperationId)
            )
        }
    }
}
