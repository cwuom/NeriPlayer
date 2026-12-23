package moe.ouom.neriplayer.core.download.execution.worker

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.download.wiring.AudioDownloadManagerExecutionHostPort
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.core.download.execution.notification.DOWNLOAD_EXECUTION_NOTIFICATION_ID
import moe.ouom.neriplayer.core.download.execution.notification.DownloadExecutionNotificationController
import moe.ouom.neriplayer.core.download.execution.notification.LEGACY_FOREGROUND_NOTIFICATION_MIN
import moe.ouom.neriplayer.core.download.execution.notification.LEGACY_UIDT_NOTIFICATION_MAX
import moe.ouom.neriplayer.core.download.execution.notification.buildDownloadExecutionNotification
import moe.ouom.neriplayer.core.download.execution.uidt.UIDT_SHARED_PUMP_GRACE_MS
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.common.logging.NPLogger
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/** translates WorkManager events to the shared download host */
class ForegroundDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val rawOperationId = inputData.getString(OPERATION_ID_KEY)
        val operationId = rawOperationId?.let(::normalizeDownloadOperationId)
        if (rawOperationId != null && operationId == null) {
            return@withContext Result.failure()
        }
        currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                operationId?.let(AudioDownloadManagerExecutionHostPort::pauseOperationDownloadForExecutionHost)
            }
        }
        if (
            shouldRetireLegacyPerOperationWork(
                hasOperationId = operationId != null,
                sdkInt = Build.VERSION.SDK_INT
            )
        ) {
            // API 34+ 已由 用户发起的数据传输任务 和共享泵接管，旧版 per-operation Work 只能退出
            return@withContext Result.success()
        }
        val executionId = operationId ?: PUMP_OPERATION_ID
        val pumpGeneration = inputData.getLong(
            PUMP_GENERATION_KEY,
            LEGACY_PUMP_GENERATION
        )
        if (operationId == null && isPumpBlocked(applicationContext)) {
            pumpScheduleCoordinator.cancelUnclaimed(pumpGeneration)
            return@withContext Result.success().also { logPumpBlocked(applicationContext, pumpGeneration) }
        }
        if (operationId == null && !pumpScheduleCoordinator.claimWorker(pumpGeneration)) {
            keepImmediatePumpInForeground(pumpGeneration)
            return@withContext Result.success()
        }
        if (operationId == null && isPumpBlocked(applicationContext)) {
            markPumpFinished(
                context = applicationContext,
                generation = pumpGeneration,
                workWillRetry = false
            )
            return@withContext Result.success().also { logPumpBlocked(applicationContext, pumpGeneration) }
        }
        var enteredHostExecution = false
        val notificationOwner = "worker:${getId()}"
        var notificationAcquired = false
        try {
            DownloadExecutionNotificationController.acquire(
                context = applicationContext,
                owner = notificationOwner
            )
            notificationAcquired = true
            setForegroundIfAllowed(createForegroundInfo(applicationContext, executionId))
            enteredHostExecution = true
            if (operationId == null) {
                val pumpResult = DownloadExecutionHosts.pump(applicationContext)
                val workerResult = pumpResult.toWorkerResult()
                markPumpFinished(
                    context = applicationContext,
                    generation = pumpGeneration,
                    workWillRetry = pumpResult == DownloadExecutionPumpResult.Retry,
                    continueSoon = pumpResult == DownloadExecutionPumpResult.ContinueSoon,
                    continueAfterContention =
                        pumpResult == DownloadExecutionPumpResult.ContinueAfterContention,
                    continueAfterRetry =
                        pumpResult == DownloadExecutionPumpResult.ContinueAfterRetry
                )
                return@withContext workerResult
            }
            DownloadExecutionHosts.default.execute(applicationContext, operationId)
        } catch (cancellation: CancellationException) {
            operationId?.let { normalizedId ->
                DownloadExecutionHosts.default.stop(
                    context = applicationContext,
                    operationId = normalizedId,
                    preventReschedule = false
                )
            }
            if (operationId == null) {
                markPumpFinished(
                    context = applicationContext,
                    generation = pumpGeneration,
                    workWillRetry = false,
                    continueAfterRetry = true
                )
            }
            throw cancellation.also { NPLogger.w("NERI-DownloadWorker", "下载 Worker 被系统停止: operationId=$executionId, generation=$pumpGeneration, stopReason=${stopReasonForLog()}, attempt=$runAttemptCount") }
        } catch (error: Throwable) {
            if (!enteredHostExecution && operationId != null) {
                DownloadExecutionHosts.releaseHandoffAdmissionIfIdle(
                    context = applicationContext,
                    operationId = operationId
                )
            }
            NPLogger.w(
                "NERI-DownloadWorker",
                "下载 Worker 执行异常: operationId=$executionId, error=${error.message}",
                error
            )
            if (operationId == null) {
                markPumpFinished(
                    context = applicationContext,
                    generation = pumpGeneration,
                    workWillRetry = true
                )
            }
            return@withContext Result.retry()
        } finally {
            if (notificationAcquired) {
                DownloadExecutionNotificationController.release(
                    context = applicationContext,
                    owner = notificationOwner
                )
            }
        }.toWorkerResult()
    }

    /**
     * 点下载时先由进程内泵立刻开工，这一代的 Worker 不接手传输，只替它占住前台
     * 否则退到后台后进程会被冻结或回收，整批下载停在原地
     */
    private suspend fun keepImmediatePumpInForeground(generation: Long) {
        if (!pumpScheduleCoordinator.needsForegroundGuard(generation) { hasTransferJob() }) return
        val owner = "guard:$id"
        DownloadExecutionNotificationController.acquire(applicationContext, owner)
        try {
            setForegroundIfAllowed(createForegroundInfo(applicationContext, PUMP_OPERATION_ID))
            pumpScheduleCoordinator.awaitImmediateRelease(generation)
        } finally {
            DownloadExecutionNotificationController.release(applicationContext, owner)
        }
    }

    private fun hasTransferJob(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            UidtDownloadJobService.hasAnyJob(applicationContext)

    companion object {
        internal const val OPERATION_ID_KEY = "operation_id"
        internal const val PUMP_WORK_NAME = "download_execution_pump"
        internal const val PUMP_OPERATION_ID = "download-pump"
        internal const val PUMP_GENERATION_KEY = "pump_generation"
        private const val PUMP_WORK_TAG = "download_execution_pump"
        private const val PUMP_RETRY_BACKOFF_MS = 10_000L
        private const val PUMP_ENQUEUE_RETRY_DELAY_MS = 10_000L
        private const val PUMP_OPERATION_RETRY_DELAY_MS = 1_000L
        private const val LEGACY_PUMP_GENERATION = 0L
        private val PUMP_SUCCESSOR_WORK_POLICY = ExistingWorkPolicy.APPEND_OR_REPLACE
        private const val WORK_NAME_PREFIX = "download_execution_"
        private const val WORK_TAG_PREFIX = "download_execution_operation_"
        private const val ALL_DOWNLOAD_WORK_TAG = "download_execution_all"
        internal val fallbackExistingWorkPolicy = ExistingWorkPolicy.KEEP
        internal val pumpExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
        private val pumpScheduleCoordinator = DownloadPumpScheduleCoordinator(
            lock = downloadWorkSubmissionLock
        )
        private val pumpRetryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val pumpCallbackExecutor = Executor { runnable -> runnable.run() }

        fun schedule(
            context: Context,
            operationId: String
        ): Boolean {
            normalizeDownloadOperationId(operationId) ?: return false
            return schedulePump(context)
        }

        /** keeps compatibility with per-operation fallback work queued by older versions */
        /** 所有新下载共用一个持久泵，operation 载荷始终保存在 Room */
        internal fun schedulePump(
            context: Context,
            initialDelayMs: Long = 0L,
            requestSuccessorWhenBusy: Boolean = true
        ): Boolean {
            return schedulePumpWithPolicy(
                context = context,
                existingWorkPolicy = pumpExistingWorkPolicy,
                initialDelayMs = initialDelayMs,
                requestSuccessorWhenBusy = requestSuccessorWhenBusy
            )
        }

        private fun schedulePumpWithPolicy(
            context: Context,
            existingWorkPolicy: ExistingWorkPolicy,
            initialDelayMs: Long,
            requestSuccessorWhenBusy: Boolean = true
        ): Boolean {
            val appContext = context.applicationContext
            if (isPumpBlocked(appContext)) {
                logPumpBlocked(appContext, generation = null)
                return false
            }
            val generation = pumpScheduleCoordinator.request(
                requestSuccessorWhenBusy = requestSuccessorWhenBusy,
                initialDelayMs = initialDelayMs
            ) ?: return true
            if (isPumpBlocked(appContext)) {
                pumpScheduleCoordinator.cancelUnclaimed(generation)
                return false
            }
            return enqueuePumpGeneration(
                context = appContext,
                generation = generation,
                existingWorkPolicy = existingWorkPolicy,
                initialDelayMs = initialDelayMs
            )
        }

        /** 预留同一个协调器代次，供进程内泵和持久 Worker 共同完成 */
        internal fun reservePumpGeneration(
            requestSuccessorWhenBusy: Boolean = true
        ): Long? {
            return pumpScheduleCoordinator.reserveImmediate(
                requestSuccessorWhenBusy = requestSuccessorWhenBusy
            )
        }

        /** 为已预留代次入队，入队失败仍由协调器保留有界重试入口 */
        internal fun schedulePumpGeneration(
            context: Context,
            generation: Long,
            existingWorkPolicy: ExistingWorkPolicy = pumpExistingWorkPolicy,
            initialDelayMs: Long = 0L
        ): Boolean {
            val appContext = context.applicationContext
            if (isPumpBlocked(appContext)) {
                pumpScheduleCoordinator.cancelUnclaimed(generation)
                return false
            }
            return enqueuePumpGeneration(
                context = appContext,
                generation = generation,
                existingWorkPolicy = existingWorkPolicy,
                initialDelayMs = initialDelayMs
            )
        }

        /** 进程内泵结束时必须提交同一代次，避免留下永久 active generation */
        internal fun completeImmediatePump(
            context: Context,
            generation: Long,
            result: DownloadExecutionPumpResult
        ) {
            // 进程内泵没有 WorkManager 的 retry 归属。即使同时入队的 Worker
            // 还未启动或随后入队失败，也必须释放当前代次并安排新的持久泵，
            // 否则 active generation 会永久挡住后续下载
            val completion = pumpScheduleCoordinator.completeImmediate(
                generation, result, successorDelayMsFor(result)
            )
            if (completion == DownloadPumpCompletion.COMPLETED_WITH_SUCCESSOR) {
                schedulePumpSuccessor(
                    context = context.applicationContext,
                    initialDelayMs = pumpScheduleCoordinator.takeSuccessorDelayMs(generation)
                )
            }
        }

        private fun enqueuePumpGeneration(
            context: Context,
            generation: Long,
            existingWorkPolicy: ExistingWorkPolicy,
            initialDelayMs: Long
        ): Boolean {
            val delayMs = initialDelayMs.coerceAtLeast(0L)
            return runCatching {
                val workManager = WorkManager.getInstance(context)
                val request = buildPumpRequest(initialDelayMs = delayMs, generation = generation)
                var submittedOperation: Operation? = null
                pumpScheduleCoordinator.submitWorkEnqueue(generation) {
                    submittedOperation = workManager.enqueueUniqueWork(
                        PUMP_WORK_NAME,
                        existingWorkPolicy,
                        request
                    )
                }
                submittedOperation?.let { operation ->
                    observePumpEnqueue(context, generation, operation)
                }
                true
            }.onFailure { error ->
                handlePumpEnqueueFailure(
                    context = context,
                    generation = generation,
                    error = error
                )
            }.getOrDefault(false)
        }

        internal fun isPumpBlocked(context: Context): Boolean {
            val appContext = context.applicationContext
            return PersistentDownloadClearFenceStore.isActive(appContext) ||
                ManagedDownloadDirectoryMutationFence.isActiveFast(appContext) ||
                ManagedDownloadMigrationWorker.hasPersistedMigrationRecoveryFast(appContext) ||
                PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
        }

        /** 泵不启动时下载只是停在等待中，界面看不出是哪道门没有打开 */
        internal fun logPumpBlocked(context: Context, generation: Long?) {
            val appContext = context.applicationContext
            NPLogger.d(
                "NERI-DownloadWorker",
                "下载泵暂不启动: generation=$generation, " +
                    "clearFence=${PersistentDownloadClearFenceStore.isActive(appContext)}, " +
                    "directoryMutation=${ManagedDownloadDirectoryMutationFence.isActiveFast(appContext)}, " +
                    "migrationPending=${ManagedDownloadMigrationWorker.hasPersistedMigrationRecoveryFast(appContext)}, " +
                    "deletePending=${PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)}"
            )
        }

        private fun markPumpFinished(
            context: Context,
            generation: Long,
            workWillRetry: Boolean,
            continueSoon: Boolean = false,
            continueAfterContention: Boolean = false,
            continueAfterRetry: Boolean = false
        ) {
            val shouldScheduleSuccessor = continueSoon || continueAfterContention ||
                continueAfterRetry
            val completionResult = when {
                continueAfterRetry -> DownloadExecutionPumpResult.ContinueAfterRetry
                continueAfterContention -> DownloadExecutionPumpResult.ContinueAfterContention
                continueSoon -> DownloadExecutionPumpResult.ContinueSoon
                else -> DownloadExecutionPumpResult.Completed
            }
            val completion = if (shouldScheduleSuccessor) {
                pumpScheduleCoordinator.completeWithSuccessor(
                    generation, successorDelayMsFor(completionResult)
                )
            } else {
                pumpScheduleCoordinator.complete(
                    generation = generation,
                    workWillRetry = workWillRetry
                )
            }
            if (completion == DownloadPumpCompletion.COMPLETED_WITH_SUCCESSOR) {
                schedulePumpSuccessor(
                    context = context,
                    initialDelayMs = pumpScheduleCoordinator.takeSuccessorDelayMs(generation)
                )
            }
        }

        internal fun successorDelayMsFor(result: DownloadExecutionPumpResult): Long {
            return when (result) {
                DownloadExecutionPumpResult.ContinueSoon,
                DownloadExecutionPumpResult.Completed -> 0L

                DownloadExecutionPumpResult.ContinueAfterContention ->
                    UIDT_SHARED_PUMP_GRACE_MS

                DownloadExecutionPumpResult.Retry,
                DownloadExecutionPumpResult.ContinueAfterRetry ->
                    PUMP_OPERATION_RETRY_DELAY_MS
            }
        }

        private fun schedulePumpSuccessor(
            context: Context,
            initialDelayMs: Long = 0L
        ): Boolean {
            return schedulePumpWithPolicy(
                context = context,
                existingWorkPolicy = PUMP_SUCCESSOR_WORK_POLICY,
                initialDelayMs = initialDelayMs
            )
        }

        private fun observePumpEnqueue(
            context: Context,
            generation: Long,
            operation: Operation
        ) {
            operation.result.addListener(
                Runnable {
                    val error = runCatching { operation.result.get() }.exceptionOrNull()
                        ?: return@Runnable
                    handlePumpEnqueueFailure(
                        context = context,
                        generation = generation,
                        error = error
                    )
                },
                pumpCallbackExecutor
            )
        }

        private fun handlePumpEnqueueFailure(
            context: Context,
            generation: Long,
            error: Throwable
        ) {
            if (!pumpScheduleCoordinator.failEnqueue(generation)) {
                return
            }
            NPLogger.w(
                "NERI-DownloadWorker",
                "全局下载泵调度失败，保留 Room operation 等待恢复: ${error.message}",
                error
            )
            pumpRetryScope.launch {
                delay(PUMP_ENQUEUE_RETRY_DELAY_MS.milliseconds)
                if (pumpScheduleCoordinator.canRetry(generation)) {
                    schedulePump(context)
                }
            }
        }

        fun cancel(
            context: Context,
            operationId: String
        ) {
            val normalizedId = normalizeDownloadOperationId(operationId) ?: return
            runCatching {
                val workManager = WorkManager.getInstance(context.applicationContext)
                workManager.cancelUniqueWork(uniqueWorkName(normalizedId))
                workManager.cancelUniqueWork(fallbackWorkName(normalizedId))
            }.logFallback("NERI-DownloadWorker") { "取消旧版下载 Work 失败: operationId=$normalizedId" }
        }

        fun cancelAll(
            context: Context,
            operationIds: Collection<String>
        ) {
            val normalizedIds = operationIds.mapNotNull(::normalizeDownloadOperationId).toSet()
            if (normalizedIds.isEmpty()) return
            runCatching {
                val workManager = WorkManager.getInstance(context.applicationContext)
                normalizedIds.forEach { operationId ->
                    workManager.cancelUniqueWork(uniqueWorkName(operationId))
                    workManager.cancelUniqueWork(fallbackWorkName(operationId))
                }
            }.logFallback("NERI-DownloadWorker") { "批量取消旧版下载 Work 失败: count=${normalizedIds.size}" }
        }

        fun cancelAllOwned(context: Context): Operation? {
            val workManager = runCatching {
                WorkManager.getInstance(context.applicationContext)
            }.logFallback("NERI-DownloadWorker") { "取消全部下载 Work 时 WorkManager 不可用" }.getOrNull()
            val postCoreCoordinator = PostCoreDownloadRecoveryWorker.scheduleCoordinator
            val storageCoordinator = DownloadStorageRecoveryWorker.scheduleCoordinator
            return pumpScheduleCoordinator.invalidateAndSubmitCancellation {
                postCoreCoordinator.invalidate()
                storageCoordinator.invalidate()
                runCatching {
                    workManager?.cancelAllWorkByTag(ALL_DOWNLOAD_WORK_TAG)
                }.logFallback("NERI-DownloadWorker") { "取消全部下载 Work 失败" }.getOrNull()
            }
        }

        internal fun cancelFallback(
            context: Context,
            operationId: String
        ) {
            val normalizedId = normalizeDownloadOperationId(operationId) ?: return
            runCatching {
                val workManager = WorkManager.getInstance(context.applicationContext)
                workManager.cancelUniqueWork(uniqueWorkName(normalizedId))
                workManager.cancelUniqueWork(fallbackWorkName(normalizedId))
            }.logFallback("NERI-DownloadWorker") { "取消后备下载 Work 失败: operationId=$normalizedId" }
        }

        internal fun buildRequest(operationId: String): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<ForegroundDownloadWorker>()
                .setInputData(workDataOf(OPERATION_ID_KEY to operationId))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag(WORK_TAG_PREFIX + operationId)
                .addTag(ALL_DOWNLOAD_WORK_TAG)
                .build()
        }

        internal fun buildFallbackRequest(operationId: String): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<ForegroundDownloadWorker>()
                .setInitialDelay(UIDT_START_GRACE_MS, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(OPERATION_ID_KEY to operationId))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag(WORK_TAG_PREFIX + "fallback_" + operationId)
                .addTag(ALL_DOWNLOAD_WORK_TAG)
                .build()
        }

        internal fun buildPumpRequest(
            initialDelayMs: Long = 0L,
            generation: Long = LEGACY_PUMP_GENERATION
        ): OneTimeWorkRequest {
            val builder = OneTimeWorkRequestBuilder<ForegroundDownloadWorker>()
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    PUMP_RETRY_BACKOFF_MS,
                    TimeUnit.MILLISECONDS
                )
                .setInputData(workDataOf(PUMP_GENERATION_KEY to generation))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag(PUMP_WORK_TAG)
                .addTag(ALL_DOWNLOAD_WORK_TAG)
            if (initialDelayMs > 0L) {
                builder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            }
            return builder.build()
        }

        internal fun uniqueWorkName(operationId: String): String {
            return WORK_NAME_PREFIX + operationId
        }

        internal fun fallbackWorkName(operationId: String): String {
            return WORK_NAME_PREFIX + "fallback_" + operationId
        }

        private const val UIDT_START_GRACE_MS = 250L
    }
}

internal fun shouldRetireLegacyPerOperationWork(
    hasOperationId: Boolean,
    sdkInt: Int
): Boolean {
    return hasOperationId && sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}

internal fun shouldRouteFallbackToSharedPump(sdkInt: Int): Boolean {
    return sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}

internal enum class DownloadPumpCompletion {
    IGNORED,
    CONTINUING_IMMEDIATE,
    RETRYING,
    COMPLETED,
    COMPLETED_WITH_SUCCESSOR
}

// 三种 Worker 共用取消 tag，登记状态和系统提交也必须共用同一个短锁
internal val downloadWorkSubmissionLock = Any()

/** keeps stale WorkManager callbacks from changing a newer pump request */
internal class DownloadPumpScheduleCoordinator(
    private val lock: Any = Any(),
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var latestGeneration = 0L
    private var activeGeneration: Long? = null
    private var claimedGeneration: Long? = null
    /** 进程内泵完成后仍保护重试代次，直到 Worker 真正接管 */
    private var immediateGeneration: Long? = null
    /** 进程内泵完成后仍在 WorkManager 队列中的同一代次 */
    private var queuedGeneration: Long? = null
    /** Worker 已观察到进程内 owner，进程内 owner 退出后必须重新交接一代 */
    private var workerObservedImmediateGeneration: Long? = null
    private var successorRequestedAtMs: Long? = null
    private var completedSuccessor: Pair<Long, Long>? = null

    fun request(
        requestSuccessorWhenBusy: Boolean = true,
        initialDelayMs: Long = 0L
    ): Long? = synchronized(lock) {
        if (activeGeneration != null) {
            if (requestSuccessorWhenBusy) {
                requestSuccessorLocked(initialDelayMs)
            }
            return@synchronized null
        }
        if (queuedGeneration != null) {
            if (requestSuccessorWhenBusy) {
                requestSuccessorLocked(initialDelayMs)
            }
            return@synchronized null
        }
        latestGeneration += 1L
        latestGeneration.also { generation ->
            activeGeneration = generation
            claimedGeneration = null
        }
    }

    fun reserveImmediate(requestSuccessorWhenBusy: Boolean = true): Long? = synchronized(lock) {
        // 已入队但尚未启动的持久 Worker 不占用执行权，前台恢复可以接管同一代
        val queued = queuedGeneration
        if (queued != null && activeGeneration == queued && claimedGeneration == null) {
            claimedGeneration = queued
            immediateGeneration = queued
            return@synchronized queued
        }
        val generation = request(
            requestSuccessorWhenBusy = requestSuccessorWhenBusy
        ) ?: return@synchronized null
        claimedGeneration = generation
        immediateGeneration = generation
        generation
    }

    fun isImmediateOwner(generation: Long): Boolean = synchronized(lock) {
        activeGeneration == generation && claimedGeneration == generation &&
            immediateGeneration == generation
    }

    fun claimWorker(generation: Long): Boolean = synchronized(lock) {
        if (generation < latestGeneration) {
            return@synchronized false
        }
        // 进程内泵仍持有同一代次时，Worker 只是观察到已入队，不能先清掉
        // queued 标记。否则进程内泵结束时会误以为没有持久 owner，再追加
        // successor，形成 WorkManager 快速自旋。
        if (activeGeneration == generation && claimedGeneration == generation) {
            if (immediateGeneration == generation) {
                workerObservedImmediateGeneration = generation
            }
            return@synchronized false
        }
        if (queuedGeneration == generation) {
            queuedGeneration = null
        }
        when (activeGeneration) {
            generation -> {
                // 进程内泵的重试代次可以由持久 Worker 接管，接管后
                // 异步 enqueue 回调不能再把运行中的 Worker 清掉
                immediateGeneration = null
                claimedGeneration = generation
                workerObservedImmediateGeneration = null
                true
            }
            null -> {
                latestGeneration = generation
                activeGeneration = generation
                claimedGeneration = generation
                immediateGeneration = null
                workerObservedImmediateGeneration = null
                true
            }

            else -> false
        }
    }

    /** 在调用 WorkManager 前登记队列，避免进程内泵结束后的唤醒重复入队 */
    fun markWorkEnqueueStarted(generation: Long): Boolean = synchronized(lock) {
        if (activeGeneration != generation || queuedGeneration != null) {
            return@synchronized false
        }
        queuedGeneration = generation
        true
    }

    fun submitWorkEnqueue(generation: Long, submit: () -> Unit): Boolean = synchronized(lock) {
        if (!markWorkEnqueueStarted(generation)) return@synchronized false
        // 这里只提交 WorkManager 操作，不能在锁内等待完成或注册完成回调
        submit()
        true
    }

    fun <T> invalidateAndSubmitCancellation(submit: () -> T): T = synchronized(lock) {
        invalidate()
        submit()
    }

    fun complete(
        generation: Long,
        workWillRetry: Boolean
    ): DownloadPumpCompletion = synchronized(lock) {
        if (activeGeneration != generation) {
            return@synchronized DownloadPumpCompletion.IGNORED
        }
        claimedGeneration = null
        if (workWillRetry) {
            // 退避中的 Worker 已释放执行权，手动继续可以接管同一代次
            queuedGeneration = generation
            return@synchronized DownloadPumpCompletion.RETRYING
        }
        immediateGeneration = null
        activeGeneration = null
        if (successorRequestedAtMs != null) {
            completeSuccessorLocked(generation)
        } else {
            DownloadPumpCompletion.COMPLETED
        }
    }

    fun completeWithSuccessor(
        generation: Long,
        initialDelayMs: Long = 0L
    ): DownloadPumpCompletion = synchronized(lock) {
        if (activeGeneration != generation) {
            return@synchronized DownloadPumpCompletion.IGNORED
        }
        claimedGeneration = null
        immediateGeneration = null
        // 当前 worker 只是遇到 用户发起的数据传输任务/并行 host 竞争，不属于真实失败。
        // 释放本代并把运行期间的新请求折叠进一个短延迟 successor。
        activeGeneration = null
        requestSuccessorLocked(initialDelayMs)
        completeSuccessorLocked(generation)
    }

    fun completeImmediate(
        generation: Long,
        result: DownloadExecutionPumpResult,
        initialDelayMs: Long = 0L,
        keepImmediateForSuccessor: Boolean = false
    ): DownloadPumpCompletion {
        return synchronized(lock) {
            if (activeGeneration != generation) {
                return@synchronized DownloadPumpCompletion.IGNORED
            }
            if (keepImmediateForSuccessor && isImmediateOwner(generation) &&
                successorRequestedAtMs != null
            ) {
                successorRequestedAtMs = null
                return@synchronized DownloadPumpCompletion.CONTINUING_IMMEDIATE
            }
            // 同一代次已经有持久 Worker 兜底时，不能在进程内泵结束时再追加
            // successor。Worker 会接管这一代，随后按 successorRequested 决定是否续跑。
            if (queuedGeneration == generation) {
                claimedGeneration = null
                immediateGeneration = null
                if (workerObservedImmediateGeneration == generation) {
                    workerObservedImmediateGeneration = null
                    queuedGeneration = null
                    activeGeneration = null
                    if (result != DownloadExecutionPumpResult.Completed) {
                        requestSuccessorLocked(initialDelayMs)
                    }
                    val shouldScheduleSuccessor = successorRequestedAtMs != null
                    return@synchronized if (shouldScheduleSuccessor) {
                        completeSuccessorLocked(generation)
                    } else {
                        DownloadPumpCompletion.COMPLETED
                    }
                }
                return@synchronized DownloadPumpCompletion.COMPLETED
            }
            claimedGeneration = null
            immediateGeneration = null
            workerObservedImmediateGeneration = null
            activeGeneration = null
            if (result == DownloadExecutionPumpResult.Completed) {
                if (successorRequestedAtMs != null) {
                    completeSuccessorLocked(generation)
                } else {
                    DownloadPumpCompletion.COMPLETED
                }
            } else {
                // 进程内泵没有可依赖的 WorkManager retry owner，所有非完成结果
                // 都必须释放当前代次并交给新的持久 successor
                requestSuccessorLocked(initialDelayMs)
                completeSuccessorLocked(generation)
            }
        }
    }

    fun failEnqueue(generation: Long): Boolean = synchronized(lock) {
        if (activeGeneration != generation) {
            return@synchronized false
        }
        queuedGeneration = null
        workerObservedImmediateGeneration = null
        // enqueue 的异步失败回调可能晚于进程内泵或 Worker 的 claim。
        // 这两种 owner 都必须自行提交完成结果，不能由回调释放代次
        if (claimedGeneration == generation || immediateGeneration == generation) {
            return@synchronized false
        }
        claimedGeneration = null
        immediateGeneration = null
        activeGeneration = null
        successorRequestedAtMs = null
        true
    }

    fun canRetry(generation: Long): Boolean = synchronized(lock) {
        activeGeneration == null && latestGeneration == generation
    }

    fun cancelUnclaimed(generation: Long): Boolean = synchronized(lock) {
        if (activeGeneration != generation || claimedGeneration == generation) {
            return@synchronized false
        }
        queuedGeneration = null
        workerObservedImmediateGeneration = null
        immediateGeneration = null
        activeGeneration = null
        successorRequestedAtMs = null
        true
    }

    fun invalidate() = synchronized(lock) {
        latestGeneration += 1L
        activeGeneration = null
        claimedGeneration = null
        immediateGeneration = null
        queuedGeneration = null
        workerObservedImmediateGeneration = null
        successorRequestedAtMs = null
        completedSuccessor = null
    }

    fun takeSuccessorDelayMs(generation: Long): Long = synchronized(lock) {
        val completed = completedSuccessor?.takeIf { it.first == generation }
            ?: return@synchronized 0L
        completedSuccessor = null
        (completed.second - nowMs()).coerceAtLeast(0L)
    }

    private fun requestSuccessorLocked(initialDelayMs: Long) {
        val requestedAt = nowMs() + initialDelayMs.coerceAtLeast(0L)
        successorRequestedAtMs = successorRequestedAtMs?.let { minOf(it, requestedAt) }
            ?: requestedAt
    }

    private fun completeSuccessorLocked(generation: Long): DownloadPumpCompletion {
        completedSuccessor = generation to (successorRequestedAtMs ?: nowMs())
        successorRequestedAtMs = null
        return DownloadPumpCompletion.COMPLETED_WITH_SUCCESSOR
    }
}

private fun createForegroundInfo(
    context: Context,
    operationId: String
): ForegroundInfo {
    val notification = buildDownloadExecutionNotification(context)
    val notificationId = DownloadExecutionNotificationIds.foreground(operationId)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ForegroundInfo(
            notificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    } else {
        ForegroundInfo(notificationId, notification)
    }
}

internal object DownloadExecutionNotificationIds {
    /** 保留旧区间常量，供升级残留清理和兼容性检查使用 */
    internal const val FOREGROUND_MIN = LEGACY_FOREGROUND_NOTIFICATION_MIN
    internal const val UIDT_MAX = LEGACY_UIDT_NOTIFICATION_MAX

    fun foreground(operationId: String): Int =
        DOWNLOAD_EXECUTION_NOTIFICATION_ID

    fun uidt(operationId: String): Int =
        DOWNLOAD_EXECUTION_NOTIFICATION_ID
}

internal fun DownloadExecutionResult.toWorkerResult(): ListenableWorker.Result {
    return when (this) {
        DownloadExecutionResult.Accepted,
        DownloadExecutionResult.AlreadyHandled,
        DownloadExecutionResult.Cancelled,
        DownloadExecutionResult.UserStopped,
        DownloadExecutionResult.UserActionRequired,
        DownloadExecutionResult.NetworkPolicyWaiting,
        DownloadExecutionResult.MissingOperation -> ListenableWorker.Result.success()
        DownloadExecutionResult.Retry -> ListenableWorker.Result.retry()
        is DownloadExecutionResult.Failed -> ListenableWorker.Result.retry()
    }
}

internal fun DownloadExecutionPumpResult.toWorkerResult(): ListenableWorker.Result {
    return when (this) {
        DownloadExecutionPumpResult.Completed,
        DownloadExecutionPumpResult.ContinueSoon,
        DownloadExecutionPumpResult.ContinueAfterContention,
        DownloadExecutionPumpResult.ContinueAfterRetry -> ListenableWorker.Result.success()
        DownloadExecutionPumpResult.Retry -> ListenableWorker.Result.retry()
    }
}
