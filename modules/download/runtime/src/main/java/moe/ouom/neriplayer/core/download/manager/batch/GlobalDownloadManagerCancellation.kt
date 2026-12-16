package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadTaskCancellationEntry
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.CANCELLATION_CANDIDATE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.OperationSnapshot
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntries
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.cancellationConvergenceDelayMs
import moe.ouom.neriplayer.core.download.policy.runBoundedDownloadCancellationCleanup
import moe.ouom.neriplayer.core.download.policy.shouldPurgeCancelledDownloadOperation
import moe.ouom.neriplayer.core.download.policy.shouldRetainUnresolvedCancellationSnapshot
import moe.ouom.neriplayer.core.download.presentation.isDownloadTaskCancellationCandidate
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deletePendingWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.removePendingDownloadQueueOperationIds
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.stableKey

internal const val DOWNLOAD_CANCEL_CLEANUP_PARALLELISM = 4

internal const val DOWNLOAD_CANCEL_CONVERGENCE_MAX_ATTEMPTS = 8

internal suspend fun loadCancellationConvergenceRequests(
    songKey: String,
    operationIds: Set<String>,
    readSnapshots: suspend (Collection<String>) -> Map<String, OperationSnapshot>
): List<DownloadExecutionRequest> {
    if (operationIds.isEmpty()) return emptyList()
    return readSnapshots(operationIds).asSequence()
        .filter { (operationId, snapshot) ->
            operationId in operationIds &&
                snapshot.request.operationId == operationId &&
                isCancellationConvergenceCleanupState(snapshot.state) &&
                snapshot.request.song.stableKey() == songKey
        }
        .map { (_, snapshot) -> snapshot.request }
        .distinctBy(DownloadExecutionRequest::operationId)
        .toList()
}

private fun isCancellationConvergenceCleanupState(state: String): Boolean =
    // CANCELLED 只表示执行已退出，目录清理可能仍未完成
    state == "CANCELLED" || state in CANCELLATION_CANDIDATE_OPERATION_STATES

internal class DownloadTaskCancellation(
    private val batchPresentation: DownloadBatchPresentation,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val clearCoordinator: DownloadClearCoordinator,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry
) {
    internal fun requestDownloadTaskCancellation(songKeys: Collection<String>): Job? {
        val appContext = DownloadHosts.environment.applicationContext
        val requestedSongKeys = songKeys
            .asSequence()
            .filter(String::isNotBlank)
            .distinct()
            .toList()
        if (requestedSongKeys.isEmpty()) return null
        val tasksBySongKey = if (requestedSongKeys.size == 1) {
            val songKey = requestedSongKeys.single()
            mapOf(songKey to taskStore.findTask(songKey))
        } else {
            taskStore.currentTasks().associateBy { task -> task.song.stableKey() }
        }
        val cancellationKeys = requestedSongKeys.filter { songKey ->
            val task = tasksBySongKey[songKey]
            task == null || isDownloadTaskCancellationCandidate(task)
        }
        if (cancellationKeys.isEmpty()) return null
        cancellationKeys.forEach(downloadCancellation::markCancelled)
        downloadCancellation.markCleanupActive(cancellationKeys)
        val cancellationSnapshotAtMs = System.currentTimeMillis()
        cancellationKeys.forEach { songKey ->
            downloadCancellation.putSnapshotCutoffIfAbsent(
                songKey,
                cancellationSnapshotAtMs
            )
        }
        // 先把旧 operation 身份放进独立快照 job，再让取消和新请求并发推进
        cancellationKeys.forEach { songKey ->
            val taskOperationId = tasksBySongKey[songKey]
                ?.progress
                ?.operationId
                ?.trim()
                ?.takeIf(String::isNotBlank)
            val hostOperationId = runCatching {
                DownloadExecutionHosts.default.operationIdForSong(
                    context = appContext,
                    songKey = songKey
                )
            }.logFallback(TAG) { "取消时查询下载任务失败: songKey=$songKey" }.getOrNull()
            val knownOperationId = taskOperationId ?: hostOperationId
                ?.trim()
                ?.takeIf(String::isNotBlank)
            if (taskOperationId != null) {
                downloadCancellation.mergeOperationIds(songKey, setOf(taskOperationId))
            }
            if (knownOperationId != null) {
                downloadCancellation.mergeOperationIds(songKey, setOf(knownOperationId))
            }
            cancellationRecovery.requestCancellationOperationSnapshot(
                context = appContext,
                songKey = songKey,
                snapshotAtMs = cancellationSnapshotAtMs,
                knownOperationId = knownOperationId
            )
        }
        val invalidation = invalidateDownloadRequestGenerations(cancellationKeys)
        val cancellationEntries = cancellationKeys.map { songKey ->
            DownloadTaskCancellationEntry(
                songKey = songKey,
                task = tasksBySongKey[songKey],
                cancellationGeneration = invalidation.generationsBySongKey[songKey],
                operationIds = downloadCancellation.operationIdsOrEmpty(songKey)
            )
        }
        cancellationEntries.forEach { entry ->
            entry.task?.let { currentTask ->
                batchPresentation.markBatchDownloadPresentationTerminal(
                    songKey = entry.songKey,
                    attemptId = currentTask.attemptId,
                    terminalState = BatchDownloadTerminalState.CANCELLED,
                    operationId = currentTask.progress?.operationId
                )
                taskStore.removeDownloadTask(
                    songKey = entry.songKey,
                    expectedAttemptId = currentTask.attemptId
                )
            }
        }
        return scope.launch {
            cancelDownloadTasksDurably(
                context = appContext,
                entries = cancellationEntries
            )
        }
    }

    internal suspend fun cancelDownloadTasksDurably(
        context: Context,
        entries: Collection<DownloadTaskCancellationEntry>
    ) {
        val logSettlement = entries.size == 1
        val failureCount = AtomicInteger(0)
        val failureLock = Any()
        var firstFailure: Exception? = null
        runBoundedDownloadCancellationCleanup(
            items = entries,
            parallelism = DOWNLOAD_CANCEL_CLEANUP_PARALLELISM
        ) { entry ->
            try {
                cancelDownloadTaskDurably(
                    context = context,
                    task = entry.task,
                    cancellationGeneration = entry.cancellationGeneration,
                    songKey = entry.songKey,
                    operationIds = entry.operationIds,
                    logSettlement = logSettlement
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                failureCount.incrementAndGet()
                synchronized(failureLock) {
                    if (firstFailure == null) firstFailure = error
                }
            }
        }
        if (failureCount.get() > 0) {
            NPLogger.e(
                TAG,
                "批量下载取消持久清理失败: songs=${failureCount.get()}, " +
                    "total=${entries.size}",
                firstFailure
            )
        }
    }

    internal suspend fun cancelDownloadTaskDurably(
        context: Context,
        task: DownloadTask?,
        cancellationGeneration: Long?,
        songKey: String,
        operationIds: Set<String> = emptySet(),
        logSettlement: Boolean = true
    ) {
        val snapshotBoundary = cancellationRecovery.hasCancellationSnapshotBoundary(songKey)
        val currentOperationId = runCatching {
            DownloadExecutionHosts.default.operationIdForSong(
                context = context,
                songKey = songKey
            )
        }.logFallback(TAG) { "取消时查询下载任务失败: songKey=$songKey" }.getOrNull()
        val capturedOperationIds = operationIds.ifEmpty {
            cancellationRecovery.captureCancellationOperationIds(
                context = context,
                songKey = songKey,
                // 快照边界建立后，当前宿主 ID 可能已经属于替代请求
                fallbackOperationId = currentOperationId.takeUnless { snapshotBoundary }
            )
        }
        if (capturedOperationIds.isNotEmpty()) {
            downloadCancellation.putOperationIds(songKey, capturedOperationIds)
        }
        if (
            shouldRetainUnresolvedCancellationSnapshot(
                snapshotBoundary = snapshotBoundary,
                snapshotResolved = downloadCancellation.isSnapshotResolved(songKey),
                operationIds = capturedOperationIds
            )
        ) {
            NPLogger.d(
                TAG,
                "取消 operation 快照尚未解析，保留持久取消凭据等待收敛: " +
                    "songKey=$songKey"
            )
            scheduleCancellationConvergence(
                context = context,
                songKey = songKey,
                cancellationGeneration = cancellationGeneration,
                operationIds = capturedOperationIds
            )
            return
        }
        if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            return
        }
        val operationStore = DownloadExecutionRoomStore.createOperationStore()
        val operationRequests = capturedOperationIds
            .mapNotNull { operationId ->
                operationStore.read(context, operationId)
                    ?.takeIf { request -> request.song.stableKey() == songKey }
            }
            .distinctBy(DownloadExecutionRequest::operationId)
        val safeCurrentOperationId = currentOperationId
            ?.takeUnless { snapshotBoundary || capturedOperationIds.isNotEmpty() }
        if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            return
        }
        if (capturedOperationIds.isNotEmpty()) {
            capturedOperationIds.forEach { id ->
                DownloadExecutionHosts.default.cancel(context, id)
            }
        } else if (safeCurrentOperationId != null) {
            DownloadExecutionHosts.default.cancel(context, safeCurrentOperationId)
        } else if (!snapshotBoundary) {
            DownloadExecutionHosts.default.cancelForSong(context, songKey)
        }
        if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            return
        }
        cancellationRecovery.requestOperationCancellation(setOf(songKey))
        if (task == null) {
            settleCancellationWithoutTask(
                context, songKey, cancellationGeneration, capturedOperationIds,
                logSettlement, operationRequests, snapshotBoundary
            )
            return
        }
        when {
            capturedOperationIds.isNotEmpty() ->
                removePendingDownloadQueueOperationIds(
                    context = context,
                    operationIds = capturedOperationIds
                )
            !snapshotBoundary -> forgetPendingDownloadQueueEntries(context, setOf(songKey))
            else -> NPLogger.d(
                TAG,
                "取消快照存在替代请求，跳过按歌曲移除持久队列: songKey=$songKey"
            )
        }
        clearCoordinator.cancelDownloadTaskInBackground(
            task = task,
            cancellationGeneration = cancellationGeneration,
            operationRequests = operationRequests,
            operationIds = capturedOperationIds,
            logSettlement = logSettlement
        )
    }

    private suspend fun settleCancellationWithoutTask(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        capturedOperationIds: Set<String>,
        logSettlement: Boolean,
        operationRequests: List<DownloadExecutionRequest>,
        snapshotBoundary: Boolean
    ) {
        val settled = downloadRuntime.awaitSongCancellationSettled(
            songKey = songKey,
            timeoutMs = DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS,
            clearCancellationWhenSettled = false,
            logProgress = logSettlement,
            operationIds = capturedOperationIds
        )
        if (!settled) {
            scheduleCancellationConvergence(
                context = context,
                songKey = songKey,
                cancellationGeneration = cancellationGeneration,
                operationIds = capturedOperationIds
            )
            return
        }
        if (cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            operationRequests.forEach { request ->
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = context,
                    song = request.song,
                    operationId = request.operationId,
                    expectedLeaseId = request.artifactLeaseId
                )
            }
            if (operationRequests.isEmpty() &&
                !snapshotBoundary &&
                capturedOperationIds.isEmpty()
            ) {
                deletePendingWorkingDownloadArtifacts(
                    context,
                    setOf(songKey)
                )
            }
            val rootCleanupSucceeded = operationRequests
                .map { request ->
                    commitArtifacts.cleanupCancelledPendingDownloadArtifacts(
                        context = context,
                        song = request.song,
                        operationId = request.operationId
                    )
                }
                .all { it }
            if (shouldPurgeCancelledDownloadOperation(
                    keepCancellationOperation = false,
                    cleanupSucceeded = rootCleanupSucceeded
                )
            ) {
                if (capturedOperationIds.isEmpty() && !snapshotBoundary) {
                    DownloadExecutionRoomStore.purgeCancelled(context, setOf(songKey))
                } else if (capturedOperationIds.isNotEmpty()) {
                    DownloadExecutionRoomStore.purgeCancelledOperationIds(
                        context = context,
                        operationIds = capturedOperationIds
                    )
                } else {
                    // 已解析的空快照没有可安全删除的旧 operation，
                    // 不能按 stableKey 清理可能属于替代请求的行
                    NPLogger.d(
                        TAG,
                        "取消收尾没有可删除的旧 operation: songKey=$songKey"
                    )
                }
            } else {
                NPLogger.w(
                    TAG,
                    "无任务卡片的取消清理未确认，保留 Room 凭据: songKey=$songKey"
                )
                scheduleCancellationConvergence(
                    context = context,
                    songKey = songKey,
                    cancellationGeneration = cancellationGeneration,
                    operationIds = capturedOperationIds
                )
                return
            }
            downloadCancellation.unmarkCancelled(songKey)
            if (capturedOperationIds.isEmpty()) {
                if (snapshotBoundary && !downloadCancellation.isSnapshotResolved(songKey)) {
                    scheduleCancellationConvergence(
                        context = context,
                        songKey = songKey,
                        cancellationGeneration = cancellationGeneration,
                        operationIds = capturedOperationIds
                    )
                } else {
                    cancellationRecovery.clearCancellationTracking(songKey)
                }
            } else {
                scheduleCancellationConvergence(
                    context = context,
                    songKey = songKey,
                    cancellationGeneration = cancellationGeneration,
                    operationIds = capturedOperationIds
                )
            }
        }
    }

    internal fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String> = emptySet()
    ) {
        if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            return
        }
        val appContext = context.applicationContext
        val targetOperationIds = operationIds.ifEmpty {
            downloadCancellation.operationIdsOrEmpty(songKey)
        }
        val convergenceJob = scope.launch(start = CoroutineStart.LAZY) {
            runCancellationConvergence(
                context = appContext,
                songKey = songKey,
                cancellationGeneration = cancellationGeneration,
                operationIds = targetOperationIds
            )
        }
        val shouldStart = downloadCancellation.installConvergence(
            songKey = songKey,
            generation = cancellationGeneration,
            operationIds = targetOperationIds,
            job = convergenceJob
        )
        if (shouldStart) {
            convergenceJob.invokeOnCompletion {
                downloadCancellation.releaseConvergence(songKey, convergenceJob)
            }
            convergenceJob.start()
        }
    }

    internal suspend fun runCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String>
    ) {
        var targetOperationIds = operationIds
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        for (attemptIndex in 0 until DOWNLOAD_CANCEL_CONVERGENCE_MAX_ATTEMPTS) {
            if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
                return
            }
            if (
                targetOperationIds.isEmpty() &&
                    cancellationRecovery.hasCancellationSnapshotBoundary(songKey) &&
                    !downloadCancellation.isSnapshotResolved(songKey) &&
                    downloadCancellation.snapshotJob(songKey) == null
            ) {
                cancellationRecovery.requestCancellationOperationSnapshot(
                    context = context,
                    songKey = songKey
                )
            }
            if (targetOperationIds.isEmpty()) {
                cancellationRecovery.captureCancellationOperationIds(
                    context = context,
                    songKey = songKey
                ).takeIf(Set<String>::isNotEmpty)?.let { capturedIds ->
                    targetOperationIds = capturedIds
                }
            }
            val snapshotBoundary = cancellationRecovery.hasCancellationSnapshotBoundary(songKey)
            val snapshotResolved = downloadCancellation.isSnapshotResolved(songKey)
            if (
                shouldRetainUnresolvedCancellationSnapshot(
                    snapshotBoundary = snapshotBoundary,
                    snapshotResolved = snapshotResolved,
                    operationIds = targetOperationIds
                )
            ) {
                NPLogger.d(
                    TAG,
                    "取消收敛等待 operation 快照: " +
                        "songKey=$songKey, attempt=${attemptIndex + 1}"
                )
                cancellationConvergenceDelayMs(attemptIndex + 1)?.let { delayMs ->
                    delay(delayMs.milliseconds)
                }
                continue
            }
            runCatching {
                if (targetOperationIds.isEmpty()) {
                    if (!snapshotBoundary) {
                        DownloadExecutionHosts.default.cancelForSong(context, songKey)
                    }
                } else {
                    targetOperationIds.forEach { operationId ->
                        DownloadExecutionHosts.default.cancel(context, operationId)
                        DownloadExecutionRoomStore.createOperationStore().requestCancel(context, operationId)
                    }
                    audioCancellation.cancelOperationDownload(songKey, targetOperationIds)
                }
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "取消收敛再次请求宿主失败: songKey=$songKey, " +
                        "attempt=${attemptIndex + 1}, error=${error.message}",
                    error
                )
            }
            val settled = if (snapshotBoundary && targetOperationIds.isEmpty()) {
                !audioOperations.isSongDownloadActive(songKey)
            } else {
                downloadRuntime.awaitSongCancellationSettled(
                    songKey = songKey,
                    timeoutMs = DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS,
                    clearCancellationWhenSettled = false,
                    logProgress = false,
                    operationIds = targetOperationIds
                )
            }
            if (settled && cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
                val converged = settleCancellationConvergenceRound(
                    context, songKey, cancellationGeneration, targetOperationIds, snapshotBoundary
                )
                if (converged || !cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) return
            }
            val retryDelayMs = cancellationConvergenceDelayMs(attemptIndex + 1)
            if (retryDelayMs != null) {
                delay(retryDelayMs.milliseconds)
            }
        }
        NPLogger.w(
            TAG,
            "取消收敛达到有界重试上限，保留持久凭据等待下次启动或迁移恢复: " +
                "songKey=$songKey"
        )
        val remainingOperationIds = downloadCancellation.operationIdsOrEmpty(songKey)
        if (
            !cancellationRecovery.hasCancellationSnapshotBoundary(songKey) &&
                remainingOperationIds.isEmpty()
        ) {
            cancellationRecovery.clearCancellationTracking(songKey)
        } else {
            // 旧 operation 未确认收尾时不能丢掉身份，否则下一次恢复只能
            // 按 stableKey 猜测，可能取消新请求或留下旧 staging 文件
            cancellationRecovery.requestOperationCancellation(setOf(songKey))
        }
        runCatching { ForegroundDownloadWorker.schedulePump(context) }.logFallback(TAG) { "取消收敛后唤醒下载泵失败" }
    }

    private suspend fun settleCancellationConvergenceRound(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        targetOperationIds: Set<String>,
        snapshotBoundary: Boolean
    ): Boolean {
        return runCancellationConvergenceRound(
            loadRequests = {
                loadCancellationConvergenceRequests(songKey, targetOperationIds) { ids ->
                    DownloadExecutionRoomStore.readOperationSnapshots(context, ids)
                }
            },
            onReadFailure = { error ->
                NPLogger.w(
                    TAG,
                    "取消收敛读取持久 operation 失败，保留凭据: " +
                        "songKey=$songKey, error=${error.message}",
                    error
                )
            },
            cleanup = cleanup@{ operationRequests ->
                var cleanupSucceeded = true
                operationRequests.forEach { request ->
                    if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
                        return@cleanup false
                    }
                    catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                        context = context,
                        song = request.song,
                        operationId = request.operationId,
                        expectedLeaseId = request.artifactLeaseId
                    )
                    cleanupSucceeded = commitArtifacts.cleanupCancelledDownloadArtifacts(
                        context = context,
                        song = request.song,
                        operationId = request.operationId,
                        keepCancellationOperation = true
                    ) && cleanupSucceeded
                }
                if (operationRequests.isEmpty() &&
                    targetOperationIds.isEmpty() &&
                    !snapshotBoundary
                ) {
                    deletePendingWorkingDownloadArtifacts(
                        context,
                        setOf(songKey)
                    )
                }
                cleanupSucceeded && cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)
            },
            finish = { operationRequests ->
                DownloadExecutionRoomStore.finalizeRequestedCancellations(
                    context = context,
                    operationIds = operationRequests.map(DownloadExecutionRequest::operationId)
                )
                if (targetOperationIds.isEmpty() && !snapshotBoundary) {
                    DownloadExecutionRoomStore.purgeCancelled(context, setOf(songKey))
                } else if (targetOperationIds.isNotEmpty()) {
                    DownloadExecutionRoomStore.purgeCancelledOperationIds(
                        context = context,
                        operationIds = targetOperationIds
                    )
                } else {
                    NPLogger.d(
                        TAG,
                        "取消收敛缺少可删除的旧 operation，保留替代请求: " +
                            "songKey=$songKey"
                    )
                }
                downloadCancellation.unmarkCancelled(songKey)
                if (!downloadedSongDeletes.isDeleting(songKey)) {
                    scheduling.wakeDownloadExecutionPump(context, "single_cancel_converged")
                }
                NPLogger.d(TAG, "取消收敛完成: songKey=$songKey")
                cancellationRecovery.clearCancellationTracking(songKey, targetOperationIds)
            }
        )
    }

    internal fun invalidateDownloadRequestGenerations(songKeys: Collection<String>) =
        requestGenerationTracker.snapshotAndInvalidate(songKeys).also { snapshot ->
            if (snapshot.invalidatedCount > 0) {
                NPLogger.d(TAG, "失效下载请求代际: songs=${snapshot.invalidatedCount}")
            }
        }

    internal fun clearFailedDownloadTasks() {
        val failedAttempts = taskStore.currentTasks()
            .filter { task -> task.status == DownloadStatus.FAILED }
            .associate { task -> task.song.stableKey() to task.attemptId }
        if (failedAttempts.isEmpty()) return
        val requestedAtMs = System.currentTimeMillis()
        scope.launch {
            try {
                val appContext = DownloadHosts.environment.applicationContext
                val durableKeys = DownloadExecutionRoomStore
                    .listOperationIdentitiesForStableKeys(appContext, failedAttempts.keys)
                    .mapTo(linkedSetOf()) { identity -> identity.stableKey }
                val currentFailedAttempts = failedAttempts.filter { (songKey, attemptId) ->
                    taskStore.findTask(songKey)?.let { task ->
                        task.status == DownloadStatus.FAILED && task.attemptId == attemptId
                    } == true
                }
                val activeKeys = currentFailedAttempts.keys.filterTo(linkedSetOf()) { songKey ->
                    songKey in durableKeys || audioOperations.isSongDownloadActive(songKey)
                }
                val terminalAttempts = currentFailedAttempts.filterKeys { songKey ->
                    songKey !in activeKeys
                }
                DownloadExecutionRoomStore.dismissFailedProgressOperations(
                    appContext,
                    currentFailedAttempts.keys,
                    updatedBeforeMs = requestedAtMs
                )
                taskStore.removeFailedDownloadTasks(terminalAttempts)
                requestDownloadTaskCancellation(activeKeys)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "清空失败任务未完成，保留任务供重试: ${error.message}", error)
            }
        }
    }
}
