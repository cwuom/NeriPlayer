package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.persistence.METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionHostExecution(
    private val operationStore: DownloadExecutionOperationStore,
    private val entryPoint: DownloadOperationEntryPoint,
    private val admission: DownloadExecutionAdmission,
    private val ownership: DownloadExecutionScheduleOwnership,
    private val transferOwnership: DownloadExecutionTransferOwnership,
    private val scheduling: DownloadExecutionHostScheduling,
    private val tickets: DownloadExecutionScheduleTickets,
    private val transfers: DownloadExecutionTransferSlots,
    private val audioNetworkRecovery: () -> DownloadNetworkRecoveryMonitor
) {
    suspend fun execute(
        context: Context,
        operationId: String
    ): DownloadExecutionResult = executeWithRecoveryObserver(context, operationId) {}

    suspend fun executeWithRecoveryObserver(
        context: Context,
        operationId: String,
        onRecoveryRequired: () -> Unit
    ): DownloadExecutionResult = withContext(Dispatchers.IO) {
        val normalizedId = normalizeDownloadOperationId(operationId)
            ?: return@withContext DownloadExecutionResult.MissingOperation
        val appContext = context.applicationContext
        val initialRequest = operationStore.readSuspending(appContext, normalizedId)
            ?: run {
                operationStore.updateStateSuspending(
                    context = appContext,
                    operationId = normalizedId,
                    state = "INVALID",
                    errorCode = "INVALID_OPERATION_PAYLOAD"
                )
                NPLogger.w(
                    "NERI-DownloadHost",
                    "下载 operation 读取失败: operationId=$normalizedId, reason=missing_or_unreadable"
                )
                scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
                return@withContext DownloadExecutionResult.MissingOperation
            }
        val operationTraceToken = DownloadOperationTrace.begin(
            operationId = normalizedId,
            attemptId = initialRequest.attemptId
        )
        if (
            PersistentDownloadClearFenceStore.isBlocked(
                context = appContext,
                stableKey = initialRequest.song.stableKey(),
                operationId = normalizedId
            )
        ) {
            try {
                operationStore.requestCancelSuspending(appContext, normalizedId)
            } catch (error: Throwable) {
                // 清空栅栏已经生效，取消标记失败时由下一轮恢复继续收敛
                logCancelMarkFailure(normalizedId, error)
            }
            scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
            return@withContext DownloadExecutionResult.Cancelled
        }
        val initialTicket = captureScheduleTicket(appContext, initialRequest)
            ?: run {
                scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
                return@withContext DownloadExecutionResult.Cancelled
            }
        val executionTicket = tickets.bindPersistedScheduleTicket(
            context = appContext,
            ticket = initialTicket,
            allowAttemptRebind = true
        ) ?: run {
            scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
            return@withContext DownloadExecutionResult.Retry
        }
        val execution = ExecutionClaim(executionTicket, operationTraceToken)
        checkExecutionBeforeAdmission(appContext, normalizedId, initialRequest, execution)
            ?.let { return@withContext it }
        claimExecutionAdmission(appContext, normalizedId, execution)?.let { return@withContext it }
        runClaimedExecution(context, appContext, normalizedId, initialRequest, execution, onRecoveryRequired)
    }.also { result ->
        NPLogger.d("NERI-DownloadHost", "下载执行结束: operationId=$operationId, result=$result")
    }

    private fun logCancelMarkFailure(operationId: String, error: Throwable) {
        if (error is CancellationException) return
        NPLogger.fallback("NERI-DownloadHost", "清空期间写入取消标记失败: operationId=$operationId", error)
    }

    private class ExecutionClaim(
        var ticket: ScheduleTicket,
        var traceToken: DownloadOperationTraceToken?,
        var reservationToken: Long? = null,
        var claimed: Boolean = false
    )

    private suspend fun checkExecutionBeforeAdmission(
        appContext: Context,
        normalizedId: String,
        initialRequest: DownloadExecutionRequest,
        execution: ExecutionClaim
    ): DownloadExecutionResult? {
        val executionTicket = execution.ticket
        // 调度线程和实际 OS 宿主启动之间允许同一 clear epoch 内刷新 attempt。
        // 把仍属于同一 operation generation 的 owner 一并前移，避免 worker 因为
        // 只差 attemptId 就把有效下载判成并发取消。
        tickets.rebindCompatibleScheduleOwners(normalizedId, executionTicket)
        if (operationStore.isStoppedSuspending(appContext, normalizedId)) {
            scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
            return DownloadExecutionResult.UserStopped
        }
        resolvePreExecutionResult(
            operationStore.currentStateSuspending(appContext, normalizedId)
        )?.let { result ->
            scheduling.releaseHostAdmissionIfIdleSuspending(appContext, normalizedId)
            return result
        }
        if (
            !isScheduleTicketCurrent(appContext, executionTicket) ||
            !tickets.isPersistedScheduleTicketCurrent(appContext, executionTicket)
        ) {
            return scheduling.rejectStaleExecution(
                context = appContext,
                request = initialRequest,
                ticket = executionTicket,
                claimed = false
            )
        }
        if (synchronized(admission.executionAdmissionLock) { admission.isExecuting(normalizedId) }) {
            return resolveConcurrentExecutionResult(
                systemRetryStopPending = admission.isSystemRetryStopPending(normalizedId)
            )
        }
        return null
    }

    private suspend fun claimExecutionAdmission(
        appContext: Context,
        normalizedId: String,
        execution: ExecutionClaim
    ): DownloadExecutionResult? {
        // Room 访问必须发生在短内存临界区之外，避免清空或进度回调被
        // 一个挂起的数据库操作长期阻塞
        DownloadOperationTrace.mark(
            execution.traceToken,
            DownloadOperationTracePhase.HOST_ADMISSION_REQUESTED
        )
        val stateBeforeHostAdmission = operationStore.currentStateSuspending(
            appContext,
            normalizedId
        )
        val hostAdmissionRequired = requiresTransferHostAdmission(stateBeforeHostAdmission)
        val hostAdmissionAcquired = !hostAdmissionRequired ||
            scheduling.tryAcquireHostAdmissionSuspending(appContext, normalizedId)
        if (hostAdmissionRequired && hostAdmissionAcquired) {
            DownloadOperationTrace.mark(
                execution.traceToken,
                DownloadOperationTracePhase.HOST_ADMISSION_GRANTED
            )
        }
        val stateBeforeClaim = operationStore.currentStateSuspending(appContext, normalizedId)
        if (!hostAdmissionAcquired) {
            resolvePreExecutionResult(stateBeforeClaim)?.let { result ->
                return result
            }
            // 排队或名额竞争不能改写成传输失败，否则新任务会错误取得恢复优先级
            return DownloadExecutionResult.Retry
        }
        val claimResult = synchronized(admission.executionAdmissionLock) {
            when {
                !admission.claimExecution(normalizedId) -> resolveConcurrentExecutionResult(
                    systemRetryStopPending = admission.isSystemRetryStopPending(normalizedId)
                )
                else -> {
                    val existingOwner = admission.admissionOwner(normalizedId)
                    when {
                        existingOwner == null -> {
                            admission.setAdmissionOwner(normalizedId, execution.ticket)
                            execution.reservationToken =
                                transferOwnership.reservation(normalizedId)?.token
                            execution.claimed = true
                            null
                        }
                        sameScheduleGeneration(existingOwner, execution.ticket) -> {
                            // 批次可能刚把 owner 换成更新的 attempt，跟上它再接管
                            execution.ticket = existingOwner
                            execution.reservationToken =
                                transferOwnership.reservation(normalizedId)?.token
                            execution.claimed = true
                            null
                        }
                        else -> {
                            admission.finishExecution(normalizedId)
                            DownloadExecutionResult.Cancelled
                        }
                    }
                }
            }
        }
        if (claimResult != null) {
            if (hostAdmissionRequired && hostAdmissionAcquired && !execution.claimed) {
                scheduling.releaseLostExecutionAdmissionIfUnowned(appContext, normalizedId)
            }
            return claimResult
        }
        return null
    }

    private suspend fun runClaimedExecution(
        context: Context,
        appContext: Context,
        normalizedId: String,
        initialRequest: DownloadExecutionRequest,
        execution: ExecutionClaim,
        onRecoveryRequired: () -> Unit
    ): DownloadExecutionResult {
        return try {
            startClaimedExecution(context, appContext, normalizedId, initialRequest, execution, onRecoveryRequired)
        } catch (cancellation: CancellationException) {
            NPLogger.d(
                "NERI-DownloadHost",
                "下载执行被取消: operationId=$normalizedId, reason=${cancellation.message}, " +
                    "systemRetry=${admission.isSystemRetryStopPending(normalizedId)}, " +
                    "explicitStop=${admission.isExplicitSchedulerStopPending(normalizedId)}"
            )
            // 执行期间可能换过 attempt，收尾要对着任务现在的那一个
            val latestTicket = synchronized(admission.executionAdmissionLock) {
                latestTicketLocked(normalizedId, execution.ticket)
            }
            val request = initialRequest.copy(attemptId = latestTicket.attemptId)
            handleExecutionCancellation(context, appContext, normalizedId, request) ?: throw cancellation
        } catch (error: Throwable) {
            persistExecutionFailure(context, appContext, normalizedId, initialRequest, error, onRecoveryRequired)
        } finally {
            releaseExecutionClaim(appContext, normalizedId, execution)
        }
    }

    private suspend fun startClaimedExecution(
        context: Context,
        appContext: Context,
        normalizedId: String,
        initialRequest: DownloadExecutionRequest,
        execution: ExecutionClaim,
        onRecoveryRequired: () -> Unit
    ): DownloadExecutionResult {
        if (!operationStore.tryStartSuspending(
                context = appContext,
                operationId = normalizedId,
                allowExistingRunning = true,
                currentNetworkGeneration =
                    audioNetworkRecovery().currentDownloadNetworkGeneration()
            )
        ) {
            return resolveClaimFailureResult(
                currentState = operationStore.currentStateSuspending(appContext, normalizedId),
                userStopped = operationStore.isStoppedSuspending(appContext, normalizedId)
            )
        }
        var request = readSameRequest(appContext, initialRequest)
            ?: return DownloadExecutionResult.MissingOperation
        val reboundTicket = tickets.bindPersistedScheduleTicket(
            context = appContext,
            ticket = execution.ticket,
            allowAttemptRebind = true
        ) ?: return scheduling.rejectStaleExecution(
            context = appContext,
            request = request,
            ticket = execution.ticket,
            claimed = true
        )
        if (
            !isScheduleTicketCurrent(appContext, reboundTicket) ||
            !tickets.isPersistedScheduleTicketCurrent(appContext, reboundTicket)
        ) {
            return scheduling.rejectStaleExecution(
                context = appContext,
                request = request,
                ticket = reboundTicket,
                claimed = true
            )
        }
        if (!tickets.rebindExecutionOwners(
                operationId = normalizedId,
                previous = execution.ticket,
                next = reboundTicket
            )
        ) {
            return scheduling.rejectStaleExecution(
                context = appContext,
                request = request,
                ticket = reboundTicket,
                claimed = true
            )
        }
        execution.ticket = reboundTicket
        if (request.attemptId != reboundTicket.attemptId) {
            // 读取和绑定之间 attempt 又被更新过，启动参数必须和票据是同一个 attempt
            request = readSameRequest(appContext, initialRequest)
                ?: return DownloadExecutionResult.MissingOperation
        }
        if (!transfers.bindTransferReservationAttempt(normalizedId, execution.ticket)) {
            return scheduling.rejectStaleExecution(
                context = appContext,
                request = request,
                ticket = execution.ticket,
                claimed = true
            )
        }
        execution.traceToken = DownloadOperationTrace.begin(
            operationId = normalizedId,
            attemptId = execution.ticket.attemptId
        ) ?: execution.traceToken
        if (operationStore.isStoppedSuspending(appContext, normalizedId)) {
            return DownloadExecutionResult.UserStopped
        }
        when (operationStore.currentStateSuspending(appContext, normalizedId)) {
            "CANCEL_REQUESTED",
            "CANCELLED" -> return DownloadExecutionResult.Cancelled
            "RUNNING",
            "CORE_COMMITTED",
            "ASSETS_ENRICHING",
            "DEGRADED_COMPLETE" -> Unit
            else -> return DownloadExecutionResult.AlreadyHandled
        }
        if (
            !isScheduleTicketCurrent(appContext, execution.ticket) ||
            !tickets.isPersistedScheduleTicketCurrent(appContext, execution.ticket)
        ) {
            return scheduling.rejectStaleExecution(
                context = appContext,
                request = request,
                ticket = execution.ticket,
                claimed = true
            )
        }
        ownership.indexOperation(request.song.stableKey(), normalizedId)
        DownloadOperationTrace.mark(
            execution.traceToken,
            DownloadOperationTracePhase.BACKEND_STARTED
        )
        val result = entryPoint.start(
            context = context.applicationContext,
            request = request
        )
        if (requiresPumpRetry(result)) onRecoveryRequired()
        return persistExecutionResult(context, appContext, normalizedId, request, result, onRecoveryRequired)
    }

    /** 批次可能已把 owner 换成同一代的更新 attempt，调用时要持有 executionAdmissionLock */
    private fun latestTicketLocked(
        operationId: String,
        ticket: ScheduleTicket
    ): ScheduleTicket =
        admission.admissionOwner(operationId)
            ?.takeIf { owner -> sameScheduleGeneration(owner, ticket) }
            ?: ticket

    private suspend fun readSameRequest(
        appContext: Context,
        initialRequest: DownloadExecutionRequest
    ): DownloadExecutionRequest? =
        operationStore.readSuspending(appContext, initialRequest.operationId)?.takeIf { latest ->
            latest.operationId == initialRequest.operationId &&
                latest.song.stableKey() == initialRequest.song.stableKey()
        }

    private suspend fun persistExecutionResult(
        context: Context,
        appContext: Context,
        normalizedId: String,
        request: DownloadExecutionRequest,
        result: DownloadExecutionResult,
        onRecoveryRequired: () -> Unit
    ): DownloadExecutionResult {
        var returnedResult = result
        var clearBlockedResult = false
        PersistentDownloadClearFenceStore.withSchedulingPermitSuspending(
            context = appContext,
            onFenceActive = {
                clearBlockedResult = true
                try {
                    operationStore.requestCancelSuspending(appContext, normalizedId)
                } catch (error: Throwable) {
                    // 清空栅栏已经生效，取消标记失败时由下一轮恢复继续收敛
                    logCancelMarkFailure(normalizedId, error)
                }
            },
            stableKey = request.song.stableKey(),
            operationId = normalizedId
        ) {
            when (result) {
                DownloadExecutionResult.Accepted -> {
                    operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = "COMPLETED"
                    )
                    ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                    pruneTerminalOperations(context)
                }
                DownloadExecutionResult.AlreadyHandled -> Unit
                DownloadExecutionResult.Cancelled -> {
                    operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = "CANCELLED",
                        errorCode = "USER_CANCELLED"
                    )
                    ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                    pruneTerminalOperations(context)
                }
                DownloadExecutionResult.UserStopped -> {
                    ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                }
                DownloadExecutionResult.UserActionRequired -> {
                    val persisted = operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = METADATA_ACTION_REQUIRED_OPERATION_STATE,
                        errorCode = METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR
                    )
                    if (!persisted) {
                        returnedResult = DownloadExecutionResult.Retry
                    } else {
                        ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                    }
                }
                is DownloadExecutionResult.Failed -> {
                    operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = "RETRYABLE",
                        errorCode = "DOWNLOAD_HOST_FAILURE:${result.error.javaClass.simpleName}"
                    )
                }
                DownloadExecutionResult.Retry -> {
                    operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = "RETRYABLE",
                        errorCode = "DOWNLOAD_NO_PROGRESS"
                    )
                }
                DownloadExecutionResult.NetworkPolicyWaiting -> {
                    operationStore.updateStateSuspending(
                        context = context.applicationContext,
                        operationId = normalizedId,
                        state = "RETRYABLE",
                        errorCode = "NETWORK_POLICY_WAITING"
                    )
                    // 旧执行收尾期间用户可能已经确认移动网络，必须重新读取持久许可
                    // 已获许可的任务交回共享泵，不能以 WIFI 专用等待结束最后一个任务
                    val latestRequest = operationStore.readSuspending(appContext, normalizedId)
                    val stillRequiresWifi = latestRequest?.requiresWifiNetwork ?: request.requiresWifiNetwork
                    val wakeRearmed = if (stillRequiresWifi) {
                        WifiBoundDownloadWakeWorker.rearmAfterNetworkPolicyWait(
                            context = context.applicationContext,
                            operationId = normalizedId
                        )
                    } else {
                        false
                    }
                    ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                    if (!wakeRearmed) {
                        returnedResult = DownloadExecutionResult.Retry
                    }
                }
                DownloadExecutionResult.MissingOperation -> {
                    ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                }
            }
        }
        return if (clearBlockedResult) {
            DownloadExecutionResult.Cancelled
        } else {
            if (requiresPumpRetry(returnedResult) &&
                operationStore.currentStateSuspending(appContext, normalizedId) == "INVALID"
            ) {
                // 已经持久失败的任务不能再让系统 Worker 无条件重试
                ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                returnedResult = DownloadExecutionResult.MissingOperation
            }
            if (requiresPumpRetry(returnedResult)) onRecoveryRequired()
            returnedResult
        }
    }

    private suspend fun pruneTerminalOperations(context: Context) {
        operationStore.pruneTerminalOperationsSuspending(
            context = context.applicationContext,
            cutoffMs = System.currentTimeMillis() - TERMINAL_OPERATION_RETENTION_MS,
            limit = TERMINAL_OPERATION_PRUNE_LIMIT
        )
    }

    private suspend fun handleExecutionCancellation(
        context: Context,
        appContext: Context,
        normalizedId: String,
        request: DownloadExecutionRequest
    ): DownloadExecutionResult? {
        // 系统取消同样需要写回重试状态，否则 Room 查询会随父 Job 取消而留下 RUNNING
        val cancellationResult = withContext(NonCancellable) cleanup@{
            if (PersistentDownloadClearFenceStore.isActive(appContext)) {
                try {
                    operationStore.requestCancelSuspending(appContext, normalizedId)
                } catch (error: Throwable) {
                    // 清空栅栏已经生效，取消标记失败时由恢复流程补写
                    logCancelMarkFailure(normalizedId, error)
                }
                return@cleanup null
            }
            if (admission.isSystemRetryStopPending(normalizedId)) {
                return@cleanup null
            }
            val latestState = operationStore.currentStateSuspending(
                context.applicationContext,
                normalizedId
            )
            resolveExecutionCancellationResult(latestState)?.let { result ->
                return@cleanup result
            }
            if (shouldHandleHostStop(latestState)) {
                val explicitlyStopped =
                    admission.isExplicitSchedulerStopPending(normalizedId) ||
                        operationStore.isStoppedSuspending(
                            context.applicationContext,
                            normalizedId
                        )
                val retryPrepared = if (!explicitlyStopped) {
                    var clearBlockedStop = false
                    val persisted: Boolean = PersistentDownloadClearFenceStore.withSchedulingPermitSuspending(
                        context = appContext,
                        onFenceActive = {
                            clearBlockedStop = true
                            try {
                                operationStore.requestCancelSuspending(appContext, normalizedId)
                            } catch (error: Throwable) {
                                // 清空栅栏已经生效，保留取消语义等待恢复路径重试
                                logCancelMarkFailure(normalizedId, error)
                            }
                            false
                        },
                        stableKey = request.song.stableKey(),
                        operationId = normalizedId
                    ) {
                        operationStore.updateStateSuspending(
                            context = context.applicationContext,
                            operationId = normalizedId,
                            state = "RETRYABLE",
                            errorCode = "HOST_CANCELLED"
                        )
                    }
                    !clearBlockedStop && persisted == true
                } else {
                    false
                }
                GlobalDownloadManager.stopDownloadOperation(
                    context = context.applicationContext,
                    songKey = request.song.stableKey(),
                    expectedAttemptId = request.attemptId,
                    rememberForRetry = retryPrepared,
                    operationId = normalizedId,
                    knownOperationState = latestState
                )
            }
            null
        }
        return cancellationResult
    }

    private suspend fun persistExecutionFailure(
        context: Context,
        appContext: Context,
        normalizedId: String,
        initialRequest: DownloadExecutionRequest,
        error: Throwable,
        onRecoveryRequired: () -> Unit
    ): DownloadExecutionResult {
        // 持久化只留下异常类名，完整原因在这里记录一次
        NPLogger.w("NERI-DownloadHost", "下载执行异常，等待重试: operationId=$normalizedId, song=${initialRequest.song.name}", error)
        var clearBlockedFailure = false
        PersistentDownloadClearFenceStore.withSchedulingPermitSuspending(
            context = appContext,
            onFenceActive = {
                clearBlockedFailure = true
                try {
                    operationStore.requestCancelSuspending(appContext, normalizedId)
                } catch (markError: Throwable) {
                    // 清空栅栏已经生效，失败记录由恢复流程补写
                    logCancelMarkFailure(normalizedId, markError)
                }
            },
            stableKey = initialRequest.song.stableKey(),
            operationId = normalizedId
        ) {
            operationStore.updateStateSuspending(
                context = context.applicationContext,
                operationId = normalizedId,
                state = "RETRYABLE",
                errorCode = "DOWNLOAD_HOST_FAILURE:${error.javaClass.simpleName}"
            )
        }
        return if (clearBlockedFailure) {
            DownloadExecutionResult.Cancelled
        } else if (operationStore.currentStateSuspending(appContext, normalizedId) == "INVALID") {
            ownership.removeSongOperation(initialRequest.song.stableKey(), normalizedId)
            DownloadExecutionResult.MissingOperation
        } else {
            onRecoveryRequired()
            DownloadExecutionResult.Failed(error)
        }
    }

    private suspend fun releaseExecutionClaim(
        appContext: Context,
        normalizedId: String,
        execution: ExecutionClaim
    ) {
        DownloadOperationTrace.mark(
            execution.traceToken,
            DownloadOperationTracePhase.TERMINAL
        )
        val finishedTicket = execution.ticket
        transfers.releaseUnclaimedTransferReservation(
            operationId = normalizedId,
            reservationToken = execution.reservationToken
        )
        if (execution.claimed) {
            // 先释放传输 owner，再撤销 execution 标记，避免新代次在
            // 两步之间抢到同一 operation 后被旧 owner 拒绝
            transfers.releaseTransferSlot(
                operationId = normalizedId,
                attemptId = finishedTicket.attemptId,
                ticket = finishedTicket
            )
            ownership.removeScheduleOwner(normalizedId, finishedTicket)
            tickets.removeBackendOwnerIfMatches(normalizedId, finishedTicket)
            // 名额是这次执行占着的，即使 owner 已经换成更新的 attempt
            val admissionTicket = synchronized(admission.executionAdmissionLock) {
                admission.finishExecution(normalizedId)
                admission.clearSystemRetryStop(normalizedId)
                admission.clearExplicitSchedulerStop(normalizedId)
                latestTicketLocked(normalizedId, finishedTicket)
            }
            withContext(NonCancellable) {
                scheduling.releaseHostAdmissionIfIdleSuspending(
                    context = appContext,
                    operationId = normalizedId,
                    ticket = admissionTicket
                )
            }
        }
    }
}
