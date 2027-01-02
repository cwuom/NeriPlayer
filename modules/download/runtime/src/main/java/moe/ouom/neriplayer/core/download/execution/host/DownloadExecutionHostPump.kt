package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.execution.host.isolation.executePumpCandidateIsolated
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionPumpCursor
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionPumpPage
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.scheduling.deadline.DownloadRetryDeadlineWakeCoordinator
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.execution.worker.DownloadStorageRecoveryWorker
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.execution.worker.InProcessTransfers
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadPumpSelectionMetrics
import moe.ouom.neriplayer.core.download.observability.DownloadPumpSelectionTrace
import moe.ouom.neriplayer.core.download.observability.DownloadStartupTrace
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.stableKey

internal data class PumpCandidateSelection(
    val requests: List<DownloadExecutionRequest>,
    val hasSchedulableRequest: Boolean,
    val pendingUidtGraceDeadlinesNs: Map<String, Long>,
    val nextRetryAtMs: Long?,
    val nextCursor: DownloadExecutionPumpCursor?,
    val exhausted: Boolean,
    val pendingPage: PumpPendingPage?
)

internal data class PumpPendingPage(
    val requests: List<DownloadExecutionRequest>,
    val continuationCursor: DownloadExecutionPumpCursor?
)

internal data class PumpExecutionCompletion(
    val operationId: String,
    val execution: Deferred<DownloadExecutionResult>,
    val result: DownloadExecutionResult
)

internal data class PumpTransferRelease(
    val operationIds: Set<String>
)

private const val PUMP_MAX_BATCHES_PER_RUN = 256

internal class DownloadExecutionPumpSelection(
    private val operationStore: DownloadExecutionOperationStore,
    private val sdkInt: Int,
    private val scheduling: DownloadExecutionHostScheduling,
    private val pendingUidtGraceDelayProvider: ((Context, DownloadExecutionRequest) -> Long)?
) {
    internal suspend fun collectPumpCandidates(
        context: Context,
        capacity: Int,
        attemptedOperationIds: Set<String>,
        attemptedStableKeys: Set<String>,
        afterCursor: DownloadExecutionPumpCursor?,
        pendingPage: PumpPendingPage?
    ): PumpCandidateSelection {
        val selectionStartedNs = System.nanoTime()
        val pumpQueryLimit = scheduling.configuredDispatchWindow(context)
        val candidates = mutableListOf<DownloadExecutionRequest>()
        val observed = CandidateObservations()
        var nextRetryAtMs: Long? = null
        var rowsRead = 0
        var pagesRead = 0
        var roomQueryNs = 0L
        var cursor = afterCursor
        var exhausted = false
        val pendingRequests = ArrayDeque<DownloadExecutionRequest>().apply {
            pendingPage?.requests?.forEach(::addLast)
        }
        var pendingContinuationCursor = pendingPage?.continuationCursor
        while (candidates.size < capacity) {
            if (pendingRequests.isEmpty()) {
                val queryStartedNs = System.nanoTime()
                val page = operationStore.listSchedulableForPumpPageSuspending(
                    context = context,
                    afterCursor = cursor,
                    limit = pumpQueryLimit
                )
                roomQueryNs += (System.nanoTime() - queryStartedNs).coerceAtLeast(0L)
                wakeSkippedAutomaticLater(context, page)
                pagesRead++
                rowsRead += page.requests.size
                pendingRequests.addAll(page.requests)
                pendingContinuationCursor = page.nextCursor
                page.nextRetryAtMs?.let { pageDeadlineMs ->
                    nextRetryAtMs = nextRetryAtMs
                        ?.coerceAtMost(pageDeadlineMs)
                        ?: pageDeadlineMs
                }
                if (pendingRequests.isEmpty() && pendingContinuationCursor == null) {
                    exhausted = true
                    break
                }
            }
            while (pendingRequests.isNotEmpty() && candidates.size < capacity) {
                val request = pendingRequests.removeFirst()
                considerCandidate(context, request, capacity, attemptedOperationIds, attemptedStableKeys, observed, candidates)
            }
            if (candidates.size >= capacity) {
                // 页内剩余请求留在内存窗口，避免把未选中的行跳过
                if (pendingRequests.isEmpty()) {
                    if (pendingContinuationCursor != null && pendingContinuationCursor != cursor) {
                        cursor = pendingContinuationCursor
                    } else {
                        exhausted = pendingContinuationCursor == null
                    }
                }
                break
            }
            if (pendingRequests.isNotEmpty()) {
                continue
            }
            val nextCursor = pendingContinuationCursor
            if (nextCursor == null) {
                exhausted = true
                break
            }
            if (nextCursor == cursor) {
                exhausted = true
                break
            }
            cursor = nextCursor
            pendingContinuationCursor = null
        }
        DownloadPumpSelectionTrace.record(
            DownloadPumpSelectionMetrics(
                capacity = capacity,
                pagesRead = pagesRead,
                rowsRead = rowsRead,
                rowsFilteredAttempted = observed.rowsFilteredAttempted,
                rowsFilteredDuplicateOperation = observed.rowsFilteredDuplicateOperation,
                rowsFilteredStableKey = observed.rowsFilteredStableKey,
                rowsDeferredUidt = observed.rowsDeferredUidt,
                candidateCount = candidates.size,
                roomQueryNs = roomQueryNs,
                selectionNs = (System.nanoTime() - selectionStartedNs).coerceAtLeast(0L)
            )
        )
        return PumpCandidateSelection(
            requests = candidates,
            hasSchedulableRequest = observed.hasSchedulableRequest,
            pendingUidtGraceDeadlinesNs = observed.pendingUidtGraceDeadlinesNs,
            nextRetryAtMs = nextRetryAtMs,
            nextCursor = cursor,
            exhausted = exhausted,
            pendingPage = pendingRequests
                .takeIf { it.isNotEmpty() }
                ?.let { remaining ->
                    PumpPendingPage(
                        requests = remaining.toList(),
                        continuationCursor = pendingContinuationCursor
                    )
                }
        )
    }

    private suspend fun wakeSkippedAutomaticLater(context: Context, page: DownloadExecutionPumpPage) {
        if (page.waitsForWifi) WifiBoundDownloadWakeWorker.scheduleAll(context)
        if (page.waitsForSpace) {
            AutomaticDownloadSpace.hold(DownloadExecutionRoomStore.listQueuedAutomaticSongKeys(context))
            DownloadStorageRecoveryWorker.schedule(context)
        } else if (AutomaticDownloadSpace.heldSongKeys.value.isNotEmpty()) {
            // 停着的歌可能已经由用户改成手动下载，或者空间又够了
            val stillHeld = if (AutomaticDownloadSpace.isShort()) DownloadExecutionRoomStore.listQueuedAutomaticSongKeys(context) else emptySet()
            AutomaticDownloadSpace.hold(stillHeld)
        }
    }

    private class CandidateObservations {
        val operationIds = mutableSetOf<String>()
        val stableKeys = mutableSetOf<String>()
        var hasSchedulableRequest = false
        val pendingUidtGraceDeadlinesNs = linkedMapOf<String, Long>()
        var rowsFilteredAttempted = 0
        var rowsFilteredDuplicateOperation = 0
        var rowsFilteredStableKey = 0
        var rowsDeferredUidt = 0
    }

    private fun considerCandidate(
        context: Context,
        request: DownloadExecutionRequest,
        capacity: Int,
        attemptedOperationIds: Set<String>,
        attemptedStableKeys: Set<String>,
        observed: CandidateObservations,
        candidates: MutableList<DownloadExecutionRequest>
    ) {
        val graceDelayMs = pendingUidtGraceDelayMs(context, request)
        if (graceDelayMs > 0L) {
            // 即使同曲目的 replacement 已经尝试过，用户发起的数据传输任务 grace 仍需
            // 被记录，否则旧 predecessor 会让泵错误地提前收口
            observed.hasSchedulableRequest = true
            observed.rowsDeferredUidt++
            observed.pendingUidtGraceDeadlinesNs[request.operationId] =
                System.nanoTime() + graceDelayMs * 1_000_000L
            return
        }
        if (
            request.operationId in attemptedOperationIds
        ) {
            observed.rowsFilteredAttempted++
            return
        }
        if (!observed.operationIds.add(request.operationId)) {
            observed.rowsFilteredDuplicateOperation++
            return
        }
        if (request.song.stableKey() in attemptedStableKeys) {
            observed.rowsFilteredStableKey++
            return
        }
        if (
            candidates.size < capacity &&
                observed.stableKeys.add(request.song.stableKey())
        ) {
            observed.hasSchedulableRequest = true
            candidates += request
            val traceToken = DownloadOperationTrace.begin(
                operationId = request.operationId,
                attemptId = request.attemptId
            )
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.QUEUE_SELECTED
            )
        } else {
            observed.rowsFilteredStableKey++
        }
    }

    internal fun pendingUidtGraceDelayMs(
        context: Context,
        request: DownloadExecutionRequest
    ): Long {
        pendingUidtGraceDelayProvider?.invoke(context, request)?.let { delayMs ->
            return delayMs.coerceAtLeast(0L)
        }
        if (
            sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                !request.userInitiated
        ) {
            return 0L
        }
        return UidtDownloadJobService.pendingJobGraceRemainingMs(
            context = context,
            operationId = request.operationId
        )
    }
}

internal class DownloadExecutionHostPump(
    private val retryDeadlineWakeCoordinator: DownloadRetryDeadlineWakeCoordinator,
    private val candidateSelection: DownloadExecutionPumpSelection,
    private val transfers: DownloadExecutionTransferSlots,
    private val transferOwnership: DownloadExecutionTransferOwnership,
    private val scheduling: DownloadExecutionHostScheduling,
    private val runner: DownloadExecutionHostExecution
) {
    /** WorkManager、用户发起的数据传输任务 和进程内唤醒可能同时触发泵，统一串行读取和接管队列 */
    private val pumpMutex = Mutex()

    suspend fun pump(
        context: Context
    ): DownloadExecutionPumpResult = pumpMutex.withLock {
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            retryDeadlineWakeCoordinator.onPumpStarted()
            if (ForegroundDownloadWorker.isPumpBlocked(appContext)) {
                ForegroundDownloadWorker.logPumpBlocked(appContext, generation = null)
                return@withContext DownloadExecutionPumpResult.Completed
            }
            DownloadStartupTrace.markQueueReady()
            // 使用滑动窗口而不是批次屏障：某个慢 operation 收尾时，已经完成的
            // operation 立即释放位置并补入下一首，避免并行数在批次尾部降到 0
            supervisorScope {
                val pumpRun = PumpRun(appContext, this)
                pumpRun.run().also(pumpRun::logFinished)
            }
        }
    }

    private inner class PumpRun(
        private val appContext: Context,
        private val scope: CoroutineScope
    ) {
        var completedOperations = 0
        // 旧实现每轮最多执行 PUMP_MAX_BATCHES_PER_RUN 个完整窗口。
        // 滑动窗口按单个完成计数，保持同等上限，避免大队列被过早切成
        // 多次 WorkManager pump 并重复扫描已读页面
        val maxCompletedOperations = PUMP_MAX_BATCHES_PER_RUN *
            scheduling.configuredDispatchWindow(appContext)
        var sawRetry = false
        // 失败必须先阻止补位，再释放传输槽位，不能等待 select 消费完成事件
        val recoveryRequired = AtomicBoolean(false)
        val pendingUidtGraceDeadlinesNs = linkedMapOf<String, Long>()
        val reconsideredUidtOperationIds = mutableSetOf<String>()
        val pendingUidtOperationIds = mutableSetOf<String>()
        var queueExhausted = false
        var lastSelection: PumpCandidateSelection? = null
        var nextRetryAtMs: Long? = null
        val deferredTransferOperationIds = mutableSetOf<String>()
        val attemptedOperationIds = mutableSetOf<String>()
        val attemptedStableKeys = mutableSetOf<String>()
        var pumpCursor: DownloadExecutionPumpCursor? = null
        var pumpPendingPage: PumpPendingPage? = null
        var blockedLaneProbeUsed = false
        // Core Commit 可能在 deferred 放入 transferRunning 前完成；
        // 先记住释放身份，插入时直接走 enrichment side channel
        val releasedBeforeTransferRegistration = mutableSetOf<String>()
        val transferRunning = linkedMapOf<String, Deferred<DownloadExecutionResult>>()
        val sideChannelRunning = linkedMapOf<String, Deferred<DownloadExecutionResult>>()
        suspend fun run(): DownloadExecutionPumpResult {
            while (completedOperations < maxCompletedOperations) {
                if (recoveryRequired.get()) {
                    queueExhausted = true
                    pumpPendingPage = null
                }
                if (
                    ForegroundDownloadWorker.isPumpBlocked(appContext) &&
                        transferRunning.isEmpty() && sideChannelRunning.isEmpty()
                ) {
                    return DownloadExecutionPumpResult.Completed
                }
                reconsiderExpiredUidtJobs()
                fillTransferWindow()
                if (transferRunning.isNotEmpty() || sideChannelRunning.isNotEmpty()) {
                    val completed = awaitProgress() ?: continue
                    if (!recordProgress(completed)) continue
                    if (transferRunning.isNotEmpty() || sideChannelRunning.isNotEmpty()) continue
                    finishAfterProgress()?.let { return it }
                } else {
                    finishWithoutActiveExecution()?.let { return it }
                }
            }
            return DownloadExecutionPumpResult.ContinueSoon
        }

        fun logFinished(result: DownloadExecutionPumpResult) {
            NPLogger.d(
                "NERI-DownloadHost",
                "下载泵本轮结束: result=$result, attempted=${attemptedOperationIds.size}, " +
                    "completed=$completedOperations, sawRetry=$sawRetry, " +
                    "slotDeferred=${deferredTransferOperationIds.size}, " +
                    "uidtPending=${pendingUidtOperationIds.size}, queueExhausted=$queueExhausted, " +
                    "nextRetryInMs=${nextRetryAtMs?.let { it - System.currentTimeMillis() }}"
            )
        }

        private fun remainingUidtGraceDelayMs(): Long? {
            val deadlineNs = pendingUidtGraceDeadlinesNs.values.minOrNull() ?: return null
            val remainingNs = deadlineNs - System.nanoTime()
            return if (remainingNs <= 0L) 0L else (remainingNs / 1_000_000L).coerceAtLeast(1L)
        }

        private fun reconsiderExpiredUidtJobs() {
            if (
                !recoveryRequired.get() && pendingUidtGraceDeadlinesNs.isNotEmpty() &&
                    transfers.transferLaneOccupancy(appContext) < scheduling.configuredDispatchWindow(appContext)
            ) {
                val nowNs = System.nanoTime()
                val expiredOperationIds = pendingUidtGraceDeadlinesNs
                    .filterValues { deadlineNs -> deadlineNs <= nowNs }
                    .keys
                if (expiredOperationIds.isNotEmpty()) {
                    // 到期项可能已在游标之前，有空位就重读队首，不等待其它慢任务收尾
                    expiredOperationIds.forEach(pendingUidtGraceDeadlinesNs::remove)
                    reconsideredUidtOperationIds += expiredOperationIds
                    pumpCursor = null
                    pumpPendingPage = null
                    queueExhausted = false
                }
            }
        }

        private suspend fun fillTransferWindow() {
            // 每次只填满当前剩余容量。collectPumpCandidates 会保留页内
            // 未选中的请求，因此下一轮不会跳过任何 durable operation
            while (!queueExhausted && !recoveryRequired.get()) {
                // 网络 permit 严格限制真实传输数；这里使用带少量预热名额的
                // 调度窗口，让源解析和文件准备不会挤占用户配置的传输槽位
                val configuredCapacity = scheduling.configuredDispatchWindow(appContext)
                val occupancy = transfers.transferLaneOccupancy(appContext)
                if (recoveryRequired.get()) {
                    queueExhausted = true
                    pumpPendingPage = null
                    break
                }
                val laneHasCapacity = occupancy < configuredCapacity
                val mayProbeBlockedLane = !laneHasCapacity &&
                    !blockedLaneProbeUsed &&
                    transferRunning.isEmpty() &&
                    sideChannelRunning.isEmpty()
                if (!laneHasCapacity && !mayProbeBlockedLane) break
                if (mayProbeBlockedLane) blockedLaneProbeUsed = true
                // 槽位已满时仍探测一页，才能把“有 durable 请求但被外部
                // 用户发起的数据传输任务 占位”区分为暂缓，而不是错误地收敛成 Completed
                val capacity = (configuredCapacity - occupancy).coerceAtLeast(1)
                val selection = candidateSelection.collectPumpCandidates(
                    context = appContext,
                    capacity = capacity,
                    attemptedOperationIds = attemptedOperationIds,
                    attemptedStableKeys = attemptedStableKeys,
                    afterCursor = pumpCursor,
                    pendingPage = pumpPendingPage
                )
                lastSelection = selection
                selection.pendingUidtGraceDeadlinesNs.forEach { (operationId, deadlineNs) ->
                    pendingUidtOperationIds += operationId
                    // 同一项每轮只做一次到期补偿，异常反复 grace 交给有界 successor
                    if (operationId !in reconsideredUidtOperationIds) {
                        pendingUidtGraceDeadlinesNs.putIfAbsent(operationId, deadlineNs)
                    }
                }
                selection.requests.forEach { request ->
                    pendingUidtOperationIds.remove(request.operationId)
                    pendingUidtGraceDeadlinesNs.remove(request.operationId)
                }
                // 只消费缓存页时没有新的截止时间，已知的那个要留着，否则到期后没人唤醒
                selection.nextRetryAtMs?.let { deadlineMs ->
                    nextRetryAtMs = nextRetryAtMs?.coerceAtMost(deadlineMs) ?: deadlineMs
                }
                pumpCursor = selection.nextCursor
                pumpPendingPage = selection.pendingPage
                if (selection.requests.isEmpty()) {
                    if (selection.exhausted) queueExhausted = true
                    break
                }
                val attemptedBefore = attemptedOperationIds.size
                selection.requests.forEach { request -> launchCandidate(request, configuredCapacity) }
                if (selection.exhausted && deferredTransferOperationIds.isEmpty()) {
                    queueExhausted = true
                }
                if (
                    deferredTransferOperationIds.isNotEmpty() &&
                        transferRunning.isEmpty() &&
                        sideChannelRunning.isEmpty()
                ) {
                    break
                }
                // 选中的歌都在别处下载，马上再查也是同样的结果，等手上的任务有进展再补位
                if (attemptedOperationIds.size == attemptedBefore) break
            }
        }

        private suspend fun launchCandidate(request: DownloadExecutionRequest, configuredCapacity: Int) {
            if (recoveryRequired.get()) {
                queueExhausted = true
                pumpPendingPage = null
                return
            }
            // 按持久顺序领取后再并发执行，避免协程启动次序反过来决定队列次序
            if (!scheduling.tryAcquireHostAdmissionSuspending(
                    appContext, request.operationId, configuredCapacity
                )
            ) {
                deferredTransferOperationIds += request.operationId
                queueExhausted = true
                return
            }
            if (recoveryRequired.get()) {
                scheduling.releaseHandoffAdmissionIfIdle(appContext, request.operationId)
                queueExhausted = true
                pumpPendingPage = null
                return
            }
            val reservationToken = transfers.reserveTransferSlot(
                operationId = request.operationId,
                attemptId = request.attemptId,
                capacity = configuredCapacity
            ) ?: run {
                scheduling.releaseHandoffAdmissionIfIdle(appContext, request.operationId)
                // 外部 用户发起的数据传输任务/Worker 可能在候选扫描后先占满槽位。不要
                // 把这首标记成已尝试，否则槽位释放后本轮无法补位；
                // 同时回退到有界 successor，避免空转 WorkManager
                // worker 持续以毫秒级间隔互相接力
                deferredTransferOperationIds += request.operationId
                queueExhausted = false
                // 从队首重读：本轮开始过的会被滤掉，别处下完的不再出现，后面几页也不会漏
                pumpCursor = null
                pumpPendingPage = null
                return
            }
            if (recoveryRequired.get()) {
                transfers.releaseTransferReservation(
                    operationId = request.operationId,
                    reservationToken = reservationToken
                )
                scheduling.releaseHandoffAdmissionIfIdle(appContext, request.operationId)
                queueExhausted = true
                pumpPendingPage = null
                return
            }
            deferredTransferOperationIds.remove(request.operationId)
            attemptedOperationIds += request.operationId
            attemptedStableKeys += request.song.stableKey()
            val execution = scope.async(Dispatchers.IO) {
                executePumpCandidateIsolated(request.operationId) {
                    InProcessTransfers.track {
                        runner.executeWithRecoveryObserver(appContext, request.operationId) {
                            recoveryRequired.set(true)
                        }
                    }.also { result ->
                        if (requiresPumpRetry(result)) recoveryRequired.set(true)
                    }
                }
            }
            // Worker 被停止时协程可能还没开始就已取消，写在协程里的 finally 不会执行
            execution.invokeOnCompletion {
                transfers.releaseTransferReservation(
                    operationId = request.operationId,
                    reservationToken = reservationToken
                )
            }
            if (releasedBeforeTransferRegistration.remove(request.operationId)) {
                sideChannelRunning[request.operationId] = execution
            } else {
                transferRunning[request.operationId] = execution
            }
        }

        private suspend fun awaitProgress(): Any? {
            val graceDelayMs = remainingUidtGraceDelayMs()?.takeIf {
                !recoveryRequired.get() &&
                    transfers.transferLaneOccupancy(appContext) < scheduling.configuredDispatchWindow(appContext)
            }
            return if (graceDelayMs != null) {
                withTimeoutOrNull(graceDelayMs.milliseconds) { awaitCompletionOrRelease() }
            } else {
                awaitCompletionOrRelease()
            }
        }

        private suspend fun awaitCompletionOrRelease(): Any {
            // 任一 operation 完成就继续填充窗口，不等待同一轮其它慢任务
            return select {
                transferRunning.forEach { (operationId, execution) ->
                    execution.onAwait { result ->
                        PumpExecutionCompletion(
                            operationId = operationId,
                            execution = execution,
                            result = result
                        )
                    }
                }
                sideChannelRunning.forEach { (operationId, execution) ->
                    execution.onAwait { result ->
                        PumpExecutionCompletion(
                            operationId = operationId,
                            execution = execution,
                            result = result
                        )
                    }
                }
                transferOwnership.onTransferRelease { operationId ->
                    PumpTransferRelease(
                        transferOwnership.drainTransferReleaseOperationIds(operationId)
                    )
                }
            }
        }

        private fun recordProgress(completed: Any): Boolean {
            when (completed) {
                is PumpTransferRelease -> {
                    // Core Commit 释放 transfer lane 后，把 execute deferred
                    // 移到 enrichment side channel，不再把它当作传输中的任务
                    completed.operationIds.forEach { operationId ->
                        transferRunning.remove(operationId)?.let { execution ->
                            sideChannelRunning[operationId] = execution
                        } ?: releasedBeforeTransferRegistration.add(operationId)
                    }
                    return false
                }

                is PumpExecutionCompletion -> {
                    val removed = when {
                        transferRunning[completed.operationId] === completed.execution -> {
                            transferRunning.remove(completed.operationId)
                        }
                        sideChannelRunning[completed.operationId] === completed.execution -> {
                            sideChannelRunning.remove(completed.operationId)
                        }
                        else -> null
                    }
                    if (removed == null) return false
                    completedOperations++
                    // 重试次数用尽的任务会改报为已失效，但它同样让本轮停止补位，后面的歌要靠下一轮继续
                    sawRetry = sawRetry || requiresPumpRetry(completed.result) || recoveryRequired.get()
                    if (requiresPumpRetry(completed.result)) {
                        // 失败后结束当前读取轮次，下次从恢复队首重读，不能继续消费旧页面
                        queueExhausted = true
                        pumpPendingPage = null
                    }
                }
            }
            return true
        }

        private suspend fun finishAfterProgress(): DownloadExecutionPumpResult? {
            val selection = lastSelection
            val remainingGraceDelayMs = remainingUidtGraceDelayMs()
            if (queueExhausted && remainingGraceDelayMs != null &&
                !recoveryRequired.get()
            ) {
                delay(remainingGraceDelayMs.milliseconds)
                return null
            }
            if (queueExhausted) {
                val retryWakeResult = nextRetryAtMs?.let { deadlineMs ->
                    retryDeadlineWakeCoordinator.schedule(appContext, deadlineMs)
                }
                if (
                    retryWakeResult == DownloadRetryDeadlineWakeCoordinator.ScheduleResult.FAILED
                ) {
                    return DownloadExecutionPumpResult.Retry
                }
                if (deferredTransferOperationIds.isNotEmpty() ||
                    !sawRetry && pendingUidtOperationIds.isNotEmpty()
                ) {
                    // 这是槽位竞争而不是网络/传输失败，使用短唤醒让释放后的
                    // 补位不必等待常规重试窗口
                    return DownloadExecutionPumpResult.ContinueAfterContention
                }
                return if (sawRetry) {
                    DownloadExecutionPumpResult.ContinueAfterRetry
                } else if (selection?.hasSchedulableRequest == true &&
                    selection.requests.isEmpty()
                ) {
                    // durable 行仍在队列中，但本轮已尝试过或正在 用户发起的数据传输任务
                    // grace 中，短唤醒即可，不能触发系统长 backoff
                    if (pendingUidtOperationIds.isNotEmpty()) {
                        DownloadExecutionPumpResult.ContinueAfterContention
                    } else {
                        DownloadExecutionPumpResult.ContinueSoon
                    }
                } else {
                    DownloadExecutionPumpResult.Completed
                }
            }
            return null
        }

        private suspend fun finishWithoutActiveExecution(): DownloadExecutionPumpResult? {
            val selection = lastSelection
            val graceDelayMs = remainingUidtGraceDelayMs()?.takeIf {
                !recoveryRequired.get() &&
                    transfers.transferLaneOccupancy(appContext) < scheduling.configuredDispatchWindow(appContext)
            }
            if (graceDelayMs != null) {
                delay(graceDelayMs.milliseconds)
                return null
            }
            if (selection?.hasSchedulableRequest != true) {
                val retryWakeResult = nextRetryAtMs?.let { deadlineMs ->
                    retryDeadlineWakeCoordinator.schedule(appContext, deadlineMs)
                }
                if (
                    retryWakeResult == DownloadRetryDeadlineWakeCoordinator.ScheduleResult.FAILED
                ) {
                    return DownloadExecutionPumpResult.Retry
                }
                if (deferredTransferOperationIds.isNotEmpty() ||
                    !sawRetry && pendingUidtOperationIds.isNotEmpty()
                ) {
                    return DownloadExecutionPumpResult.ContinueAfterContention
                }
                return if (sawRetry) {
                    DownloadExecutionPumpResult.ContinueAfterRetry
                } else {
                    DownloadExecutionPumpResult.Completed
                }
            }
            return if (deferredTransferOperationIds.isNotEmpty()) {
                DownloadExecutionPumpResult.ContinueAfterContention
            } else if (sawRetry) {
                DownloadExecutionPumpResult.ContinueAfterRetry
            } else {
                if (pendingUidtOperationIds.isNotEmpty()) {
                    DownloadExecutionPumpResult.ContinueAfterContention
                } else {
                    DownloadExecutionPumpResult.ContinueSoon
                }
            }
        }
    }
}
