package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.PreparedBatchArtifact
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferAdmissionPort
import moe.ouom.neriplayer.core.download.manager.runtime.resolveStoredAudio
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.commit.requiresDownloadFinalizationRecovery
import moe.ouom.neriplayer.core.download.presentation.BatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.QueuedDownloadRequest
import moe.ouom.neriplayer.core.download.presentation.resolveBatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.selectBatchArtifactLeaseForCancellation
import moe.ouom.neriplayer.core.download.presentation.shouldPreserveBatchPreparationForHandedOffOperation
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal fun batchArtifactLeaseId(
    session: BatchDownloadSession,
    songKey: String
): String? {
    return (session.artifactClaims[songKey] as? ManagedDownloadArtifactClaim.Acquired)
        ?.artifact?.leaseId
}

internal class DownloadBatchRecovery(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchRequests: DownloadBatchRequests,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val downloadTransferAdmissionPort: DownloadTransferAdmissionPort,
    private val downloadExistingAudio: DownloadExistingAudio,
    private val downloadOptimisticCatalogEntry: DownloadOptimisticCatalogEntry,
    private val downloadBatchHostScheduling: DownloadBatchHostScheduling,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun claimAndPrepareBatchArtifact(
        session: BatchDownloadSession,
        song: SongItem
    ): PreparedBatchArtifact {
        val songKey = song.stableKey()
        val operationId = session.operationIdsBySongKey[songKey]
            ?: throw IllegalStateException("batch item has no durable operation")
        val operationRequest = session.operationRequestsBySongKey[songKey]
            ?.takeIf { request -> request.song.stableKey() == songKey }
            ?: DownloadExecutionRoomStore.read(
                context = session.context,
                operationId = operationId
            )?.takeIf { request -> request.song.stableKey() == songKey }
            ?: throw IllegalStateException("batch item has no readable durable operation")
        val artifactLeaseId = session.artifactLeaseIdsBySongKey[songKey]
            ?: operationRequest.artifactLeaseId
        val attemptId = session.preparedAttemptIds[songKey]
        val preClaimRequestGenerationCurrent = requestGenerationTracker.isCurrent(
            songKey,
            session.requestGeneration
        )
        val preClaimOperationState = DownloadExecutionRoomStore.state(
            context = session.context,
            operationId = operationId
        )
        if (
            !requiresDownloadFinalizationRecovery(preClaimOperationState) &&
                shouldPreserveBatchPreparationForHandedOffOperation(
                    operationState = preClaimOperationState,
                    requestMatchesSong = true,
                    attemptId = attemptId,
                    requestGenerationCurrent = preClaimRequestGenerationCurrent,
                    isExecuting = DownloadExecutionHosts.default.isExecuting(operationId)
                )
        ) {
            session.handedOffSongKeys += songKey
            session.scheduledSongKeys += songKey
            NPLogger.d(
                TAG,
                "批量下载准备发现 operation 已由 OS 宿主接管，保留现有 attempt: " +
                    "song=${song.name}, operationId=$operationId, state=$preClaimOperationState"
            )
            return PreparedBatchArtifact(
                operationId = operationId,
                artifactClaim = null,
                requiresFinalizationRecovery = false,
                acquiredLeaseId = null,
                attemptId = null
            )
        }
        val artifactClaim = claimBatchArtifactWithLatestRequest(session, song, songKey, operationId, operationRequest)
        return settlePreparedBatchArtifactClaim(session, song, songKey, operationId, attemptId, artifactLeaseId, artifactClaim)
    }

    private suspend fun claimBatchArtifactWithLatestRequest(
        session: BatchDownloadSession,
        song: SongItem,
        songKey: String,
        operationId: String,
        initialRequest: DownloadExecutionRequest
    ): ManagedDownloadArtifactClaim? {
        var operationRequest = initialRequest
        var artifactClaim = session.artifactClaims[songKey]
            ?.takeUnless { claim -> claim is ManagedDownloadArtifactClaim.InFlight }
        if (artifactClaim == null) {
            artifactClaim = try {
                managedDownloadArtifactCoordinator.claim(
                    context = session.context,
                    song = song,
                    reconcileStorage = false,
                    leaseOwnerId = operationRequest.artifactLeaseId,
                    allowFreshTransferReclaim = operationRequest.userInitiated
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.w(
                    TAG,
                    "批量下载 artifact claim 失败，继续现有恢复路径: ${error.message}",
                    error
                )
                null
            }
        }
        // 批量准备与用户重试可能并发。若第一次 claim 使用了旧的
        // userInitiated=false 快照，立即重读并刷新一次，避免 RUNNING/post-core
        // operation 被误判为仅收尾任务。
        val latestPromotedRequest = DownloadExecutionRoomStore.read(
            context = session.context,
            operationId = operationId
        )?.takeIf { request -> request.song.stableKey() == songKey }
        if (
            latestPromotedRequest?.userInitiated == true &&
                operationRequest.userInitiated != true &&
                artifactClaim !is ManagedDownloadArtifactClaim.Acquired
        ) {
            val refreshedClaim = try {
                managedDownloadArtifactCoordinator.claim(
                    context = session.context,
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
                    "批量用户重试意图已持久化，但 artifact claim 重试失败: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "error=${error.message}",
                    error
                )
                null
            }
            if (refreshedClaim != null) {
                artifactClaim = refreshedClaim
                operationRequest = latestPromotedRequest
                NPLogger.d(
                    TAG,
                    "批量准备检测到并发提升的用户重试意图，已刷新 artifact claim: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "claim=${refreshedClaim.javaClass.simpleName}"
                )
            }
        } else if (latestPromotedRequest?.userInitiated == true) {
            operationRequest = latestPromotedRequest
        }
        artifactClaim = downloadTransferAdmissionPort.reclaimOrphanedTransferLeaseIfSafe(
            context = session.context,
            song = song,
            operationId = operationId,
            leaseOwnerId = operationRequest.artifactLeaseId,
            artifactClaim = artifactClaim,
            userInitiated = operationRequest.userInitiated
        ) ?: artifactClaim
        if (artifactClaim is ManagedDownloadArtifactClaim.InFlight) {
            // InFlight 只代表这一刻的 owner，不能缓存到整个批次准备周期
            session.artifactClaims.remove(songKey)
        } else {
            session.artifactClaims[songKey] = artifactClaim
        }
        return artifactClaim
    }

    private suspend fun settlePreparedBatchArtifactClaim(
        session: BatchDownloadSession,
        song: SongItem,
        songKey: String,
        operationId: String,
        attemptId: Long?,
        artifactLeaseId: String,
        artifactClaim: ManagedDownloadArtifactClaim?
    ): PreparedBatchArtifact {
        val claimedArtifact = when (artifactClaim) {
            is ManagedDownloadArtifactClaim.AlreadyDownloaded -> artifactClaim.artifact
            is ManagedDownloadArtifactClaim.RepairRequired -> artifactClaim.artifact
            else -> null
        }
        val requiresFinalizationRecovery = claimedArtifact
            ?.state
            ?.let(::requiresDownloadFinalizationRecovery) == true
        // 只有确认存在可收尾的 post-core 凭据时，才允许没有新 attempt 的恢复分支继续
        val canFinalizePreparedArtifact = requiresFinalizationRecovery
        if (artifactClaim is ManagedDownloadArtifactClaim.Acquired) {
            artifactClaim.artifact.leaseId?.let { leaseId ->
                executionState.bindArtifactLease(songKey, leaseId)
            }
        }
        val acquiredLeaseId = (artifactClaim as? ManagedDownloadArtifactClaim.Acquired)
            ?.artifact?.leaseId ?: claimedArtifact
            ?.takeIf { artifact ->
                requiresFinalizationRecovery && artifact.leaseId == artifactLeaseId
            }
            ?.leaseId
        val requiresTask = artifactClaim !is ManagedDownloadArtifactClaim.AlreadyDownloaded ||
            requiresFinalizationRecovery
        val requestGenerationCurrent = requestGenerationTracker.isCurrent(
            songKey,
            session.requestGeneration
        )
        val operationState = DownloadExecutionRoomStore.state(
            context = session.context,
            operationId = operationId
        )
        val operationScheduleAction = resolveBatchOperationScheduleAction(
            operationState = operationState,
            requestMatchesSong = true,
            isExecuting = DownloadExecutionHosts.default.isExecuting(operationId)
        )
        if (
            requiresTask &&
                shouldPreserveBatchPreparationForHandedOffOperation(
                    operationState = operationState,
                    requestMatchesSong = true,
                    attemptId = attemptId,
                    requestGenerationCurrent = requestGenerationCurrent,
                    isExecuting = DownloadExecutionHosts.default.isExecuting(operationId)
                ) &&
            !canFinalizePreparedArtifact
        ) {
            // operation 在 artifact claim 期间进入 RUNNING/COMMITTING 等状态时，
            // 批量准备不再释放同一 execution owner 的 lease，也不能移除它的 task
            session.handedOffSongKeys += songKey
            session.scheduledSongKeys += songKey
            session.artifactClaims.remove(songKey)
            NPLogger.d(
                TAG,
                "批量下载准备期间 operation 已由 OS 宿主接管，保留现有 attempt: " +
                    "song=${song.name}, operationId=$operationId, state=$operationState"
            )
            return PreparedBatchArtifact(
                operationId = operationId,
                artifactClaim = null,
                requiresFinalizationRecovery = false,
                acquiredLeaseId = null,
                attemptId = null
            )
        }
        if (
            requiresTask &&
                (
                    attemptId == null && !canFinalizePreparedArtifact ||
                        !requestGenerationCurrent ||
                    operationScheduleAction != BatchOperationScheduleAction.SCHEDULE &&
                            !canFinalizePreparedArtifact
                )
        ) {
            acquiredLeaseId?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = session.context,
                    song = song,
                    operationId = operationId,
                    expectedLeaseId = leaseId
                )
            }
            session.artifactClaims.remove(songKey)
            attemptId?.let { preparedAttemptId ->
                session.settledAttemptIds[songKey] = preparedAttemptId
            }
            NPLogger.d(
                TAG,
                "跳过已过期批量任务: song=${song.name}, " +
                    "generation=${session.requestGeneration}, state=$operationState, " +
                    "action=$operationScheduleAction"
            )
            return PreparedBatchArtifact(
                operationId = operationId,
                artifactClaim = null,
                requiresFinalizationRecovery = false,
                acquiredLeaseId = null,
                attemptId = null
            )
        }
        return PreparedBatchArtifact(
            operationId = operationId,
            artifactClaim = artifactClaim,
            requiresFinalizationRecovery = requiresFinalizationRecovery,
            acquiredLeaseId = acquiredLeaseId,
            attemptId = attemptId
        )
    }

    internal suspend fun settleFastCachedBatchDownload(
        session: BatchDownloadSession,
        song: SongItem,
        attemptId: Long,
        acquiredLeaseId: String?,
        downloadedSong: DownloadedSong
    ): Boolean {
        val songKey = song.stableKey()
        val operationId = session.operationIdsBySongKey[songKey] ?: run {
            NPLogger.w(TAG, "批量缓存命中但缺少 operation 身份: song=${song.name}")
            return false
        }
        // 快索引的引用已经通过 Present 校验，但冷启动时 SongItem 可能没有本地路径。
        // 优先使用 catalog 的 filePath/mediaUri，避免尾项永远落回 Retry。
        val storedAudio = downloadRuntime.resolveStoredAudio(session.context, song)
            ?: resolveStoredAudio(session.context, downloadedSong.filePath)
            ?: resolveStoredAudio(session.context, downloadedSong.mediaUri)
            ?: run {
                session.enqueue(
                    song = song,
                    attemptId = attemptId,
                    operationId = operationId
                )
                NPLogger.w(
                    TAG,
                    "批量缓存命中但无法定位正式音频，保留 operation 等待重试: " +
                        "song=${song.name}, operationId=$operationId"
                )
                return false
            }
        if (!catalogArtifacts.markDownloadArtifactFinalized(
                context = session.context,
                song = song,
                storedAudio = storedAudio,
                leaseId = acquiredLeaseId
            )
        ) {
            session.enqueue(
                song = song,
                attemptId = attemptId,
                operationId = operationId
            )
            NPLogger.w(
                TAG,
                "批量缓存命中但 artifact 未完成收尾，保留 operation 等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return false
        }
        val durableSettled = settleAlreadyDownloadedOperation(
            context = session.context,
            song = song,
            operationId = operationId,
            expectedAttemptId = attemptId,
            reason = "BATCH_CACHE_HIT"
        )
        if (!durableSettled) {
            session.enqueue(
                song = song,
                attemptId = attemptId,
                operationId = operationId
            )
            return false
        }
        acquiredLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        val repairedSong = downloadExistingAudio.repairDownloadedCoverIfMissing(
            context = session.context,
            song = song,
            downloadedSong = downloadedSong
        )
        session.settledSongKeys += songKey
        session.settledAttemptIds[songKey] = attemptId
        batchPresentation.markBatchDownloadPresentationTerminal(
            songKey = songKey,
            attemptId = attemptId,
            terminalState = BatchDownloadTerminalState.COMPLETED,
            operationId = session.operationIdsBySongKey[songKey]
        )
        if (repairedSong != downloadedSong) {
            session.optimisticDownloadedSongs += repairedSong
        }
        NPLogger.d(
            TAG,
            "批量下载命中下载目录缓存并直接完成: song=${song.name}, songKey=$songKey"
        )
        return true
    }

    internal suspend fun settleExistingBatchDownload(
        session: BatchDownloadSession,
        song: SongItem,
        attemptId: Long,
        acquiredLeaseId: String?,
        storedAudio: StoredEntry
    ): Boolean {
        val songKey = song.stableKey()
        val operationId = session.operationIdsBySongKey[songKey] ?: run {
            NPLogger.w(TAG, "批量已有音频命中但缺少 operation 身份: song=${song.name}")
            return false
        }
        if (!catalogArtifacts.markDownloadArtifactFinalized(
                context = session.context,
                song = song,
                storedAudio = storedAudio,
                leaseId = acquiredLeaseId
            )
        ) {
            session.enqueue(
                song = song,
                attemptId = attemptId,
                operationId = operationId
            )
            NPLogger.w(
                TAG,
                "批量已有音频命中但 artifact 未完成收尾，保留 operation 等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return false
        }
        val durableSettled = settleAlreadyDownloadedOperation(
            context = session.context,
            song = song,
            operationId = operationId,
            expectedAttemptId = attemptId,
            reason = "BATCH_EXISTING_AUDIO"
        )
        if (!durableSettled) {
            session.enqueue(
                song = song,
                attemptId = attemptId,
                operationId = operationId
            )
            return false
        }
        acquiredLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        session.settledSongKeys += songKey
        session.settledAttemptIds[songKey] = attemptId
        batchPresentation.markBatchDownloadPresentationTerminal(
            songKey = songKey,
            attemptId = attemptId,
            terminalState = BatchDownloadTerminalState.COMPLETED,
            operationId = session.operationIdsBySongKey[songKey]
        )
        session.optimisticDownloadedSongs += downloadExistingAudio.repairDownloadedCoverIfMissing(
            context = session.context,
            song = song,
            downloadedSong = downloadOptimisticCatalogEntry.buildOptimisticDownloadedSongImpl(
                song = song,
                storedAudio = storedAudio
            )
        )
        NPLogger.d(
            TAG,
            "批量下载命中已存在音频并直接完成: song=${song.name}, " +
                "songKey=$songKey, file=${storedAudio.name}"
        )
        return true
    }

    internal suspend fun handleBatchDownloadPreparationFailure(
        session: BatchDownloadSession,
        song: SongItem
    ) {
        val songKey = song.stableKey()
        val attemptId = session.preparedAttemptIds[songKey]
        val operationId = session.operationIdsBySongKey[songKey]
        if (attemptId != null && operationId != null) {
            downloadBatchHostScheduling.handleBatchDownloadScheduleFailure(
                context = session.context,
                request = QueuedDownloadRequest(
                    song = song,
                    attemptId = attemptId,
                    operationId = operationId
                ),
                errorCode = "BATCH_ITEM_PREPARE_FAILED",
                expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
            )
            return
        }
        batchArtifactLeaseId(session, songKey)?.let { leaseId ->
            catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
        }
    }

    internal suspend fun cancelPreparedBatchDownloadSession(session: BatchDownloadSession) {
        val admitted = withContext(NonCancellable) {
            admission.admitDownloadMutation(
                context = session.context,
                admissionTicket = session.admissionTicket
            ) {
                cancelPreparedBatchDownloadSessionAdmitted(session)
            }
        }
        if (!admitted) {
            NPLogger.d(TAG, "清空期间跳过过期批量取消收尾")
        }
    }

    internal suspend fun cancelPreparedBatchDownloadSessionAdmitted(
        session: BatchDownloadSession
    ) {
        val cancelledSongKeys = mutableSetOf<String>()
        session.requestedSongs.forEach { song ->
            val songKey = song.stableKey()
            if (!requestGenerationTracker.isCurrent(songKey, session.requestGeneration)) {
                return@forEach
            }
            selectBatchArtifactLeaseForCancellation(
                handedOff = songKey in session.handedOffSongKeys,
                capturedLeaseId = batchArtifactLeaseId(session, songKey)
            )?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
            }
            if (songKey in session.handedOffSongKeys) {
                return@forEach
            }
            if (audioOperations.isNetworkPolicyPaused(songKey)) {
                session.preparedAttemptIds[songKey]?.let { attemptId ->
                    downloadTaskPresentationUpdates.updateTaskStatusImpl(
                        songKey,
                        DownloadStatus.WAITING_NETWORK,
                        expectedAttemptId = attemptId
                    )
                }
                return@forEach
            }
            downloadCancellation.unmarkCancelled(songKey)
            session.preparedAttemptIds[songKey]?.let { attemptId ->
                batchPresentation.markBatchDownloadPresentationTerminal(
                    songKey = songKey,
                    attemptId = attemptId,
                    terminalState = BatchDownloadTerminalState.CANCELLED,
                    operationId = session.operationIdsBySongKey[songKey]
                )
                taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
            }
            cancelledSongKeys += songKey
        }
        batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
            context = session.context,
            songKeys = cancelledSongKeys,
            generation = session.requestGeneration
        )
    }

    internal suspend fun failPreparedBatchDownloadSession(
        session: BatchDownloadSession,
        error: Exception
    ) {
        val admitted = withContext(NonCancellable) {
            admission.admitDownloadMutation(
                context = session.context,
                admissionTicket = session.admissionTicket
            ) {
                NPLogger.e(TAG, "批量下载失败: ${error.message}", error)
                session.pendingSongs.forEach { request ->
                    val songKey = request.song.stableKey()
                    if (
                        songKey in session.handedOffSongKeys ||
                            !requestGenerationTracker.isCurrent(
                                songKey,
                                session.requestGeneration
                            )
                    ) {
                        return@forEach
                    }
                    downloadBatchHostScheduling.handleBatchDownloadScheduleFailure(
                        context = session.context,
                        request = request,
                        errorCode = "BATCH_DOWNLOAD_FAILED",
                        expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
                    )
                }
            }
        }
        if (!admitted) {
            NPLogger.d(TAG, "清空期间跳过过期批量失败收尾")
        }
    }
}
