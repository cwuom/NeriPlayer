package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.scheduling.queue.DeferredDownloadScheduleQueue
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.core.player.download.network.resolveDownloadDispatchWindow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.stableKey

private const val TAG = "DownloadExecutionHost"

internal class DownloadExecutionHostScheduling(
    private val operationStore: DownloadExecutionOperationStore,
    private val sdkInt: Int,
    private val admission: DownloadExecutionAdmission,
    private val ownership: DownloadExecutionScheduleOwnership,
    private val transferOwnership: DownloadExecutionTransferOwnership,
    private val tickets: DownloadExecutionScheduleTickets,
    private val downloadParallelismProvider: (Context) -> Int
) {
    private val deferredRequests = DeferredDownloadScheduleQueue()

    /** 把延后队列和运行标记作为一个状态机检查，避免入队与退出检查丢失唤醒 */
    private val deferredSchedulingLock = Any()

    private val deferredSchedulingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val deferredSchedulingRunning = AtomicBoolean(false)

    fun removeDeferredRequests(operationId: String) = withDeferredSchedulingLock {
        deferredRequests.remove(operationId)
    }

    fun removeAllDeferredRequests(operationIds: Set<String>) = withDeferredSchedulingLock {
        deferredRequests.removeAll(operationIds)
    }

    fun deferredOperationIds() = withDeferredSchedulingLock {
        deferredRequests.operationIds()
    }

    fun clearDeferredRequests() = withDeferredSchedulingLock {
        deferredRequests.clear()
    }

    fun schedule(
        context: Context,
        request: DownloadExecutionRequest
    ): DownloadExecutionSchedule {
        val appContext = context.applicationContext
        val effectiveRequest = tickets.newestScheduleAttempt(appContext, request)
        val traceToken = DownloadOperationTrace.begin(
            operationId = effectiveRequest.operationId,
            attemptId = effectiveRequest.attemptId
        )
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.ENQUEUED
        )
        val ticket = captureScheduleTicket(appContext, effectiveRequest)
            ?: return DownloadExecutionSchedule.Rejected(
                "download clear is in progress"
            )
        return PersistentDownloadClearFenceStore.withSchedulingPermit(
            context = appContext,
            onFenceActive = {
                DownloadExecutionSchedule.Rejected("download clear is in progress")
            },
            stableKey = effectiveRequest.song.stableKey(),
            operationId = effectiveRequest.operationId
        ) {
            scheduleWithTicket(
                context = appContext,
                request = effectiveRequest,
                ticket = ticket
            )
        }
    }

    internal fun releaseHandoffAdmissionIfIdle(
        context: Context,
        operationId: String
    ) {
        releaseHostAdmissionIfIdle(context.applicationContext, operationId)
    }

    internal fun tryAcquireHostAdmission(
        context: Context,
        operationId: String,
        capacity: Int = configuredDispatchWindow(context)
    ): Boolean {
        return operationStore.tryAcquireHostAdmission(
            context = context,
            operationId = operationId,
            capacity = capacity
        )
    }

    internal suspend fun tryAcquireHostAdmissionSuspending(
        context: Context,
        operationId: String,
        capacity: Int = configuredDispatchWindow(context)
    ): Boolean {
        return operationStore.tryAcquireHostAdmissionSuspending(
            context = context,
            operationId = operationId,
            capacity = capacity
        )
    }

    internal fun configuredDownloadParallelism(context: Context): Int {
        return downloadParallelismProvider(context).coerceIn(1, MAX_DOWNLOAD_PARALLELISM)
    }

    internal fun configuredDispatchWindow(context: Context): Int {
        return resolveDownloadDispatchWindow(configuredDownloadParallelism(context))
    }

    internal fun enqueueDeferredSchedule(
        context: Context,
        request: DownloadExecutionRequest,
        ticket: ScheduleTicket? = null
    ): Boolean {
        if (ticket != null && !isScheduleTicketCurrent(context, ticket)) {
            withDeferredSchedulingLock {
                deferredRequests.remove(request)
            }
            return false
        }
        withDeferredSchedulingLock {
            deferredRequests.enqueue(request)
        }
        if (ticket != null && !isScheduleTicketCurrent(context, ticket)) {
            withDeferredSchedulingLock {
                deferredRequests.remove(request)
            }
            return false
        }
        triggerDeferredSchedules(context.applicationContext)
        return true
    }

    internal fun triggerDeferredSchedules(context: Context) {
        val shouldStart = synchronized(deferredSchedulingLock) {
            deferredSchedulingRunning.compareAndSet(false, true)
        }
        if (!shouldStart) return
        val appContext = context.applicationContext
        deferredSchedulingScope.launch {
            var deferredRetryCount = 0
            try {
                while (true) {
                    val request = withDeferredSchedulingLock {
                        deferredRequests.poll()
                    }
                    if (request == null) {
                        val queueEmpty = withDeferredSchedulingLock {
                            deferredRequests.isEmpty()
                        }
                        if (queueEmpty) {
                            return@launch
                        }
                        delay(HOST_ADMISSION_RETRY_DELAY_MS.milliseconds)
                        continue
                    }
                    when (val result = schedule(appContext, request)) {
                        is DownloadExecutionSchedule.Scheduled -> {
                            withDeferredSchedulingLock {
                                deferredRequests.remove(request)
                            }
                            deferredRetryCount = 0
                        }

                        is DownloadExecutionSchedule.Deferred -> {
                            withDeferredSchedulingLock {
                                deferredRequests.requeue(request)
                            }
                            deferredRetryCount++
                        }

                        is DownloadExecutionSchedule.Rejected -> {
                            if (result.retryable) {
                                withDeferredSchedulingLock {
                                    deferredRequests.requeue(request)
                                }
                                deferredRetryCount++
                            } else {
                                withDeferredSchedulingLock {
                                    deferredRequests.remove(request)
                                }
                                deferredRetryCount = 0
                                NPLogger.d(TAG, "暂缓的下载不再调度: operationId=${request.operationId}, reason=${result.reason}")
                            }
                        }
                    }
                    if (deferredRetryCount >= deferredRetryLimit()) {
                        deferredRetryCount = 0
                        delay(HOST_ADMISSION_RETRY_DELAY_MS.milliseconds)
                    }
                }
            } finally {
                val shouldRestart = synchronized(deferredSchedulingLock) {
                    deferredSchedulingRunning.set(false)
                    !deferredRequests.isEmpty()
                }
                if (shouldRestart) {
                    triggerDeferredSchedules(appContext)
                }
            }
        }
    }

    internal fun deferredRetryLimit(): Int {
        return withDeferredSchedulingLock {
            deferredRequests.size()
                .coerceAtLeast(1)
                .coerceAtMost(MAX_DEFERRED_SCHEDULES_PER_PASS)
        }
    }

    internal fun <T> withDeferredSchedulingLock(action: () -> T): T {
        return synchronized(deferredSchedulingLock, action)
    }

    /** 并发 claim 失败时，仅回收本次孤立准入，不碰仍有 owner 的执行 */
    internal suspend fun releaseLostExecutionAdmissionIfUnowned(
        context: Context,
        operationId: String
    ) {
        val unowned = synchronized(admission.executionAdmissionLock) {
            !admission.containsAdmissionOwner(operationId)
        }
        if (!unowned) return
        try {
            operationStore.releaseHostAdmissionSuspending(context, operationId)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "并发 claim 失败后回收孤立宿主准入失败: " +
                    "operationId=$operationId, error=${error.message}",
                error
            )
        }
    }

    internal fun releaseHostAdmissionIfIdle(
        context: Context,
        operationId: String,
        ticket: ScheduleTicket? = null
    ) {
        val releaseDecision = synchronized(admission.executionAdmissionLock) {
            if (
                admission.isExecuting(operationId) ||
                    transferOwnership.hasPendingTransferReleaseLocked(operationId)
            ) {
                false to null
            } else if (ticket != null) {
                val owner = admission.admissionOwner(operationId)
                    ?.takeIf { owner -> owner == ticket }
                (owner != null) to owner
            } else {
                true to admission.admissionOwner(operationId)
            }
        }
        if (!releaseDecision.first) return
        val ownerToRelease = releaseDecision.second
        val released = runCatching {
            operationStore.releaseHostAdmission(context, operationId)
        }.onFailure { error ->
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "释放空闲宿主准入失败，保留 owner 供后续重试: " +
                    "operationId=$operationId, error=${error.message}",
                error
            )
        }.isSuccess
        if (!released) return
        synchronized(admission.executionAdmissionLock) {
            if (ticket != null) {
                admission.removeAdmissionOwner(operationId, ticket)
            } else if (ownerToRelease != null) {
                admission.removeAdmissionOwner(operationId, ownerToRelease)
            }
        }
        triggerDeferredSchedules(context.applicationContext)
    }

    internal suspend fun releaseHostAdmissionIfIdleSuspending(
        context: Context,
        operationId: String,
        ticket: ScheduleTicket? = null
    ) {
        val releaseDecision = synchronized(admission.executionAdmissionLock) {
            if (
                admission.isExecuting(operationId) ||
                    transferOwnership.hasPendingTransferReleaseLocked(operationId)
            ) {
                false to null
            } else if (ticket != null) {
                val owner = admission.admissionOwner(operationId)
                    ?.takeIf { owner -> owner == ticket }
                (owner != null) to owner
            } else {
                true to admission.admissionOwner(operationId)
            }
        }
        if (!releaseDecision.first) return
        val ownerToRelease = releaseDecision.second
        val released = try {
            operationStore.releaseHostAdmissionSuspending(context, operationId)
            true
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "释放空闲宿主准入失败，保留 owner 供后续重试: " +
                    "operationId=$operationId, error=${error.message}",
                error
            )
            false
        }
        if (!released) return
        synchronized(admission.executionAdmissionLock) {
            if (ticket != null) {
                admission.removeAdmissionOwner(operationId, ticket)
            } else if (ownerToRelease != null) {
                admission.removeAdmissionOwner(operationId, ownerToRelease)
            }
        }
        triggerDeferredSchedules(context.applicationContext)
    }

    private class ScheduleAttempt(var ticket: ScheduleTicket) {
        lateinit var songKey: String
        var currentState: String? = null
        var traceToken: DownloadOperationTraceToken? = null
        var dispatchWindow = 0
        var hostAdmissionAcquired = false
    }

    internal fun scheduleWithTicket(
        context: Context,
        request: DownloadExecutionRequest,
        ticket: ScheduleTicket
    ): DownloadExecutionSchedule {
        val attempt = ScheduleAttempt(ticket)
        try {
            prepareSchedule(context, request, ticket, attempt)?.let { return it }
            acquireScheduleAdmission(context, request, attempt)?.let { return it }
            return publishScheduledBackend(context, request, attempt)
        } catch (error: Throwable) {
            if (!isScheduleTicketCurrent(context, ticket)) {
                return rejectStaleSchedule(
                    context = context,
                    request = request,
                    hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                    ticket = attempt.ticket
                )
            }
            if (
                attempt.hostAdmissionAcquired ||
                    admission.admissionOwner(request.operationId) == attempt.ticket
            ) {
                releaseHostAdmissionIfIdle(
                    context = context,
                    operationId = request.operationId,
                    ticket = attempt.ticket
                )
            }
            NPLogger.fallback(TAG, "调度下载宿主异常，转入暂缓队列: operationId=${request.operationId}", error)
            enqueueDeferredSchedule(
                context = context,
                request = request,
                ticket = attempt.ticket
            )
            return DownloadExecutionSchedule.Deferred(
                error.message ?: error.javaClass.simpleName
            )
        }
    }

    private fun prepareSchedule(
        context: Context,
        request: DownloadExecutionRequest,
        ticket: ScheduleTicket,
        attempt: ScheduleAttempt
    ): DownloadExecutionSchedule? {
        if (!isScheduleTicketCurrent(context, ticket)) {
            return rejectStaleSchedule(
                context,
                request,
                attempt.hostAdmissionAcquired,
                ticket = ticket
            )
        }
        val songKey = request.song.stableKey()
        attempt.songKey = songKey
        // Room 日志负责按根目录调度，内存状态可能跨目录切换残留
        val existingOperationId = operationStore.findOperationIdForSong(context, songKey)
        if (!isScheduleTicketCurrent(context, ticket)) {
            return rejectStaleSchedule(
                context,
                request,
                attempt.hostAdmissionAcquired,
                ticket = ticket
            )
        }
        val existingState = existingOperationId?.let { id ->
            operationStore.currentState(context, id)
        }
        val existingReadable = existingOperationId?.let { id ->
            operationStore.read(context, id) != null
        } == true
        val existingCancellationRequested = existingOperationId?.let { id ->
            operationStore.isUserCancellationRequested(context, id)
        } == true
        if (shouldBlockExistingDownloadOperation(
                existingOperationId = existingOperationId,
                requestedOperationId = request.operationId,
                existingState = existingState,
                existingReadable = existingReadable,
                cancellationRequested = existingCancellationRequested
            )
        ) {
            return DownloadExecutionSchedule.Rejected(
                "download operation already scheduled"
            )
        }
        val currentState = operationStore.currentState(context, request.operationId)
        attempt.currentState = currentState
        if (!canScheduleDownloadOperation(currentState)) {
            return DownloadExecutionSchedule.Rejected(
                "operation is no longer schedulable: $currentState"
            )
        }
        if (!isScheduleTicketCurrent(context, ticket)) {
            return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = ticket
            )
        }
        operationStore.save(context, request)
        // 同一 operation 可能已经被共享泵或 用户发起的数据传输任务 并发刷新 attempt。
        // 这里允许在 clear epoch 不变时绑定最新 attempt，避免把普通 handoff 竞态
        // 错判成“被清空覆盖”。真正的 clear 仍由 isScheduleTicketCurrent 拦截。
        val boundTicket = tickets.bindPersistedScheduleTicket(
            context = context,
            ticket = ticket,
            allowAttemptRebind = true
        )
            ?: return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = ticket
            )
        attempt.ticket = boundTicket
        attempt.traceToken = DownloadOperationTrace.begin(
            operationId = boundTicket.operationId,
            attemptId = boundTicket.attemptId
        )
        DownloadOperationTrace.mark(
            attempt.traceToken,
            DownloadOperationTracePhase.ENQUEUED
        )
        val previousScheduleOwner = ownership.registerScheduleOwner(
            request.operationId,
            boundTicket
        )
        if (previousScheduleOwner != null && previousScheduleOwner != boundTicket) {
            return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = boundTicket
            )
        }
        if (!isScheduleTicketCurrent(context, boundTicket)) {
            return rejectStaleSchedule(context, request, attempt.hostAdmissionAcquired, boundTicket)
        }
        return null
    }

    private fun acquireScheduleAdmission(
        context: Context,
        request: DownloadExecutionRequest,
        attempt: ScheduleAttempt
    ): DownloadExecutionSchedule? {
        val boundTicket = attempt.ticket
        val dispatchWindow = configuredDispatchWindow(context)
        attempt.dispatchWindow = dispatchWindow
        if (!isScheduleTicketCurrent(context, boundTicket)) {
            return rejectStaleSchedule(context, request, attempt.hostAdmissionAcquired, boundTicket)
        }
        DownloadOperationTrace.mark(
            attempt.traceToken,
            DownloadOperationTracePhase.HOST_ADMISSION_REQUESTED
        )
        val hostAdmissionRequired = requiresTransferHostAdmission(attempt.currentState)
        if (hostAdmissionRequired && !tryAcquireHostAdmission(
                context = context,
                operationId = request.operationId,
                capacity = dispatchWindow
            )
        ) {
            if (!isScheduleTicketCurrent(context, boundTicket)) {
                return rejectStaleSchedule(context, request, attempt.hostAdmissionAcquired, boundTicket)
            }
            ownership.removeScheduleOwner(request.operationId, boundTicket)
            enqueueDeferredSchedule(
                context = context,
                request = request,
                ticket = boundTicket
            )
            return DownloadExecutionSchedule.Deferred(
                "download host admission window is full"
            )
        }
        attempt.hostAdmissionAcquired = hostAdmissionRequired
        if (hostAdmissionRequired) {
            DownloadOperationTrace.mark(
                attempt.traceToken,
                DownloadOperationTracePhase.HOST_ADMISSION_GRANTED
            )
        }
        val previousAdmissionOwner = synchronized(admission.executionAdmissionLock) {
            admission.registerAdmissionOwner(request.operationId, boundTicket)
        }
        if (previousAdmissionOwner != null && previousAdmissionOwner != boundTicket) {
            return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = boundTicket
            )
        }
        if (!isScheduleTicketCurrent(context, boundTicket) ||
            !tickets.isPersistedScheduleTicketCurrent(context, boundTicket)
        ) {
            return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = boundTicket
            )
        }
        return null
    }

    private fun publishScheduledBackend(
        context: Context,
        request: DownloadExecutionRequest,
        attempt: ScheduleAttempt
    ): DownloadExecutionSchedule {
        val boundTicket = attempt.ticket
        val dispatchWindow = attempt.dispatchWindow
        val selectedBackend = selectDownloadExecutionBackend(
            sdkInt = sdkInt,
            userInitiated = request.userInitiated
        )
        val scheduledBackend = when (selectedBackend) {
            DownloadExecutionSchedule.Backend.UIDT_JOB -> {
                if (!isScheduleTicketCurrent(context, boundTicket)) {
                    return rejectStaleSchedule(
                        context = context,
                        request = request,
                        hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                        ticket = boundTicket
                    )
                }
                if (
                    scheduleUidtIfSupported(
                        context = context,
                        operationId = request.operationId,
                        sdkInt = sdkInt,
                        pendingJobLimit = dispatchWindow
                    )
                ) {
                    DownloadExecutionSchedule.Backend.UIDT_JOB
                } else if (
                    isScheduleTicketCurrent(context, boundTicket) &&
                    ForegroundDownloadWorker.schedule(context, request.operationId)
                ) {
                    DownloadExecutionSchedule.Backend.FOREGROUND_WORK
                } else {
                    null
                }
            }

            DownloadExecutionSchedule.Backend.FOREGROUND_WORK -> {
                if (!isScheduleTicketCurrent(context, boundTicket)) {
                    return rejectStaleSchedule(
                        context = context,
                        request = request,
                        hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                        ticket = boundTicket
                    )
                }
                ForegroundDownloadWorker.schedule(context, request.operationId)
                    .takeIf { it }
                    ?.let { DownloadExecutionSchedule.Backend.FOREGROUND_WORK }
            }
        }
        if (scheduledBackend == null) {
            NPLogger.d(TAG, "下载宿主暂未接受任务，转入暂缓队列: operationId=${request.operationId}, backend=$selectedBackend")
            ownership.removeScheduleOwner(request.operationId, boundTicket)
            releaseHostAdmissionIfIdle(
                context = context,
                operationId = request.operationId,
                ticket = boundTicket
            )
            attempt.hostAdmissionAcquired = false
            if (!isScheduleTicketCurrent(context, boundTicket)) {
                return rejectStaleSchedule(
                    context = context,
                    request = request,
                    hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                    ticket = boundTicket
                )
            }
            enqueueDeferredSchedule(
                context = context,
                request = request,
                ticket = boundTicket
            )
            return DownloadExecutionSchedule.Deferred(
                "${selectedBackend.name} host temporarily rejected operation"
            )
        }
        val backendOwnerRegistered = synchronized(ownership.backendOwnershipLock) {
            val existingOwner = ownership.backendOwner(request.operationId)
            if (existingOwner == null || existingOwner.ticket == boundTicket) {
                ownership.setBackendOwner(request.operationId, BackendOwner(
                    ticket = boundTicket,
                    backend = scheduledBackend
                ))
                true
            } else {
                false
            }
        }
        if (!backendOwnerRegistered) {
            return rejectStaleSchedule(
                context = context,
                request = request,
                hostAdmissionAcquired = attempt.hostAdmissionAcquired,
                ticket = boundTicket
            )
        }
        // 后端 API 返回后再次复核，避免清空刚好发生在发布调用期间
        if (!isScheduleTicketCurrent(context, boundTicket) ||
            !tickets.isPersistedScheduleTicketCurrent(context, boundTicket)
        ) {
            return rejectStaleSchedule(context, request, attempt.hostAdmissionAcquired, boundTicket)
        }
        ownership.indexOperation(attempt.songKey, request.operationId)
        DownloadOperationTrace.mark(
            attempt.traceToken,
            DownloadOperationTracePhase.BACKEND_SCHEDULED
        )
        withDeferredSchedulingLock {
            deferredRequests.remove(request)
        }
        NPLogger.d(TAG, "下载已交给后台宿主: operationId=${request.operationId}, backend=$scheduledBackend, song=${request.song.name}")
        return DownloadExecutionSchedule.Scheduled(scheduledBackend)
    }

    internal fun rejectStaleSchedule(
        context: Context,
        request: DownloadExecutionRequest,
        hostAdmissionAcquired: Boolean,
        ticket: ScheduleTicket? = null
    ): DownloadExecutionSchedule {
        val supersededByClear = ticket?.let { currentTicket ->
            PersistentDownloadClearFenceStore.isBlocked(
                context = context,
                stableKey = currentTicket.stableKey,
                operationId = currentTicket.operationId
            ) || PersistentDownloadClearFenceStore.currentEpoch(context) != currentTicket.clearEpoch
        } ?: PersistentDownloadClearFenceStore.isBlocked(
            context = context,
            stableKey = request.song.stableKey(),
            operationId = request.operationId
        )

        if (!supersededByClear) {
            return deferStaleScheduleRace(
                context = context,
                request = request,
                hostAdmissionAcquired = hostAdmissionAcquired,
                ticket = ticket
            )
        }

        if (
            hostAdmissionAcquired ||
                ticket != null && admission.admissionOwner(request.operationId) == ticket
        ) {
            releaseHostAdmissionIfIdle(
                context = context,
                operationId = request.operationId,
                ticket = ticket
            )
        }
        if (ticket != null) {
            if (ownership.removeScheduleOwner(request.operationId, ticket)) {
                ownership.removeSongOperation(request.song.stableKey(), request.operationId)
            }
        } else {
            ownership.removeSongOperation(request.song.stableKey(), request.operationId)
        }
        withDeferredSchedulingLock {
            deferredRequests.remove(request)
        }
        val persistedIdentityMatches = ticket?.let {
            it.attemptBound && tickets.isPersistedScheduleTicketCurrent(context, it)
        } ?: tickets.isPersistedRequestIdentityCurrent(context, request)
        if (persistedIdentityMatches) {
            runCatching {
                operationStore.requestCancel(context, request.operationId)
            }.logFallback(TAG) { "被清空取代的下载写入取消标记失败: operationId=${request.operationId}" }
        }
        NPLogger.d(TAG, "下载调度被清空操作取代: operationId=${request.operationId}, cancelRequested=$persistedIdentityMatches")
        ticket?.let { tickets.cancelBackendIfOwned(context, request.operationId, it) }
        return DownloadExecutionSchedule.Rejected(
            reason = "download schedule superseded by clear",
            retryable = false
        )
    }

    /**
     * clear epoch 没变化时，ticket 失效只是并发 handoff 的身份刷新。
     * 这种情况不能把 durable operation 标记为失败，更不能请求取消；绑定最新 attempt
     * 后交给已有 backend 或 deferred queue 继续执行。
     */
    internal fun deferStaleScheduleRace(
        context: Context,
        request: DownloadExecutionRequest,
        hostAdmissionAcquired: Boolean,
        ticket: ScheduleTicket?
    ): DownloadExecutionSchedule {
        val operationId = request.operationId
        val stableKey = request.song.stableKey()
        val latestRequest = operationStore.read(context, operationId)
            ?.takeIf { latest ->
                latest.operationId == operationId && latest.song.stableKey() == stableKey
            }
            ?: return DownloadExecutionSchedule.Rejected(
                reason = "download operation identity was replaced during handoff",
                retryable = false
            )
        val latestTicket = captureScheduleTicket(context, latestRequest)
            ?.let { captured ->
                tickets.bindPersistedScheduleTicket(
                    context = context,
                    ticket = captured,
                    allowAttemptRebind = true
                )
            }
            ?: return DownloadExecutionSchedule.Rejected(
                reason = "download operation is no longer schedulable",
                retryable = false
            )

        if (
            hostAdmissionAcquired ||
                ticket != null && admission.admissionOwner(operationId) == ticket
        ) {
            releaseHostAdmissionIfIdle(
                context = context,
                operationId = operationId,
                ticket = ticket
            )
        }

        val scheduleOwner = ownership.scheduleOwner(operationId)
        if (scheduleOwner == null || sameScheduleGeneration(scheduleOwner, latestTicket)) {
            if (scheduleOwner != null) {
                ownership.replaceScheduleOwner(operationId, scheduleOwner, latestTicket)
            }
        } else {
            ticket?.let { staleTicket ->
                ownership.removeScheduleOwner(operationId, staleTicket)
            }
        }

        synchronized(admission.executionAdmissionLock) {
            val admissionOwner = admission.admissionOwner(operationId)
            if (admissionOwner != null && sameScheduleGeneration(admissionOwner, latestTicket)) {
                admission.setAdmissionOwner(operationId, latestTicket)
            }
        }

        val backendAlreadyScheduled = synchronized(ownership.backendOwnershipLock) {
            val backendOwner = ownership.backendOwner(operationId)
            when {
                backendOwner == null -> false
                sameScheduleGeneration(backendOwner.ticket, latestTicket) -> {
                    ownership.setBackendOwner(operationId, backendOwner.copy(ticket = latestTicket))
                    true
                }
                else -> false
            }
        }

        withDeferredSchedulingLock {
            deferredRequests.remove(request)
        }
        if (!backendAlreadyScheduled) {
            enqueueDeferredSchedule(
                context = context,
                request = latestRequest,
                ticket = latestTicket
            )
        }
        return DownloadExecutionSchedule.Deferred(
            "download schedule identity changed during host handoff"
        )
    }

    /**
     * 失效 ticket 不再进入下载入口，并释放仍属于它的内存和持久准入
     *
     * @param claimed 这次执行已经接管任务并写入 RUNNING
     */
    internal suspend fun rejectStaleExecution(
        context: Context,
        request: DownloadExecutionRequest,
        ticket: ScheduleTicket,
        claimed: Boolean
    ): DownloadExecutionResult {
        val operationId = request.operationId
        if (isScheduleTicketCurrent(context, ticket)) {
            return requeueRacedExecution(context, operationId, claimed)
        }
        ownership.removeScheduleOwner(operationId, ticket)
        synchronized(admission.executionAdmissionLock) {
            admission.finishExecution(operationId)
        }
        val backendOwned = tickets.removeBackendOwnerIfMatches(operationId, ticket)
        val persistedIdentityMatches = tickets.isPersistedScheduleTicketCurrent(context, ticket)
        if (persistedIdentityMatches) {
            runCatching { operationStore.requestCancel(context, operationId) }
                .logFallback(TAG) { "过期执行写入取消标记失败: operationId=$operationId" }
        }
        NPLogger.d(
            TAG,
            "下载执行票据已过期，放弃本次执行: operationId=$operationId, " +
                "attemptId=${ticket.attemptId}, cancelRequested=$persistedIdentityMatches"
        )
        if (backendOwned) {
            tickets.scheduledBackendCancellation(context, operationId)
        }
        releaseHostAdmissionIfIdle(
            context = context,
            operationId = operationId,
            ticket = ticket
        )
        return DownloadExecutionResult.Cancelled
    }

    /**
     * 没有清空，票据失效只说明别处刚更新了 attempt：任务退回队列等下一轮，绝不能请求取消，
     * 否则批次里的这首歌既不下载也不算失败
     */
    private suspend fun requeueRacedExecution(
        context: Context,
        operationId: String,
        claimed: Boolean
    ): DownloadExecutionResult {
        if (claimed && operationStore.currentStateSuspending(context, operationId) == "RUNNING") {
            operationStore.updateStateSuspending(context, operationId, "RETRYABLE", "HOST_TRANSFER_ADMISSION_DEFERRED")
        }
        // 接管之后由执行的收尾归还名额，接管之前没有收尾，没人要的名额在这里归还
        if (!claimed) releaseLostExecutionAdmissionIfUnowned(context, operationId)
        val state = operationStore.currentStateSuspending(context, operationId)
        val stopped = state == "STOPPED" || operationStore.isStoppedSuspending(context, operationId)
        val result = when {
            stopped -> DownloadExecutionResult.UserStopped
            else -> resolvePreExecutionResult(state) ?: DownloadExecutionResult.Retry
        }
        NPLogger.d(TAG, "下载执行期间 attempt 被更新: operationId=$operationId, state=$state, claimed=$claimed, result=$result")
        return result
    }
}
