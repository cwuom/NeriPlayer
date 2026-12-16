package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.retry.ARTIFACT_LEASE_CONTENDED_ERROR_CODE
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.facade.shouldRestartPostCoreOperationForFreshTransferImpl
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadInvalidCoreRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadRecoveryLease
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.commit.isDownloadFinalizationDurablySettled
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal class DownloadPostCoreOperationRecovery(
    private val admission: DownloadAdmission,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val batchPresentation: DownloadBatchPresentation,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val executionState: DownloadExecutionState,
    private val finalization: DownloadFinalization,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val recoveryLease: DownloadRecoveryLease,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates,
    private val downloadBatchFinalizationLookup: DownloadBatchFinalizationLookup,
    private val downloadInvalidCoreRecovery: DownloadInvalidCoreRecovery
) {
    internal suspend fun restorePostCoreDownloadTask(
        context: Context,
        request: DownloadExecutionRequest,
        admissionTicket: Long,
        expectedRetryAttemptId: Long? = null
    ): Long? {
        val songKey = request.song.stableKey()
        val entry = DownloadExecutionRoomStore.readPostCoreRecoveryEntries(context, listOf(request.operationId))
            .singleOrNull { entry ->
                entry.request.song.stableKey() == songKey &&
                    entry.request.attemptId == request.attemptId
            }
            ?: return null
        val persistedRequest = entry.request
        val song = persistedRequest.song
        val operationId = persistedRequest.operationId
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket, songKey, operationId) ||
            downloadCancellation.isCancelled(songKey) ||
            !DownloadExecutionRoomStore.isArtifactRecoveryAllowed(
                context, operationId, respectRetryDeadline = false
            )
        ) return null
        val networkEligible = isPostCoreRecoveryNetworkEligible(
            persistedRequest.requiresWifiNetwork,
            context.currentDownloadNetworkTypeOrNull(),
            networkPolicy.mobileDataOverrideAllowed
        )
        val status = if (assetEnrichmentCoordinator.isActive(operationId) || networkEligible) {
            DownloadStatus.QUEUED
        } else {
            DownloadStatus.WAITING_NETWORK
        }
        // 收尾绕过传输入口，必须自行恢复进度身份，用户才能看到并取消复用的任务
        val attemptId = taskStore.ensureDownloadTaskForRecovery(
            song = song,
            status = status,
            durableAttemptId = persistedRequest.attemptId,
            operationId = operationId,
            expectedRetryAttemptId = expectedRetryAttemptId
        ) ?: return null
        if (persistedRequest.attemptId == null && !DownloadExecutionRoomStore.ensureAttemptId(
                context, operationId, songKey, attemptId
            )) {
            taskStore.removeDownloadTask(songKey, attemptId)
            return null
        }
        val currentEntry = DownloadExecutionRoomStore.readPostCoreRecoveryEntries(context, listOf(operationId))
            .singleOrNull { entry ->
                entry.request.song.stableKey() == songKey && entry.request.attemptId == attemptId
            }
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket, songKey, operationId) ||
            downloadCancellation.isCancelled(songKey) || currentEntry == null
        ) {
            taskStore.removeDownloadTask(songKey, attemptId)
            return null
        }
        val checkpoint = DownloadExecutionRoomStore.readProgressCheckpoint(
            context, operationId, songKey, attemptId
        )
        val waitingForRetry = !assetEnrichmentCoordinator.isActive(operationId) &&
            currentEntry.nextRetryAtMs?.let { it > System.currentTimeMillis() } == true
        downloadTaskPresentationUpdates.publishDownloadStage(
            song = song,
            stage = if (waitingForRetry) {
                DownloadStage.WAITING_RETRY
            } else {
                DownloadStage.ASSETS_ENRICHING
            },
            operationId = operationId,
            attemptId = attemptId,
            bytesRead = checkpoint?.bytesWritten ?: 0L,
            totalBytes = checkpoint?.totalBytes ?: 0L
        )
        return attemptId
    }

    internal suspend fun reopenMissingPostCoreArtifactForFreshTransfer(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedAttemptId: Long?
    ): Boolean {
        val request = DownloadExecutionRoomStore.read(context, operationId)
            ?.takeIf { persisted -> persisted.song.stableKey() == song.stableKey() }
            ?: return false
        val artifactClaim = try {
            managedDownloadArtifactCoordinator.claim(
                context = context,
                song = song,
                reconcileStorage = false,
                leaseOwnerId = request.artifactLeaseId,
                // 这是自动的 post-core 恢复，不是用户明确的重新下载。
                // 即使请求最初来自用户，也不能在已有音频引用时把收尾重新抢成传输。
                allowFreshTransferReclaim = false
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "检查缺失 core 音频引用失败，保留收尾恢复: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            return false
        }
        if (!shouldRestartPostCoreOperationForFreshTransferImpl(
                operationState = DownloadExecutionRoomStore.state(context, operationId),
                artifactClaim = artifactClaim
            )
        ) {
            return false
        }
        val acquiredArtifact = (artifactClaim as? ManagedDownloadArtifactClaim.Acquired)
            ?.artifact
            ?: return false
        val leaseId = acquiredArtifact.leaseId
            ?: return false
        // artifact 行可能在上一轮收尾中丢失引用，但正式目录或 .tmp 里仍保留
        // 同一 operation 的可恢复音频。先重新绑定物理凭据，禁止无谓重传。
        val recoverableAudio = downloadBatchFinalizationLookup.findPendingAudioForFinalization(
            context = context,
            song = song,
            operationId = operationId,
            preferredAudioName = acquiredArtifact.audioName,
            preferredAudioReference = acquiredArtifact.audioReference
        )
        if (recoverableAudio != null) {
            val reboundResult = runCatching {
                managedDownloadArtifactCoordinator.markCoreCommitted(
                    context = context,
                    song = song,
                    storedAudio = recoverableAudio,
                    expectedLeaseId = leaseId
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "已有可恢复音频但 artifact 引用回写失败，保留收尾恢复: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "error=${error.message}",
                    error
                )
            }.getOrNull()
            val rebound = reboundResult?.isApplied == true
            if (rebound) {
                executionState.bindArtifactLease(song.stableKey(), leaseId)
                NPLogger.d(
                    TAG,
                    "core operation 已有可恢复音频，跳过重新传输: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "file=${recoverableAudio.name}"
                )
            } else {
                NPLogger.w(
                    TAG,
                    "已有可恢复音频但 artifact 引用未确认，保留收尾恢复: " +
                        "song=${song.name}, operationId=$operationId, result=$reboundResult"
                )
            }
            return false
        }
        val reopened = DownloadExecutionRoomStore.reopenMissingPostCoreArtifactForFreshTransfer(
            context = context,
            operationId = operationId,
            stableKey = song.stableKey(),
            expectedAttemptId = expectedAttemptId ?: request.attemptId,
            errorCode = "CORE_AUDIO_REFERENCE_MISSING"
        )
        if (!reopened) {
            return false
        }
        executionState.bindArtifactLease(song.stableKey(), leaseId)
        NPLogger.w(
            TAG,
            "core operation 缺少音频引用，已重新开启真实传输: " +
                "song=${song.name}, operationId=$operationId"
        )
        return true
    }

    internal suspend fun recoverPostCoreDownloadOperation(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedAttemptId: Long?,
        admissionTicket: Long,
        expeditedAssetEnrichment: Boolean = false
    ): Boolean {
        var finalized = false
        downloadRuntime.withSongExecutionLock(song.stableKey()) {
            val restoredAttemptId = restorePostCoreRecoveryAttempt(
                context, song, operationId, expectedAttemptId, admissionTicket
            ) ?: return@withSongExecutionLock
            val recoveryClaim = recoveryLease.claimArtifactForRecovery(
                context = context,
                song = song,
                operationId = operationId,
                expectedAttemptId = restoredAttemptId
            )
            val claim = recoveryClaim?.claim
            if (claim == null || claim is ManagedDownloadArtifactClaim.InFlight) {
                NPLogger.d(
                    TAG,
                    "core operation 的 artifact 正由其它 owner 收尾，等待下一轮恢复: " +
                        "song=${song.name}, operationId=$operationId"
                )
                admission.scheduleStartupArtifactRecovery(context)
                return@withSongExecutionLock
            }
            val request = recoveryClaim.request
            if (request?.attemptId != restoredAttemptId) return@withSongExecutionLock
            val artifact = recoveryClaim.artifact
            // 恢复使用独立且跨进程稳定的 owner，迟到的原下载回调仍携带 request lease
            // 因而不能再把当前恢复租约清成 FAILED_RETRYABLE
            val expectedArtifactLeaseId = artifact?.leaseId
            val referencedAudio = artifact?.audioReference?.let { resolveStoredAudio(context, it) }
            val invalidReason = referencedAudio?.let { downloadInvalidCoreRecovery.invalidCoreAudioReason(context, song, it, operationId) }
            if (referencedAudio != null && invalidReason != null) {
                downloadInvalidCoreRecovery.requeueInvalidCoreAudio(
                    context, song, operationId, referencedAudio.reference,
                    expectedArtifactLeaseId, invalidReason
                )
                return@withSongExecutionLock
            }
            val storedAudio = downloadBatchFinalizationLookup.findPendingAudioForFinalization(
                context = context,
                song = song,
                operationId = operationId,
                preferredAudioName = artifact?.audioName,
                preferredAudioReference = artifact?.audioReference
            )
            if (storedAudio == null) {
                if (artifact != null && downloadInvalidCoreRecovery.requeueConfirmedMissingCoreAudio(
                        context = context,
                        song = song,
                        operationId = operationId,
                        audioReference = artifact.audioReference,
                        audioName = artifact.audioName,
                        expectedLeaseId = expectedArtifactLeaseId
                    )
                ) {
                    return@withSongExecutionLock
                }
                NPLogger.w(
                    TAG,
                    "core operation 暂未找到可确认音频，保留恢复凭据: " +
                        "song=${song.name}, operationId=$operationId"
                )
                admission.scheduleStartupArtifactRecovery(context)
            } else {
                val finalizationAttemptId = restoredAttemptId
                finalizeRecoveredPostCoreAudio(
                    context, song, operationId, finalizationAttemptId, expectedArtifactLeaseId, storedAudio,
                    admissionTicket, expeditedAssetEnrichment
                )
                val currentTask = taskStore.findTask(song.stableKey())
                val matchingCompletedTask = currentTask?.takeIf { task ->
                    task.status == DownloadStatus.COMPLETED &&
                        task.attemptId == finalizationAttemptId
                }
                val operationState = runCatching {
                    DownloadExecutionRoomStore.state(context, operationId)
                }.logFallback(TAG) { "收尾恢复读取下载状态失败: operationId=$operationId" }.getOrNull()
                val artifactState = runCatching {
                    managedDownloadArtifactCoordinator.currentStateAnyRoot(
                        context = context,
                        song = song,
                        expectedLeaseId = expectedArtifactLeaseId
                    )
                }.logFallback(TAG) { "收尾恢复读取成品状态失败: operationId=$operationId" }.getOrNull()
                val durablePostCore = isDownloadFinalizationDurablySettled(
                    operationState = operationState,
                    artifactState = artifactState?.name
                )
                val settledTaskAttemptId = settleAndRemoveRecoveredTask(
                    songKey = song.stableKey(),
                    expectedAttemptId = finalizationAttemptId,
                    promoteStatus = durablePostCore
                )
                finalized = settledTaskAttemptId != null || durablePostCore
                if (!finalized) {
                    NPLogger.w(
                        TAG,
                        "core operation 收尾未确认持久完成，保留恢复凭据: " +
                            "song=${song.name}, operationId=$operationId, " +
                            "operationState=$operationState, artifactState=$artifactState, " +
                            "taskStatus=${currentTask?.status}, " +
                            "taskAttemptId=${currentTask?.attemptId}, " +
                            "expectedAttemptId=$finalizationAttemptId"
                    )
                } else {
                    batchPresentation.markBatchDownloadPresentationTerminal(
                        songKey = song.stableKey(),
                        attemptId = settledTaskAttemptId ?: matchingCompletedTask?.attemptId ?: finalizationAttemptId,
                        terminalState = BatchDownloadTerminalState.COMPLETED,
                        operationId = operationId
                    )
                }
            }
        }
        return finalized
    }

    private suspend fun restorePostCoreRecoveryAttempt(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedAttemptId: Long?,
        admissionTicket: Long
    ): Long? {
        val pendingRequest = DownloadExecutionRoomStore.read(context, operationId)
            ?.takeIf { request ->
                request.song.stableKey() == song.stableKey() &&
                    (expectedAttemptId == null || request.attemptId == expectedAttemptId)
            } ?: return null
        val restoredAttemptId = restorePostCoreDownloadTask(context, pendingRequest, admissionTicket)
            ?: return null
        // Worker 可能在原下载登记增强协程之前选中同一 operation，拿到歌曲锁后
        // 必须重新检查进程内 owner，避免用恢复 lease 抢走仍在执行的原收尾任务
        if (assetEnrichmentCoordinator.isActive(operationId)) {
            NPLogger.d(
                TAG,
                "core operation 已由进程内资产增强接管，跳过重复恢复: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(context, operationId)) {
            return null
        }
        // 收尾不再经过传输入口，必须独立解除旧网络暂停，且不能覆盖新的断网或取消
        val networkReady = synchronized(networkPolicy.wifiBoundPolicyMutationLock) {
            if (!admission.isDownloadAdmissionTicketCurrent(
                    context, admissionTicket,
                    stableKey = song.stableKey(), operationId = operationId
                ) ||
                downloadCancellation.isCancelled(song.stableKey()) ||
                !isPostCoreRecoveryNetworkEligible(
                    pendingRequest.requiresWifiNetwork,
                    context.currentDownloadNetworkTypeOrNull(),
                    networkPolicy.mobileDataOverrideAllowed
                )
            ) {
                false
            } else {
                audioOperations.removeNetworkPolicyPaused(setOf(song.stableKey()))
                audioCancellation.clearOperationPauseForExecutionHost(operationId)
                true
            }
        }
        if (!networkReady) return null
        return restoredAttemptId
    }

    private suspend fun finalizeRecoveredPostCoreAudio(
        context: Context,
        song: SongItem,
        operationId: String,
        finalizationAttemptId: Long,
        expectedArtifactLeaseId: String?,
        storedAudio: StoredEntry,
        admissionTicket: Long,
        expeditedAssetEnrichment: Boolean
    ) {
        try {
            finalization.finalizeCompletedDownload(
                context = context,
                song = song,
                expectedAttemptId = finalizationAttemptId,
                operationId = operationId,
                expectedArtifactLeaseId = expectedArtifactLeaseId,
                storedAudioHint = storedAudio,
                allowMissingTask = true,
                admissionTicket = admissionTicket,
                expeditedAssetEnrichment = expeditedAssetEnrichment
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: DownloadStorageMutationDeferredException) {
            NPLogger.d(
                TAG,
                "core operation 收尾遇到目录迁移，保留恢复凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "core operation 收尾失败，保留恢复凭据: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
        }
    }

    internal fun settleAndRemoveRecoveredTask(
        songKey: String,
        expectedAttemptId: Long?,
        promoteStatus: Boolean
    ): Long? {
        var task = taskStore.findTask(songKey) ?: return null
        if (expectedAttemptId != null && task.attemptId != expectedAttemptId) {
            return null
        }
        if (task.status != DownloadStatus.COMPLETED) {
            if (!promoteStatus || task.status == DownloadStatus.CANCELLED) {
                return null
            }
            downloadTaskPresentationUpdates.updateTaskStatusImpl(
                songKey = songKey,
                status = DownloadStatus.COMPLETED,
                expectedAttemptId = task.attemptId,
                settleBatchPresentation = false
            )
            task = taskStore.findTask(songKey) ?: return null
        }
        if (
            task.status != DownloadStatus.COMPLETED ||
            expectedAttemptId != null && task.attemptId != expectedAttemptId
        ) {
            return null
        }
        taskStore.removeDownloadTask(
            songKey = songKey,
            expectedAttemptId = task.attemptId
        )
        return task.attemptId
    }

    internal suspend fun executionResultForOperation(
        context: Context,
        operationId: String,
        songKey: String,
        expectedAttemptId: Long?
    ): DownloadExecutionResult {
        if (DownloadExecutionRoomStore.isStopped(context, operationId)) {
            return DownloadExecutionResult.UserStopped
        }
        when (DownloadExecutionRoomStore.state(context, operationId)) {
            "COMPLETED",
            "FINALIZED" -> return DownloadExecutionResult.Accepted
            "CANCEL_REQUESTED",
            "CANCELLED" -> return DownloadExecutionResult.Cancelled
            "STOPPED" -> return DownloadExecutionResult.UserStopped
            "INVALID" -> return DownloadExecutionResult.MissingOperation
            METADATA_ACTION_REQUIRED_OPERATION_STATE -> {
                return DownloadExecutionResult.UserActionRequired
            }
            "RETRYABLE" -> {
                val lastErrorCode = runCatching {
                    DownloadExecutionRoomStore.readOperationHeaders(
                        context = context,
                        operationIds = listOf(operationId)
                    )[operationId]?.lastErrorCode
                }.logFallback(TAG) { "读取下载错误码失败: operationId=$operationId" }.getOrNull()
                return if (lastErrorCode == ARTIFACT_LEASE_CONTENDED_ERROR_CODE) {
                    DownloadExecutionResult.AlreadyHandled
                } else {
                    DownloadExecutionResult.Retry
                }
            }
            WAITING_STORAGE_MUTATION_OPERATION_STATE,
            "CORE_COMMITTED",
            "ASSETS_ENRICHING" -> return DownloadExecutionResult.AlreadyHandled
            "DEGRADED_COMPLETE" -> return DownloadExecutionResult.Retry
            null -> return DownloadExecutionResult.MissingOperation
        }
        val task = taskStore.findTask(songKey)
        if (
            expectedAttemptId != null &&
            task != null &&
            task.attemptId != expectedAttemptId
        ) {
            return DownloadExecutionResult.Retry
        }
        return when (task?.status) {
            DownloadStatus.CANCELLED -> DownloadExecutionResult.Cancelled
            DownloadStatus.FAILED,
            DownloadStatus.WAITING_NETWORK -> DownloadExecutionResult.Retry
            DownloadStatus.COMPLETED -> DownloadExecutionResult.Accepted
            DownloadStatus.QUEUED,
            DownloadStatus.DOWNLOADING -> DownloadExecutionResult.Retry
            null -> DownloadExecutionResult.Retry
        }
    }
}
