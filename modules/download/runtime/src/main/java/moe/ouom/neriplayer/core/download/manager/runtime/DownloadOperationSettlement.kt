package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.clear.DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
import moe.ouom.neriplayer.core.download.execution.host.DownloadTransferAdmissionDeferredException
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.DownloadStorageRecoveryWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClear
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntriesForOperation
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCorePublicationRecovery
import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryTriggers
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.DOWNLOAD_NETWORK_UNAVAILABLE_ERROR_CODE
import moe.ouom.neriplayer.core.download.policy.DOWNLOAD_SOURCE_UNAVAILABLE_ERROR_CODE
import moe.ouom.neriplayer.core.download.policy.DOWNLOAD_TRANSIENT_FAILURE_ERROR_CODE
import moe.ouom.neriplayer.core.download.policy.downloadSourceUnavailableErrorCode
import moe.ouom.neriplayer.core.download.resource.DOWNLOAD_STORAGE_SPACE_ERROR_CODE
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceDeferredException
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.core.player.download.source.RetryableDownloadFailureException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException

private suspend fun persistRetryableDownloadFailure(
    appContext: Context,
    song: SongItem,
    operationId: String?,
    expectedAttemptId: Long?,
    errorCode: String,
    retryNotBeforeMs: Long?
): Boolean {
    return operationId?.let { id ->
        runCatching {
            DownloadExecutionRoomStore.updateState(
                context = appContext,
                operationId = id,
                state = "RETRYABLE",
                errorCode = errorCode,
                expectedAttemptId = expectedAttemptId,
                retryNotBeforeMs = retryNotBeforeMs
            )
        }.onFailure { persistError ->
            NPLogger.w(
                TAG,
                "持久化可重试下载失败状态失败，保留宿主兜底: " +
                    "song=${song.name}, operationId=$id, error=${persistError.message}",
                persistError
            )
        }.getOrDefault(false)
    } ?: true
}

private suspend fun persistUnavailableDownloadBatchFailure(
    appContext: Context,
    song: SongItem,
    normalizedOperationId: String,
    songKey: String,
    attemptGuard: Long?
): Boolean {
    return runCatching {
        DownloadExecutionRoomStore.markBatchMembersForOperation(
            context = appContext,
            operationId = normalizedOperationId,
            stableKey = songKey,
            attemptId = attemptGuard,
            terminalBits = DownloadBatchMemberTerminal.FAILED
        )
        true
    }.onFailure { persistError ->
        NPLogger.w(
            TAG,
            "下载来源不可用时写入批次成员终态失败: " +
                "song=${song.name}, operationId=$normalizedOperationId, " +
                "error=${persistError.message}",
            persistError
        )
    }.getOrDefault(false)
}

internal fun isDownloadSourceUnavailableSettlementSuperseded(state: String?): Boolean {
    return state == null || state in setOf(
        "INVALID",
        "CANCEL_REQUESTED",
        "CANCELLED",
        "STOPPED",
        "CORE_COMMITTED",
        "ASSETS_ENRICHING",
        "FINALIZED",
        "DEGRADED_COMPLETE",
        "COMPLETED"
    )
}

internal class DownloadOperationSettlement(
    private val batchRequests: DownloadBatchRequests,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val corePublicationRecovery: DownloadCorePublicationRecovery,
    private val downloadCancellation: DownloadCancellationState,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val scheduling: DownloadScheduling,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val audioProgressPublisher: AudioDownloadProgressPublisher,
    private val downloadRecoveryTriggers: DownloadRecoveryTriggers,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates,
    private val downloadTaskClear: DownloadTaskClear
) {
    internal suspend fun settleDownloadWaitingForDirectoryMutation(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        acquiredLeaseId: String?,
        attemptId: Long
    ) {
        catalogArtifacts.markDownloadArtifactRetryable(
            context = appContext,
            song = song,
            leaseId = acquiredLeaseId,
            errorCode = DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
        )
        acquiredLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
        NPLogger.d(
            TAG,
            "下载提交已转入目录迁移持久等待: " +
                "song=${song.name}, operationId=$operationId"
        )
    }

    internal suspend fun settleDownloadWaitingForHostAdmission(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        acquiredLeaseId: String?,
        attemptId: Long,
        error: DownloadTransferAdmissionDeferredException
    ) {
        catalogArtifacts.markDownloadArtifactRetryable(
            context = appContext,
            song = song,
            leaseId = acquiredLeaseId,
            errorCode = "HOST_TRANSFER_ADMISSION_DEFERRED"
        )
        acquiredLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
        NPLogger.d(
            TAG,
            "宿主未授予传输槽位，保留 operation 等待重试: " +
                "song=${song.name}, operationId=$operationId, reason=${error.message}"
        )
        downloadRecoveryTriggers.wakeDownloadExecutionPumpAfterTransferAdmissionDeferredImpl(appContext)
    }

    internal suspend fun settleDownloadWaitingForStorageSpace(
        appContext: Context,
        song: SongItem,
        songKey: String,
        acquiredLeaseId: String?,
        attemptId: Long,
        error: DownloadStorageSpaceDeferredException
    ) {
        if (error.cancelAllDownloads) {
            requestStorageExhaustionCancellation(
                context = appContext,
                operationId = error.operationId,
                failureKind = error.failureKind
            )
            NPLogger.e(
                TAG,
                "确认下载存储耗尽，已请求取消全部下载任务: " +
                    "song=${song.name}, operationId=${error.operationId}, " +
                    "kind=${error.failureKind}"
            )
            return
        }
        val operationMarked = try {
            DownloadExecutionRoomStore.markWaitingForStorageMutation(
                context = appContext,
                operationId = error.operationId,
                errorCode = DOWNLOAD_STORAGE_SPACE_ERROR_CODE
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (markError: Throwable) {
            NPLogger.w(
                TAG,
                "写入空间等待 operation 状态失败，保留 artifact 凭据: " +
                    "operationId=${error.operationId}, error=${markError.message}",
                markError
            )
            false
        }
        if (operationMarked) {
            catalogArtifacts.markDownloadArtifactWaitingForStorage(
                context = appContext,
                song = song,
                leaseId = acquiredLeaseId,
                errorCode = DOWNLOAD_STORAGE_SPACE_ERROR_CODE
            )
            downloadTaskPresentationUpdates.updateTaskStatusImpl(
                songKey,
                DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = attemptId
            )
            DownloadStorageRecoveryWorker.schedule(appContext)
            NPLogger.w(
                TAG,
                "下载因空间不足转入可恢复等待，保留 operation、lease 和工作文件: " +
                    "song=${song.name}, operationId=${error.operationId}"
            )
        } else {
            NPLogger.d(
                TAG,
                "空间等待未覆盖当前 operation，保留取消或新代次结果: " +
                    "song=${song.name}, operationId=${error.operationId}"
            )
        }
    }

    internal suspend fun settleCancelledConfirmedDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        admissionTicket: Long?,
        acquiredLeaseId: String?,
        attemptId: Long
    ) {
        val coreRecoveryScheduled = corePublicationRecovery.recoverCorePublicationAfterExecutionCancellation(
            context = appContext,
            song = song,
            operationId = operationId,
            expectedAttemptId = attemptId,
            requestGeneration = requestGeneration,
            admissionTicket = admissionTicket,
            artifactLeaseId = acquiredLeaseId
        )
        if (coreRecoveryScheduled) {
            // core 已经提交后，宿主取消只代表本次执行结束，不能把正式发布凭据
            // 当成普通取消释放，否则 pending 音频只能等到下一次冷启动
            return
        }
        val pausedForNetworkPolicy =
            audioOperations.isNetworkPolicyPaused(songKey) ||
                operationId?.let(
                    audioCancellation::isOperationPausedForExecutionHost
                ) == true
        if (!pausedForNetworkPolicy) {
            acquiredLeaseId?.let { leaseId ->
                if (!catalogArtifacts.handOffDownloadArtifactLeaseToTaskClear(
                        context = appContext,
                        songKey = songKey,
                        operationId = operationId,
                        expectedLeaseId = leaseId
                    )
                ) {
                    catalogArtifacts.releaseDownloadArtifactClaim(appContext, song, leaseId)
                }
            }
        }
        if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
            return
        }
        if (pausedForNetworkPolicy) {
            downloadTaskPresentationUpdates.updateTaskStatusImpl(
                songKey,
                DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = attemptId
            )
        } else {
            downloadCancellation.unmarkCancelled(songKey)
            downloadTaskPresentationUpdates.updateTaskStatusImpl(songKey, DownloadStatus.CANCELLED, attemptId, operationId = operationId)
            batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
                appContext,
                setOf(songKey),
                requestGeneration
            )
        }
    }

    internal suspend fun settleStaleConfirmedDownloadFailure(
        appContext: Context,
        song: SongItem,
        songKey: String,
        requestGeneration: Long,
        acquiredLeaseId: String?
    ): Boolean {
        if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
            catalogArtifacts.markDownloadArtifactRetryable(
                context = appContext,
                song = song,
                leaseId = acquiredLeaseId,
                errorCode = "STALE_DOWNLOAD_FAILED"
            )
            acquiredLeaseId?.let { leaseId ->
                executionState.releaseArtifactLease(songKey, leaseId)
            }
            return true
        }
        return false
    }

    internal suspend fun settleConfirmedDownloadSourceUnavailable(
        appContext: Context,
        song: SongItem,
        operationId: String?,
        requestGeneration: Long,
        acquiredLeaseId: String?,
        attemptId: Long,
        error: DownloadSourceUnavailableException
    ) {
        val settled = withContext(NonCancellable) {
            settleUnavailableDownloadSourceFailure(
                context = appContext,
                song = song,
                operationId = operationId,
                expectedAttemptId = attemptId,
                expectedLeaseId = acquiredLeaseId,
                requestGeneration = requestGeneration,
                failureReason = error.failureReason,
                failureMessage = error.userMessage
            )
        }
        if (!settled) {
            NPLogger.w(
                TAG,
                "下载来源不可用终态尚未持久化，保留 operation 重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            throw error
        }
    }

    internal suspend fun settleExitedConfirmedDownload(
        appContext: Context,
        song: SongItem,
        operationId: String?,
        acquiredLeaseId: String?
    ) {
        withContext(NonCancellable) {
            runCatching {
                settleUnfinishedDownloadArtifactLease(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedLeaseId = acquiredLeaseId
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "单曲下载退出时 artifact lease 收敛失败，保留恢复凭据: " +
                        "song=${song.name}, error=${error.message}",
                    error
                )
            }
            operationId?.let(audioCancellation::clearOperationPauseForExecutionHost)
        }
    }

    internal suspend fun deferRetryableDownloadFailure(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedAttemptId: Long?,
        expectedLeaseId: String?,
        error: RetryableDownloadFailureException,
        requestGeneration: Long? = null
    ) {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        val serverFailure = SubsonicException.find(error)
        if (serverFailure?.retryable == false) {
            val settled = settleUnavailableDownloadSourceFailure(
                context = appContext,
                song = song,
                operationId = operationId,
                expectedAttemptId = expectedAttemptId,
                expectedLeaseId = expectedLeaseId,
                requestGeneration = requestGeneration
                    ?: requestGenerationTracker.currentGeneration(songKey) ?: 0L
            )
            if (!settled) throw error
            return
        }
        val previousProgress = taskStore.findTask(songKey)?.progress
        val serverRetryAfterMs = serverFailure?.retryAfterMs?.takeIf { it > 0L }
        val networkUnavailable = error.networkUnavailable && serverRetryAfterMs == null
        val errorCode = when {
            serverRetryAfterMs != null -> "DOWNLOAD_SERVER_RETRY_AFTER"
            networkUnavailable -> DOWNLOAD_NETWORK_UNAVAILABLE_ERROR_CODE
            else -> error.errorCode ?: DOWNLOAD_TRANSIENT_FAILURE_ERROR_CODE
        }
        val retryNotBeforeMs = (serverRetryAfterMs ?: error.retryAfterMs)
            ?.coerceIn(0L, java.util.concurrent.TimeUnit.DAYS.toMillis(1L))
            ?.let { delayMs ->
                val nowMs = System.currentTimeMillis()
                if (nowMs > Long.MAX_VALUE - delayMs) Long.MAX_VALUE else nowMs + delayMs
            }
        val operationRetryPersisted = persistRetryableDownloadFailure(
            appContext, song, operationId, expectedAttemptId, errorCode, retryNotBeforeMs
        )
        if (!operationRetryPersisted) return
        val retryExhausted = operationId?.let {
            DownloadExecutionRoomStore.state(appContext, it) == "INVALID"
        } ?: true
        if (retryExhausted) {
            catalogArtifacts.markDownloadArtifactRetryable(context, song, expectedLeaseId, errorCode)
            expectedLeaseId?.let { executionState.releaseArtifactLease(songKey, it) }
            // 共享泵接管的批次成员没有在展示中绑定 operation，终态必须携带 operation 才能收口
            downloadTaskPresentationUpdates.updateTaskStatusImpl(songKey, DownloadStatus.FAILED, expectedAttemptId, operationId = operationId)
            forgetPendingDownloadQueueEntriesForOperation(appContext, songKey, operationId)
            NPLogger.w(TAG, "下载自动恢复次数已耗尽，保留任务供手动重试: " +
                "song=${song.name}, operationId=$operationId, errorCode=$errorCode")
            return
        }
        val retryStatus = if (networkUnavailable) {
            DownloadStatus.WAITING_NETWORK
        } else {
            DownloadStatus.QUEUED
        }
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey = songKey,
            status = retryStatus,
            expectedAttemptId = expectedAttemptId
        )
        val retryProgress = DownloadProgress(
            songKey = songKey,
            songId = song.id,
            fileName = previousProgress?.fileName
                ?: ManagedDownloadStorage.buildDisplayBaseName(song),
            bytesRead = previousProgress?.bytesRead ?: 0L,
            totalBytes = previousProgress?.totalBytes ?: 0L,
            speedBytesPerSec = 0L,
            stage = DownloadStage.WAITING_RETRY,
            attemptId = expectedAttemptId,
            operationId = operationId,
            durableBytesRead = previousProgress?.durableBytesRead
        )
        taskStore.restoreProgress(retryProgress)
        audioProgressPublisher.publishStageProgress(
            songId = retryProgress.songId,
            songKey = retryProgress.songKey,
            fileName = retryProgress.fileName,
            stage = retryProgress.stage,
            attemptId = retryProgress.attemptId,
            operationId = retryProgress.operationId,
            bytesRead = retryProgress.bytesRead,
            totalBytes = retryProgress.totalBytes
        )
        catalogArtifacts.markDownloadArtifactRetryable(
            context = appContext,
            song = song,
            leaseId = expectedLeaseId,
            errorCode = errorCode
        )
        expectedLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        NPLogger.w(
            TAG,
            "下载失败已转入持久恢复队列: song=${song.name}, errorCode=$errorCode, " +
                "operationId=$operationId, offline=$networkUnavailable, " +
                "persisted=$operationRetryPersisted"
        )
    }

    internal suspend fun settleUnavailableDownloadSourceFailure(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedAttemptId: Long?,
        expectedLeaseId: String?,
        requestGeneration: Long,
        failureReason: DownloadFailureReason = DownloadFailureReason.SOURCE_UNAVAILABLE,
        failureMessage: String? = null
    ): Boolean {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
        val operationMetadata = normalizedOperationId?.let { id ->
            val metadataResult = runCatching {
                DownloadExecutionRoomStore.readOperationRequestMetadata(appContext, setOf(id))[id]
            }
            if (metadataResult.isFailure) {
                NPLogger.w(
                    TAG,
                    "下载来源不可用时读取 operation 状态失败，保留重试: " +
                        "song=${song.name}, operationId=$id, " +
                        "error=${metadataResult.exceptionOrNull()?.message}"
                )
                return false
            }
            metadataResult.getOrNull()
        }
        if (
            normalizedOperationId != null && (
                operationMetadata == null ||
                    isDownloadSourceUnavailableSettlementSuperseded(operationMetadata.state) ||
                    operationMetadata.stableKey != songKey ||
                    expectedAttemptId != null && operationMetadata.attemptId != expectedAttemptId
                )
        ) {
            return true
        }
        val attemptGuard = expectedAttemptId ?: operationMetadata?.attemptId

        if (!settleUnavailableDownloadArtifact(appContext, song, normalizedOperationId, expectedLeaseId)) {
            return false
        }

        if (normalizedOperationId != null) {
            if (!persistUnavailableDownloadBatchFailure(appContext, song, normalizedOperationId, songKey, attemptGuard)) {
                return false
            }
            val invalidated = runCatching {
                DownloadExecutionRoomStore.updateState(
                    context = appContext,
                    operationId = normalizedOperationId,
                    state = "INVALID",
                    errorCode = downloadSourceUnavailableErrorCode(failureReason),
                    expectedAttemptId = attemptGuard
                )
            }.onFailure { persistError ->
                NPLogger.w(
                    TAG,
                    "下载来源不可用时终止 operation 失败: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "error=${persistError.message}",
                    persistError
                )
            }.getOrDefault(false)
            if (!invalidated) {
                val latestMetadataResult = runCatching {
                    DownloadExecutionRoomStore.readOperationRequestMetadata(
                        appContext, setOf(normalizedOperationId)
                    )[normalizedOperationId]
                }
                if (latestMetadataResult.isFailure) {
                    return false
                }
                val latestMetadata = latestMetadataResult.getOrNull()
                if (
                    latestMetadata == null ||
                        isDownloadSourceUnavailableSettlementSuperseded(latestMetadata.state) ||
                        latestMetadata.stableKey != songKey ||
                        attemptGuard != null && latestMetadata.attemptId != attemptGuard
                ) {
                    return true
                }
                return false
            }
            forgetPendingDownloadQueueEntriesForOperation(
                context = appContext,
                songKey = songKey,
                operationId = normalizedOperationId
            )
        }

        expectedLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey = songKey,
            status = DownloadStatus.FAILED,
            expectedAttemptId = attemptGuard,
            operationId = normalizedOperationId,
            failureReason = failureReason,
            failureMessage = failureMessage
        )
        if (normalizedOperationId == null) {
            batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
                context = appContext,
                songKeys = setOf(songKey),
                generation = requestGeneration
            )
        }
        scheduling.wakeDownloadExecutionPump(
            context = appContext,
            reason = "download_source_unavailable"
        )
        NPLogger.w(
            TAG,
            "下载来源确认不可用，已停止自动重试并触发补位: " +
                "song=${song.name}, operationId=$normalizedOperationId, reason=$failureReason"
        )
        return true
    }

    private suspend fun settleUnavailableDownloadArtifact(
        appContext: Context,
        song: SongItem,
        normalizedOperationId: String?,
        expectedLeaseId: String?
    ): Boolean {
        return expectedLeaseId?.let { leaseId ->
            runCatching {
                managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                    context = appContext,
                    song = song,
                    expectedLeaseId = leaseId,
                    requestedState = ManagedDownloadArtifactState.FAILED_RETRYABLE,
                    errorCode = DOWNLOAD_SOURCE_UNAVAILABLE_ERROR_CODE
                )
            }.onFailure { settleError ->
                NPLogger.w(
                    TAG,
                    "下载来源不可用时收口 artifact 失败: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "error=${settleError.message}",
                    settleError
                )
            }.getOrDefault(false)
        } ?: true
    }

    internal suspend fun requestStorageExhaustionCancellation(
        context: Context,
        operationId: String,
        failureKind: moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
    ) = withContext(NonCancellable) {
        runCatching {
            // 先用轻量事务把所有 operation 置为取消请求，防止当前执行在
            // 全局清空协程真正启动前被共享泵再次取出
            DownloadExecutionRoomStore.requestCancelAllFast(context.applicationContext)
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "空间耗尽快速取消标记失败，继续启动完整清空: " +
                    "operationId=$operationId, kind=$failureKind, error=${error.message}",
                error
            )
        }
        if (!startupRecoveryState.storageExhaustionCancellation.tryBegin()) {
            return@withContext
        }
        val cancellationJob = try {
            downloadTaskClear.requestAllDownloadTaskCancellation()
        } catch (error: Throwable) {
            // 清空入口同步失败时允许下一次空间错误重新触发全局取消
            startupRecoveryState.storageExhaustionCancellation.finish()
            NPLogger.e(
                TAG,
                "空间耗尽全局取消入口启动失败: " +
                    "operationId=$operationId, kind=$failureKind, error=${error.message}",
                error
            )
            return@withContext
        }
        cancellationJob.invokeOnCompletion {
            startupRecoveryState.storageExhaustionCancellation.finish()
        }
    }

    internal suspend fun settleUnfinishedDownloadArtifactLease(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedLeaseId: String?
    ) {
        val leaseId = expectedLeaseId?.trim()?.takeIf(String::isNotBlank) ?: return
        val songKey = song.stableKey()
        if (catalogArtifacts.handOffDownloadArtifactLeaseToTaskClear(
                context = context,
                songKey = songKey,
                operationId = operationId,
                expectedLeaseId = leaseId
            )
        ) {
            return
        }
        val operationState = operationId?.let { id ->
            runCatching { DownloadExecutionRoomStore.state(context, id) }.logFallback(TAG) { "释放成品租约前读取下载状态失败: operationId=$id" }.getOrNull()
        }
        val artifactState = runCatching {
            managedDownloadArtifactCoordinator.currentStateAnyRoot(
                context = context,
                song = song,
                expectedLeaseId = leaseId
            )
        }.logFallback(TAG) { "释放成品租约前读取成品状态失败: song=${song.name}" }.getOrNull()
        val cancellationRequested = downloadCancellation.isCancelled(songKey) ||
            operationState == "CANCEL_REQUESTED" ||
            operationState == "CANCELLED" ||
            operationState == "STOPPED"
        if (cancellationRequested) {
            catalogArtifacts.releaseDownloadArtifactClaim(context, song, leaseId)
            return
        }
        if (artifactState == ManagedDownloadArtifactState.FAILED_RETRYABLE) {
            executionState.releaseArtifactLease(songKey, leaseId)
            return
        }
        if (artifactState in setOf(
                ManagedDownloadArtifactState.WAITING_STORAGE,
                ManagedDownloadArtifactState.COMMITTING,
                ManagedDownloadArtifactState.CORE_COMMITTED,
                ManagedDownloadArtifactState.ASSETS_ENRICHING,
                ManagedDownloadArtifactState.DEGRADED_COMPLETE,
                ManagedDownloadArtifactState.FINALIZED
            )
        ) {
            // core 已经落盘，后续增强或启动恢复仍需要这条凭据
            if (artifactState == ManagedDownloadArtifactState.FINALIZED) {
                executionState.releaseArtifactLease(songKey, leaseId)
            }
            return
        }
        catalogArtifacts.markDownloadArtifactRetryable(
            context = context,
            song = song,
            leaseId = leaseId,
            errorCode = "DOWNLOAD_EXECUTION_EXITED"
        )
        executionState.releaseArtifactLease(songKey, leaseId)
    }
}
