package moe.ouom.neriplayer.core.download.manager.batch.recovery

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.batch.*
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.BatchOperationScheduleMetadata
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.policy.commit.requiresDownloadFinalizationRecovery
import moe.ouom.neriplayer.core.download.presentation.BatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.QueuedDownloadRequest
import moe.ouom.neriplayer.core.download.presentation.canScheduleRecoveredDownloadOperation
import moe.ouom.neriplayer.core.download.presentation.resolveBatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.resolveDownloadPreserveStaging
import moe.ouom.neriplayer.core.download.presentation.shouldRehandoffRecoveredDownloadOperation
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

private fun buildPreparedBatchExecutionRequest(
    session: BatchDownloadSession,
    song: SongItem,
    songKey: String,
    operationId: String,
    pendingAttemptIds: Map<String, Long>,
    scheduleMetadata: BatchOperationScheduleMetadata?
): DownloadExecutionRequest? =
    scheduleMetadata?.let { metadata ->
        val persistedRequest = session.operationRequestsBySongKey[songKey]
        val persistedBatchIdentity = persistedRequest?.let { request ->
            val batchId = request.batchId
            val batchGeneration = request.batchGeneration
            if (batchId != null && batchGeneration != null) {
                DownloadBatchIdentity(
                    batchId = batchId,
                    generation = batchGeneration
                )
            } else {
                null
            }
        }
        val batchIdentity = persistedBatchIdentity ?: session.durableBatchIdentity
        DownloadExecutionRequest(
            operationId = operationId,
            song = song,
            preserveStaging = resolveDownloadPreserveStaging(
                persistedPreserveStaging = metadata.preserveStaging,
                preserveRequested = !session.cleanupBeforeStart
            ),
            requiresWifiNetwork = metadata.requiresWifiNetwork,
            attemptId = pendingAttemptIds[songKey] ?: metadata.attemptId,
            artifactLeaseId = metadata.artifactLeaseId,
            userInitiated = session.userInitiated || metadata.userInitiated,
            downloadAudioQuality = metadata.downloadAudioQuality,
            batchId = batchIdentity?.batchId,
            batchGeneration = batchIdentity?.generation
        )
    }

internal class DownloadBatchHostScheduling(
    private val admission: DownloadAdmission,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val downloadCancellation: DownloadCancellationState,
    private val executionState: DownloadExecutionState,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun schedulePendingBatchDownloads(
        session: BatchDownloadSession,
        pendingAttemptIds: Map<String, Long>,
        requests: List<QueuedDownloadRequest> = session.pendingSongs
    ) {
        for (request in requests) {
            val admitted = schedulePendingBatchDownload(
                session = session,
                request = request,
                pendingAttemptIds = pendingAttemptIds
            )
            if (!admitted) {
                break
            }
            if (session.shouldYieldToSharedPump) {
                break
            }
        }
    }

    internal suspend fun schedulePendingBatchDownload(
        session: BatchDownloadSession,
        request: QueuedDownloadRequest,
        pendingAttemptIds: Map<String, Long>
    ): Boolean {
        val song = request.song
        val songKey = song.stableKey()
        if (!session.scheduledSongKeys.add(songKey)) {
            return true
        }
        try {
            val admitted = admission.admitDownloadMutation(
                context = session.context,
                admissionTicket = session.admissionTicket,
                stableKey = songKey,
                operationId = request.operationId
            ) scheduleAdmission@{
                val operationId = request.operationId
                val scheduleMetadata = session.scheduleMetadataBySongKey[songKey]
                if (!canSchedulePreparedBatchRequest(session, request, song, songKey, scheduleMetadata)) {
                    return@scheduleAdmission
                }
                val executionRequest = buildPreparedBatchExecutionRequest(
                    session, song, songKey, operationId, pendingAttemptIds, scheduleMetadata
                ) ?: run {
                    handleBatchDownloadScheduleFailure(
                        context = session.context,
                        request = request,
                        errorCode = "OPERATION_PAYLOAD_UNAVAILABLE",
                        expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
                    )
                    return@scheduleAdmission
                }
                handOffPreparedBatchRequest(session, request, song, songKey, executionRequest)
            }
            if (!admitted) {
                batchArtifactLeaseId(session, songKey)?.let { leaseId ->
                    catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                        context = session.context,
                        song = song,
                        operationId = request.operationId,
                        expectedLeaseId = leaseId
                    )
                }
                session.artifactClaims.remove(songKey)
                NPLogger.d(
                    TAG,
                    "跳过过期批量宿主调度: song=${song.name}, " +
                        "operationId=${request.operationId}"
                )
                return false
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            val latestState = runCatching {
                DownloadExecutionRoomStore.state(session.context, request.operationId)
            }.logFallback(TAG) { "批量调度前读取下载状态失败: operationId=${request.operationId}" }.getOrNull()
            val latestRequest = runCatching {
                DownloadExecutionRoomStore.read(session.context, request.operationId)
            }.logFallback(TAG) { "批量调度前读取下载请求失败: operationId=${request.operationId}" }.getOrNull()
            if (
                latestState in IN_FLIGHT_OPERATION_STATES &&
                    latestRequest?.song?.stableKey() == songKey
            ) {
                session.handedOffSongKeys += songKey
                NPLogger.d(
                    TAG,
                    "批量下载单项异常时 operation 已被接管: " +
                        "song=${song.name}, operationId=${request.operationId}"
                )
                return true
            }
            handleBatchDownloadScheduleFailure(
                context = session.context,
                request = request,
                errorCode = "BATCH_ITEM_SCHEDULE_FAILED",
                expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
            )
            NPLogger.e(
                TAG,
                "批量下载单项调度失败: song=${song.name}, error=${error.message}",
                error
            )
        }
        return true
    }

    private suspend fun canSchedulePreparedBatchRequest(
        session: BatchDownloadSession,
        request: QueuedDownloadRequest,
        song: SongItem,
        songKey: String,
        scheduleMetadata: BatchOperationScheduleMetadata?
    ): Boolean {
        val operationId = request.operationId
        val operationState = DownloadExecutionRoomStore.state(
            context = session.context,
            operationId = operationId
        )
        return when (resolveBatchOperationScheduleAction(
            operationState = operationState,
            requestMatchesSong = scheduleMetadata?.operationId == operationId,
            isExecuting = DownloadExecutionHosts.default.isExecuting(operationId)
        )) {
            BatchOperationScheduleAction.HANDED_OFF -> {
                session.handedOffSongKeys += songKey
                NPLogger.d(
                    TAG,
                    "批量下载 operation 已由 OS 宿主接管: " +
                        "song=${song.name}, operationId=$operationId, state=$operationState"
                )
                false
            }

            BatchOperationScheduleAction.INVALID -> {
                handleBatchDownloadScheduleFailure(
                    context = session.context,
                    request = request,
                    errorCode = "OPERATION_NOT_SCHEDULABLE",
                    expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
                )
                NPLogger.w(
                    TAG,
                    "批量下载 operation 在调度前失效: " +
                        "song=${song.name}, operationId=$operationId"
                )
                false
            }

            BatchOperationScheduleAction.RELEASE -> {
                batchArtifactLeaseId(session, songKey)?.let { leaseId ->
                    catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
                }
                NPLogger.d(
                    TAG,
                    "批量下载 operation 已取消或停止，释放 artifact 租约: " +
                        "song=${song.name}, operationId=$operationId, state=$operationState"
                )
                false
            }

            BatchOperationScheduleAction.SETTLED -> {
                batchArtifactLeaseId(session, songKey)?.let { leaseId ->
                    executionState.releaseArtifactLease(songKey, leaseId)
                }
                NPLogger.d(
                    TAG,
                    "批量下载 operation 状态已收敛，跳过重复调度: " +
                        "song=${song.name}, operationId=$operationId, state=$operationState"
                )
                false
            }

            BatchOperationScheduleAction.SCHEDULE -> true
        }
    }

    private suspend fun handOffPreparedBatchRequest(
        session: BatchDownloadSession,
        request: QueuedDownloadRequest,
        song: SongItem,
        songKey: String,
        executionRequest: DownloadExecutionRequest
    ) {
        val operationId = request.operationId
        downloadTaskPresentationUpdates.publishDownloadStage(
            song = song,
            stage = DownloadStage.WAITING_HOST,
            operationId = operationId,
            attemptId = executionRequest.attemptId
        )
        val schedule = DownloadExecutionHosts.default.schedule(
            context = session.context,
            request = executionRequest
        )
        if (schedule is DownloadExecutionSchedule.Deferred) {
            session.shouldYieldToSharedPump = true
            val pumpScheduled = ForegroundDownloadWorker.schedulePump(session.context)
            if (!pumpScheduled) {
                NPLogger.w(
                    TAG,
                    "批量下载宿主槽位已满且共享泵调度失败，保留持久队列: " +
                        "song=${song.name}, operationId=$operationId"
                )
            }
            session.handedOffSongKeys += songKey
            NPLogger.d(
                TAG,
                "批量下载已登记等待全局宿主槽位: " +
                    "song=${song.name}, operationId=$operationId"
            )
        } else if (schedule is DownloadExecutionSchedule.Rejected) {
            val wasHandedOff = handleBatchDownloadScheduleFailure(
                context = session.context,
                request = request,
                errorCode = "OS_HOST_REJECTED",
                expectedArtifactLeaseId = batchArtifactLeaseId(session, songKey)
            )
            if (wasHandedOff) {
                session.handedOffSongKeys += songKey
                NPLogger.d(
                    TAG,
                    "批量下载调度竞态中 operation 已被接管: " +
                        "song=${song.name}, operationId=$operationId"
                )
            } else {
                NPLogger.w(
                    TAG,
                    "批量下载宿主调度失败: " +
                        "song=${song.name}, reason=${schedule.reason}"
                )
            }
        } else {
            session.handedOffSongKeys += songKey
            NPLogger.d(
                TAG,
                "批量下载已交给 OS 宿主: song=${song.name}, operationId=$operationId"
            )
        }
    }

    internal fun recoverInFlightDownloadOperations(
        context: Context,
        requests: Collection<DownloadExecutionRequest>,
        admissionTicket: Long
    ) {
        val distinctRequests = requests.distinctBy(DownloadExecutionRequest::operationId)
        if (distinctRequests.isEmpty()) return
        val appContext = context.applicationContext
        val recoveryJob = scope.launch {
            var postCoreWorkerHandoffAttempted = false
            for (candidate in distinctRequests) {
                var schedule: DownloadExecutionSchedule? = null
                var handedOffPostCore = false
                val admitted = try {
                    admission.admitDownloadMutation(
                        context = appContext,
                        admissionTicket = admissionTicket,
                        stableKey = candidate.song.stableKey(),
                        operationId = candidate.operationId
                    ) recoveryAdmission@{
                        val latest = DownloadExecutionRoomStore.read(
                            context = appContext,
                            operationId = candidate.operationId
                        ) ?: return@recoveryAdmission
                        val state = DownloadExecutionRoomStore.state(
                            context = appContext,
                            operationId = candidate.operationId
                        )
                        val requestMatchesSong =
                            latest.song.stableKey() == candidate.song.stableKey()
                        val userStopped = requestMatchesSong &&
                            canScheduleRecoveredDownloadOperation(state) &&
                            DownloadExecutionRoomStore.isStopped(
                                context = appContext,
                                operationId = candidate.operationId
                            )
                        if (
                            !shouldRehandoffRecoveredDownloadOperation(
                                operationState = state,
                                requestMatchesSong = requestMatchesSong,
                                isExecuting = DownloadExecutionHosts.default
                                    .isExecuting(candidate.operationId),
                                isStoppedByUser = userStopped
                            )
                        ) {
                            return@recoveryAdmission
                        }
                        if (requiresDownloadFinalizationRecovery(state)) {
                            if (!postCoreWorkerHandoffAttempted) {
                                postCoreWorkerHandoffAttempted = true
                                val postCoreWorkerScheduled =
                                    PostCoreDownloadRecoveryWorker.schedule(appContext)
                                NPLogger.d(
                                    TAG,
                                    "遗留 core operation 已统一交给共享收尾 Worker: " +
                                        "scheduled=$postCoreWorkerScheduled"
                                )
                            }
                            handedOffPostCore = true
                            return@recoveryAdmission
                        }
                        schedule = DownloadExecutionHosts.default.schedule(
                            context = appContext,
                            request = latest
                        )
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    NPLogger.w(
                        TAG,
                        "读取遗留下载 operation 失败，保留状态等待下次恢复: " +
                            "song=${candidate.song.name}, operationId=${candidate.operationId}, " +
                            "error=${error.message}",
                        error
                    )
                    continue
                }
                if (!admitted) {
                    NPLogger.d(
                        TAG,
                        "清空任务已使遗留 operation 恢复请求过期: " +
                            "operationId=${candidate.operationId}"
                    )
                    return@launch
                }
                if (handedOffPostCore) {
                    continue
                }
                when (val result = schedule) {
                    is DownloadExecutionSchedule.Scheduled -> {
                        NPLogger.d(
                            TAG,
                            "已重新交给 OS 宿主的遗留下载 operation: " +
                                "song=${candidate.song.name}, " +
                                "operationId=${candidate.operationId}, backend=${result.backend}"
                        )
                    }

                    is DownloadExecutionSchedule.Rejected -> {
                        NPLogger.w(
                            TAG,
                            "遗留下载 operation 恢复调度被拒绝，保留状态等待下次恢复: " +
                                "song=${candidate.song.name}, " +
                                "operationId=${candidate.operationId}, reason=${result.reason}"
                        )
                    }

                    is DownloadExecutionSchedule.Deferred -> {
                        NPLogger.d(
                            TAG,
                            "遗留下载已登记等待全局宿主槽位: " +
                                "song=${candidate.song.name}, " +
                                "operationId=${candidate.operationId}"
                        )
                    }

                    null -> Unit
                }
            }
        }
        registerActiveBatchDownloadJob(recoveryJob)
    }

    internal fun registerActiveBatchDownloadJob(job: Job) {
        taskStore.setActiveBatchDownloadJobCount(batchPresentations.registerActiveJob(job))
        job.invokeOnCompletion {
            taskStore.setActiveBatchDownloadJobCount(batchPresentations.unregisterActiveJob(job))
        }
    }

    internal suspend fun handleBatchDownloadScheduleFailure(
        context: Context,
        request: QueuedDownloadRequest,
        errorCode: String,
        expectedArtifactLeaseId: String?
    ): Boolean {
        val songKey = request.song.stableKey()
        val retryMarked = runCatching {
            DownloadExecutionRoomStore.markScheduleRejectedRetryable(
                context = context,
                operationId = request.operationId,
                stableKey = songKey,
                errorCode = errorCode
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "写入批量 operation 重试状态失败: ${error.message}", error)
        }.getOrDefault(false)
        if (retryMarked) {
            // durable operation 已经成功回到 RETRYABLE，就不能把 UI/task terminal 同时标成 FAILED。
            // 立即唤醒共享泵，让批量成员继续保持 handed-off，避免形成“18/19 + 1 个残留任务”。
            val pumpScheduled = ForegroundDownloadWorker.schedule(
                context = context,
                operationId = request.operationId
            )
            if (pumpScheduled) {
                downloadTaskPresentationUpdates.updateTaskStatusImpl(
                    songKey,
                    DownloadStatus.QUEUED,
                    expectedAttemptId = request.attemptId
                )
                downloadTaskPresentationUpdates.publishDownloadStage(
                    song = request.song,
                    stage = DownloadStage.WAITING_HOST,
                    operationId = request.operationId,
                    attemptId = request.attemptId
                )
                return true
            }
        } else {
            val latestState = runCatching {
                DownloadExecutionRoomStore.state(context, request.operationId)
            }.logFallback(TAG) { "批量调度失败后读取下载状态失败: operationId=${request.operationId}" }.getOrNull()
            val latestRequest = runCatching {
                DownloadExecutionRoomStore.read(context, request.operationId)
            }.logFallback(TAG) { "批量调度失败后读取下载请求失败: operationId=${request.operationId}" }.getOrNull()
            if (
                latestState in IN_FLIGHT_OPERATION_STATES &&
                    latestRequest?.song?.stableKey() == songKey
            ) {
                return true
            }
        }
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey,
            DownloadStatus.FAILED,
            expectedAttemptId = request.attemptId,
            operationId = request.operationId
        )
        runCatching {
            expectedArtifactLeaseId?.let { leaseId ->
                executionState.releaseArtifactLease(songKey, leaseId)
            }
            catalogArtifacts.markDownloadArtifactRetryable(
                context = context,
                song = request.song,
                leaseId = expectedArtifactLeaseId,
                errorCode = errorCode
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "释放批量 artifact 租约失败: ${error.message}", error)
        }
        return false
    }

    internal suspend fun maybeRequestTrafficRiskDownloadConfirmation(
        context: Context,
        songs: List<SongItem>,
        isBatch: Boolean,
        skipTrafficRiskPrompt: Boolean,
        networkType: TrafficNetworkType? = context.currentDownloadNetworkTypeOrNull(),
        onStarted: () -> Unit = {},
        quality: DownloadAudioQualitySelection? = null
    ): Boolean {
        if (skipTrafficRiskPrompt) {
            return false
        }
        val distinctSongs = songs.distinctBy { it.stableKey() }
        if (distinctSongs.isEmpty()) {
            return false
        }
        if (networkType == TrafficNetworkType.WIFI) {
            return false
        }
        if (networkType == null) {
            NPLogger.d(TAG, "下载网络类型未知，暂不展示移动网络确认提示")
            return false
        }
        if (!DownloadHosts.environment.mobileDataHighRiskPromptEnabled()) {
            return false
        }

        networkPolicy.emitTrafficRiskRequest(
            songs = distinctSongs,
            networkType = networkType,
            isBatch = isBatch,
            onStarted = onStarted,
            quality = quality
        )
        return true
    }

    internal suspend fun resumeOwnedBatchDownloadRequests(
        context: Context,
        requests: List<DownloadExecutionRequest>,
        admissionTicket: Long,
        userInitiated: Boolean,
        requiresWifiNetwork: Boolean
    ) {
        if (requests.isEmpty()) return
        var inFlightRequests = emptyList<DownloadExecutionRequest>()
        val admitted = admission.admitDownloadMutationForStableKeys(
            context, admissionTicket, requests.map { it.song.stableKey() }
        ) { admittedKeys ->
            val currentRequests = requests.filter { request ->
                request.song.stableKey() in admittedKeys && admission.isDownloadAdmissionTicketCurrent(
                    context, admissionTicket, request.song.stableKey(), request.operationId
                ) && request.operationId !in downloadCancellation.operationIdsOrEmpty(request.song.stableKey())
            }
            val promoted = admission.promoteUserInitiatedInFlightRequests(
                context, currentRequests, userInitiated, requiresWifiNetwork
            )
            val operationIds = promoted.map(DownloadExecutionRequest::operationId)
            if (!ManagedDownloadDirectoryMutationFence.isActive(context)) {
                operationIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { ids ->
                    DownloadExecutionRoomStore.promoteWaitingStorageMutations(context, ids)
                }
            }
            val headers = DownloadExecutionRoomStore.readOperationHeaders(context, operationIds)
            if (headers.values.any { it.state in REUSABLE_OPERATION_STATES }) {
                scheduling.wakeDownloadExecutionPump(context, reason = "existing_batch_selected")
            }
            inFlightRequests = promoted.filter { request ->
                headers[request.operationId]?.state in IN_FLIGHT_OPERATION_STATES
            }
        }
        if (admitted) {
            recoverInFlightDownloadOperations(context, inFlightRequests, admissionTicket)
        }
    }
}
