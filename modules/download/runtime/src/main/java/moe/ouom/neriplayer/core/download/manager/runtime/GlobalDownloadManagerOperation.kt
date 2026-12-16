package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.PreparedConfirmedDownload
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.artifact.ownedLeaseIdOrNull
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.retry.ARTIFACT_LEASE_CONTENDED_ERROR_CODE
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.policy.commit.requiresDownloadFinalizationRecovery
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.findQueuedOperationIdForSong
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey

private data class ConfirmedDownloadLease(
    val requiresFinalizationRecovery: Boolean,
    val acquiredLeaseId: String?
)

private fun resolveConfirmedDownloadLease(
    artifactClaim: ManagedDownloadArtifactClaim?,
    durableArtifactLeaseOwnerId: String?
): ConfirmedDownloadLease {
    val claimedArtifact = when (artifactClaim) {
        is ManagedDownloadArtifactClaim.AlreadyDownloaded -> artifactClaim.artifact
        is ManagedDownloadArtifactClaim.RepairRequired -> artifactClaim.artifact
        else -> null
    }
    val requiresFinalizationRecovery = claimedArtifact?.state
        ?.let(::requiresDownloadFinalizationRecovery) == true ||
        artifactClaim is ManagedDownloadArtifactClaim.RepairRequired &&
        claimedArtifact?.state == ManagedDownloadArtifactState.FINALIZED.name
    val acquiredLeaseId = artifactClaim.ownedLeaseIdOrNull()
        ?: claimedArtifact?.takeIf { artifact ->
                requiresFinalizationRecovery &&
                    artifact.leaseId == durableArtifactLeaseOwnerId
            }
            ?.leaseId
    return ConfirmedDownloadLease(requiresFinalizationRecovery, acquiredLeaseId)
}

private data class ConfirmedArtifactPreparation(
    val claim: ManagedDownloadArtifactClaim?,
    val request: DownloadExecutionRequest?,
    val leaseOwnerId: String?
)

internal class DownloadOperationPreparation(
    private val admission: DownloadAdmission,
    private val batchRequests: DownloadBatchRequests,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val scheduling: DownloadScheduling,
    private val taskStore: DownloadTaskStore,
    private val downloadTransferAdmission: DownloadTransferAdmission,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun prepareConfirmedDownload(
        context: Context,
        song: SongItem,
        requestGeneration: Long,
        preparedAttemptId: Long?,
        operationId: String?,
        artifactLeaseOwnerId: String?,
        admissionTicket: Long
    ): PreparedConfirmedDownload? {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        var prepared: PreparedConfirmedDownload? = null
        var unhandedLeaseId: String? = null
        var artifactLeaseContentionDeferred = false
        try {
            val admitted = admission.admitDownloadMutation(
                context = appContext,
                admissionTicket = admissionTicket,
                stableKey = songKey,
                operationId = operationId
            ) admission@{
                if (!canClaimConfirmedDownload(appContext, songKey, requestGeneration, preparedAttemptId, operationId)) {
                    return@admission
                }

                val preparation = claimConfirmedDownloadArtifact(
                    appContext, song, songKey, operationId, artifactLeaseOwnerId
                )
                val artifactClaim = preparation.claim
                val persistedOperationRequest = preparation.request
                val lease = resolveConfirmedDownloadLease(artifactClaim, preparation.leaseOwnerId)
                val requiresFinalizationRecovery = lease.requiresFinalizationRecovery
                val acquiredLeaseId = lease.acquiredLeaseId
                if (artifactClaim is ManagedDownloadArtifactClaim.Acquired ||
                    requiresFinalizationRecovery
                ) {
                    unhandedLeaseId = acquiredLeaseId
                }
                acquiredLeaseId?.let { leaseId ->
                    executionState.bindArtifactLease(songKey, leaseId)
                }

                when (artifactClaim) {
                    is ManagedDownloadArtifactClaim.AlreadyDownloaded -> {
                        if (!requiresFinalizationRecovery) {
                            settleAlreadyClaimedDownload(
                                appContext, song, songKey, operationId, preparedAttemptId,
                                persistedOperationRequest, requestGeneration
                            )
                            return@admission
                        }
                    }

                    is ManagedDownloadArtifactClaim.InFlight -> {
                        artifactLeaseContentionDeferred = deferContendedDownloadLease(
                            appContext, song, songKey, operationId, preparedAttemptId
                        )
                        NPLogger.d(
                            TAG,
                            "下载 artifact lease 暂由其它活动 owner 持有，保留立即补位: " +
                                "song=${song.name}, songKey=$songKey, " +
                                "operationId=$operationId, persisted=$artifactLeaseContentionDeferred"
                        )
                        return@admission
                    }

                    is ManagedDownloadArtifactClaim.Acquired,
                    is ManagedDownloadArtifactClaim.RepairRequired,
                    null -> Unit
                }

                val attemptId = preparedAttemptId ?: taskStore.prepareDownloadTask(song) ?: run {
                    if (artifactClaim is ManagedDownloadArtifactClaim.Acquired) {
                        releaseConfirmedLeaseForActiveTask(appContext, song, songKey, artifactClaim)
                        unhandedLeaseId = null
                    }
                    return@admission
                }
                if (
                    operationId != null &&
                        !DownloadExecutionRoomStore.isExecutionOwned(
                            context = appContext,
                            operationId = operationId,
                            stableKey = songKey
                        )
                ) {
                    acquiredLeaseId?.let { leaseId ->
                        catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                            context = appContext,
                            song = song,
                            operationId = operationId,
                            expectedLeaseId = leaseId
                        )
                    }
                    unhandedLeaseId = null
                    return@admission
                }
                prepared = PreparedConfirmedDownload(
                    artifactClaim = artifactClaim,
                    requiresFinalizationRecovery = requiresFinalizationRecovery,
                    acquiredLeaseId = acquiredLeaseId,
                    attemptId = attemptId,
                    userInitiated = persistedOperationRequest?.userInitiated == true,
                    isBatchOperation = persistedOperationRequest?.batchId != null,
                    requiresFreshTransfer = persistedOperationRequest?.requiresFreshTransfer == true
                )
            }
            if (admitted && prepared != null) {
                unhandedLeaseId = null
            }
            if (admitted && artifactLeaseContentionDeferred) {
                scheduling.wakeDownloadExecutionPump(
                    context = appContext,
                    reason = "artifact_lease_contended"
                )
            }
            return prepared.takeIf { admitted }
        } finally {
            unhandedLeaseId?.let { leaseId ->
                withContext(NonCancellable) {
                    releaseUnhandedConfirmedDownloadLease(appContext, song, operationId, leaseId)
                }
            }
        }
    }

    private suspend fun canClaimConfirmedDownload(
        appContext: Context,
        songKey: String,
        requestGeneration: Long,
        preparedAttemptId: Long?,
        operationId: String?
    ): Boolean {
        return requestGenerationTracker.isCurrent(songKey, requestGeneration) &&
            (preparedAttemptId == null || taskStore.isDownloadAttemptCurrent(songKey, preparedAttemptId)) &&
            (operationId == null || DownloadExecutionRoomStore.isExecutionOwned(
                context = appContext,
                operationId = operationId,
                stableKey = songKey
            ))
    }

    private suspend fun releaseConfirmedLeaseForActiveTask(
        appContext: Context,
        song: SongItem,
        songKey: String,
        artifactClaim: ManagedDownloadArtifactClaim.Acquired
    ) {
        catalogArtifacts.markDownloadArtifactRetryable(
            context = appContext,
            song = song,
            leaseId = artifactClaim.artifact.leaseId,
            errorCode = "TASK_ALREADY_ACTIVE"
        )
        artifactClaim.artifact.leaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
    }

    private suspend fun claimConfirmedDownloadArtifact(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        artifactLeaseOwnerId: String?
    ): ConfirmedArtifactPreparation {
        var persistedOperationRequest = operationId?.let { id ->
            DownloadExecutionRoomStore.read(appContext, id)
                ?.takeIf { request -> request.song.stableKey() == songKey }
        }
        val durableArtifactLeaseOwnerId = artifactLeaseOwnerId
            ?: persistedOperationRequest?.artifactLeaseId
            ?: findQueuedOperationIdForSong(appContext, songKey)
                ?.let { id ->
                    DownloadExecutionRoomStore.read(appContext, id)?.artifactLeaseId
                }
        var artifactClaim = try {
            managedDownloadArtifactCoordinator.claim(
                context = appContext,
                song = song,
                reconcileStorage = false,
                leaseOwnerId = durableArtifactLeaseOwnerId,
                allowFreshTransferReclaim = persistedOperationRequest?.userInitiated == true
            )
        } catch (cancellation: CancellationException) {
            durableArtifactLeaseOwnerId?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactClaim(appContext, song, leaseId)
            }
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "下载 artifact claim 失败，继续现有恢复路径: ${error.message}", error)
            null
        }
        // 用户点击可能与已经启动的 OS 宿主并发。宿主在第一次 claim
        // 后才读到新的 userInitiated 时，必须重新取得一次 claim，
        // 否则旧的 post-core 引用会继续把执行导向“只收尾不传输”。
        val latestPromotedRequest = operationId?.let { id ->
            DownloadExecutionRoomStore.read(appContext, id)
                ?.takeIf { request -> request.song.stableKey() == songKey }
        }
        if (
            latestPromotedRequest?.userInitiated == true &&
                persistedOperationRequest?.userInitiated != true &&
                artifactClaim !is ManagedDownloadArtifactClaim.Acquired
        ) {
            val refreshedClaim = try {
                managedDownloadArtifactCoordinator.claim(
                    context = appContext,
                    song = song,
                    reconcileStorage = false,
                    leaseOwnerId = latestPromotedRequest.artifactLeaseId,
                    allowFreshTransferReclaim = true
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.w(
                    TAG,
                    "用户重试意图已持久化，但 artifact claim 重试失败: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "error=${error.message}",
                    error
                )
                null
            }
            if (refreshedClaim != null) {
                artifactClaim = refreshedClaim
                persistedOperationRequest = latestPromotedRequest
                NPLogger.d(
                    TAG,
                    "检测到并发提升的用户重试意图，已刷新 artifact claim: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "claim=${refreshedClaim.javaClass.simpleName}"
                )
            }
        } else if (latestPromotedRequest?.userInitiated == true) {
            // 即使第一次读取已经看到了 true，也要把最新的 payload 传到
            // prepared 结果，避免 attempt/lease 仍使用旧快照
            persistedOperationRequest = latestPromotedRequest
        }
        artifactClaim = downloadTransferAdmission.reclaimOrphanedTransferLeaseIfSafe(
            context = appContext,
            song = song,
            operationId = operationId,
            leaseOwnerId = persistedOperationRequest?.artifactLeaseId
                ?: durableArtifactLeaseOwnerId,
            artifactClaim = artifactClaim,
            userInitiated = persistedOperationRequest?.userInitiated == true
        ) ?: artifactClaim
        return ConfirmedArtifactPreparation(artifactClaim, persistedOperationRequest, durableArtifactLeaseOwnerId)
    }

    private suspend fun settleAlreadyClaimedDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        preparedAttemptId: Long?,
        persistedOperationRequest: DownloadExecutionRequest?,
        requestGeneration: Long
    ) {
        val durableSettled = settleAlreadyDownloadedOperation(
            context = appContext,
            song = song,
            operationId = operationId,
            expectedAttemptId = persistedOperationRequest?.attemptId
                ?: preparedAttemptId,
            reason = "DOWNLOAD_ALREADY_PRESENT"
        )
        if (operationId != null && !durableSettled) {
            NPLogger.w(
                TAG,
                "已下载 operation 尚未完成 CAS，保留任务等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey,
            DownloadStatus.COMPLETED,
            expectedAttemptId = preparedAttemptId,
            operationId = operationId
        )
        batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
            appContext,
            setOf(songKey),
            requestGeneration
        )
        NPLogger.d(
            TAG,
            "跳过已完成下载 artifact: song=${song.name}, songKey=$songKey"
        )
    }

    private suspend fun deferContendedDownloadLease(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        preparedAttemptId: Long?
    ): Boolean {
        val task = taskStore.findTask(songKey)
        val contentionPersisted = operationId?.let { id ->
            DownloadExecutionRoomStore.updateState(
                context = appContext,
                operationId = id,
                state = "RETRYABLE",
                errorCode = ARTIFACT_LEASE_CONTENDED_ERROR_CODE
            )
        } == true
        if (contentionPersisted) {
            downloadTaskPresentationUpdates.updateTaskStatusImpl(
                songKey = songKey,
                status = DownloadStatus.QUEUED,
                expectedAttemptId = task?.attemptId ?: preparedAttemptId,
                settleBatchPresentation = false,
                operationId = operationId
            )
            downloadTaskPresentationUpdates.publishDownloadStage(
                song = song,
                stage = DownloadStage.WAITING_HOST,
                operationId = operationId,
                attemptId = task?.attemptId ?: preparedAttemptId,
                bytesRead = task?.progress?.bytesRead ?: 0L,
                totalBytes = task?.progress?.totalBytes ?: 0L
            )
        }
        return contentionPersisted
    }

    private suspend fun releaseUnhandedConfirmedDownloadLease(
        appContext: Context,
        song: SongItem,
        operationId: String?,
        leaseId: String
    ) {
        runCatching {
            if (operationId != null) {
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedLeaseId = leaseId
                )
            } else {
                catalogArtifacts.releaseDownloadArtifactClaim(
                    context = appContext,
                    song = song,
                    expectedLeaseId = leaseId
                )
            }
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "下载准备异常时 artifact lease 未收敛，保留恢复凭据: " +
                    "song=${song.name}, error=${error.message}",
                error
            )
        }
    }
}
