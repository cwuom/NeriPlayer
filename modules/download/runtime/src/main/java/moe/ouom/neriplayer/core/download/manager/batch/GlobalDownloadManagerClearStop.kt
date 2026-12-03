package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import android.os.SystemClock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.catalog.releaseDownloadArtifactAfterExecutionOwnershipLoss
import moe.ouom.neriplayer.core.download.manager.commit.cleanupCancelledDownloadArtifacts
import moe.ouom.neriplayer.core.download.policy.shouldRetainUnresolvedCancellationSnapshot
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadTask

internal suspend fun GlobalDownloadManager.runFastTaskClearPhase(
    context: Context,
    token: DownloadAdmissionGate.ClearToken,
    visibleTasks: Collection<DownloadTask>,
    ownerStableKeys: Collection<String>,
    persistProgress: Boolean = true
): Boolean {
    val startedAtMs = SystemClock.elapsedRealtime()
    val ownedSongKeys = ownerStableKeys.map(String::trim)
        .filter(String::isNotBlank)
        .toSet()
    val songKeys = (visibleTasks
        .map { task -> task.song.stableKey() } + ownedSongKeys)
        .filter(String::isNotBlank)
        .toSet()
    songKeys.forEach(downloadCancellation::markCancelled)
    clearBatchDownloadPresentation()
    runDownloadClearStopAction("取消共享下载泵") {
        DownloadExecutionHosts.cancelAllOwned(context)
    }
    // 先写入批量取消状态，让任务列表在交互预算内立即收敛。持久围栏
    // 已经生效，宿主即使有极短暂的尾部写入也只能留下可恢复凭据
    val persistedCancellationCount = withTimeoutOrNull(
        DOWNLOAD_CLEAR_FAST_DB_WAIT_MS.milliseconds
    ) {
        try {
            DownloadExecutionRoomStore.requestCancelForStableKeysFast(
                context = context,
                stableKeys = ownedSongKeys
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "下载清空快速取消未能落库，交给恢复阶段重试: ${error.message}",
                error
            )
            0
        }
    }
    // 持久栅栏已经阻止新任务，宿主取消不应占用交互预算。把 用户发起的数据传输任务、
    // WorkManager 和前台宿主的取消放到独立协程，物理删除仍由取得
    // 目录租约的后台阶段执行
    scheduleImmediateDownloadExecutionStop(
        context = context,
        reason = "fast clear phase",
        stableKeys = ownedSongKeys
    )
    val acknowledgedCancellationCount = (persistedCancellationCount ?: 0)
        .coerceIn(0, songKeys.size)
    var lastPublishedCancellationCount = -1
    songKeys.forEachIndexed { index, songKey ->
        AudioDownloadManager.cancellation.cancelSongDownload(songKey)
        val completedCount = minOf(index + 1, acknowledgedCancellationCount)
        val shouldPublish = completedCount != lastPublishedCancellationCount && (
            completedCount == acknowledgedCancellationCount ||
                completedCount % DOWNLOAD_CLEAR_PROGRESS_UPDATE_BATCH_SIZE == 0
            )
        if (shouldPublish) {
            lastPublishedCancellationCount = completedCount
            downloadClear.visibility.update(
                token = token,
                phase = DownloadClearVisibility.ClearPhase.CLEANING,
                completedSteps = 2,
                affectedItemCount = maxOf(visibleTasks.size, songKeys.size),
                completedItemCount = completedCount,
                totalItemCount = songKeys.size
            )
            yield()
        }
    }
    val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
    if (elapsedMs >= DOWNLOAD_CLEAR_INTERACTIVE_BUDGET_MS) {
        NPLogger.w(
            TAG,
            "下载清空快速阶段超出预算，保留持久栅栏等待后台收敛: " +
                "elapsedMs=$elapsedMs, budgetMs=$DOWNLOAD_CLEAR_INTERACTIVE_BUDGET_MS, " +
                "persistedCancellationCount=$persistedCancellationCount"
        )
        return false
    }
    if (persistedCancellationCount == null) {
        // Room 可能仍在其独立线程中收尾，任务展示已经可以安全移除
        // 持久栅栏会让后台收敛重试同一批取消，不把数据库抖动暴露给用户
        NPLogger.w(
            TAG,
            "下载清空快速取消尚未得到数据库确认，先完成交互清空并等待后台重试"
        )
    }
    downloadClear.visibility.update(
        token = token,
        phase = DownloadClearVisibility.ClearPhase.CLEANING,
        completedSteps = 2,
        affectedItemCount = maxOf(visibleTasks.size, songKeys.size),
        failedItemCount = 0,
        completedItemCount = acknowledgedCancellationCount,
        totalItemCount = songKeys.size
    )
    if (persistProgress) {
        clearProgress.persistDownloadClearProgress(context, token)
    }
    NPLogger.i(
        TAG,
        "下载任务已快速清空，文件清理转入后台: " +
            "songs=${songKeys.size}, operations=$persistedCancellationCount, " +
            "elapsedMs=$elapsedMs"
    )
    return true
}

internal fun GlobalDownloadManager.scheduleImmediateDownloadExecutionStop(
    context: Context,
    reason: String,
    stableKeys: Collection<String>? = null,
    operationIds: Collection<String>? = null
) {
    val appContext = context.applicationContext
    scope.launch {
        try {
            stopDownloadExecutionImmediately(
                context = appContext,
                reason = reason,
                stableKeys = stableKeys,
                operationIds = operationIds
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "后台取消下载宿主失败，交给持久收敛重试: ${error.message}",
                error
            )
        }
    }
}

internal fun GlobalDownloadManager.cancelBatchDownloadJobsForClear(
    batchJobs: Collection<Job>,
    reason: String
) {
    batchJobs.forEach { job ->
        runDownloadClearStopAction("取消批量下载协程") {
            job.cancel(CancellationException(reason))
        }
    }
}

internal fun GlobalDownloadManager.stopDownloadExecutionImmediately(
    context: Context,
    reason: String,
    stableKeys: Collection<String>? = null,
    operationIds: Collection<String>? = null
) {
    val ownedKeys = stableKeys?.map(String::trim)?.filter(String::isNotBlank)?.toSet()
    val ownedOperationIds = operationIds?.map(String::trim)?.filter(String::isNotBlank)?.toSet()
    runDownloadClearStopAction("取消下载资产整理") {
        val cancelledCount = when {
            !ownedOperationIds.isNullOrEmpty() -> ownedOperationIds.count { operationId ->
                assetEnrichmentCoordinator.cancel(operationId)
            }

            ownedKeys == null && ownedOperationIds == null ->
                assetEnrichmentCoordinator.cancelAll(reason)

            else -> 0
        }
        if (cancelledCount > 0) {
            NPLogger.d(
                TAG,
                "已取消下载资产整理任务: count=$cancelledCount, reason=$reason"
            )
        }
    }
    runDownloadClearStopAction("取消全部下载宿主") {
        when {
            !ownedOperationIds.isNullOrEmpty() ->
                DownloadExecutionHosts.default.cancelAll(context, ownedOperationIds)

            !ownedKeys.isNullOrEmpty() -> ownedKeys.forEach { songKey ->
                DownloadExecutionHosts.default.cancelForSong(context, songKey)
            }

            ownedKeys == null && ownedOperationIds == null ->
                DownloadExecutionHosts.cancelAllOwned(context)
        }
    }
    if (ownedKeys == null && ownedOperationIds == null) {
        cancelBatchDownloadJobsForClear(
            batchJobs = batchPresentations.activeJobsSnapshot(),
            reason = reason
        )
    }
    runDownloadClearStopAction("取消音频下载") {
        when {
            !ownedKeys.isNullOrEmpty() -> ownedKeys.forEach { songKey ->
                AudioDownloadManager.cancellation.cancelSongDownload(songKey)
            }

            ownedKeys == null && ownedOperationIds == null ->
                AudioDownloadManager.cancellation.cancelDownload()
        }
    }
}

internal fun GlobalDownloadManager.runDownloadClearStopAction(
    action: String,
    block: () -> Unit
) {
    try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        NPLogger.w(TAG, "$action 失败: ${error.message}", error)
    }
}

internal suspend fun GlobalDownloadManager.cancelAllDownloadTasksAndWait() {
    requestAllDownloadTaskCancellation(forceConvergence = true).join()
}

internal suspend fun GlobalDownloadManager.cancelDownloadTaskInBackground(
    task: DownloadTask,
    cancellationGeneration: Long?,
    operationRequests: Collection<DownloadExecutionRequest>,
    operationIds: Set<String>,
    logSettlement: Boolean
) {
    val appContext = DownloadHosts.environment.applicationContext
    val songKey = task.song.stableKey()
    if (cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
        cancellationRecovery.requestOperationCancellation(setOf(songKey))
    }
    if (operationIds.isNotEmpty()) {
        AudioDownloadManager.cancellation.cancelOperationDownload(songKey, operationIds)
    } else if (!cancellationRecovery.hasCancellationSnapshotBoundary(songKey)) {
        AudioDownloadManager.cancellation.cancelSongDownload(songKey)
    }
    val settled = downloadRuntime.awaitSongCancellationSettled(
        songKey = songKey,
        timeoutMs = DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS,
        clearCancellationWhenSettled = false,
        logProgress = logSettlement,
        operationIds = operationIds
    )
    if (!settled) {
        scheduleCancellationConvergence(
            context = appContext,
            songKey = songKey,
            cancellationGeneration = cancellationGeneration,
            operationIds = operationIds
        )
        return
    }
    withSongExecutionLock(songKey) {
        if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) {
            if (logSettlement) {
                NPLogger.d(
                    TAG,
                    "跳过过期单曲取消清理: song=${task.song.name}, songKey=$songKey"
                )
            }
            return@withSongExecutionLock
        }
        operationRequests.forEach { request ->
            releaseDownloadArtifactAfterExecutionOwnershipLoss(
                context = appContext,
                song = request.song,
                operationId = request.operationId,
                expectedLeaseId = request.artifactLeaseId
            )
        }
        val cleanupSucceeded = when {
            operationRequests.isNotEmpty() -> operationRequests.all { request ->
                cleanupCancelledDownloadArtifacts(
                    context = appContext,
                    song = request.song,
                    operationId = request.operationId
                )
            }
            operationIds.isEmpty() && !cancellationRecovery.hasCancellationSnapshotBoundary(songKey) ->
                cleanupCancelledDownloadArtifacts(
                    context = appContext,
                    song = task.song,
                    operationId = null
                )
            else -> true
        }
        if (cleanupSucceeded) {
            clearSongCancelled(songKey)
            val trackedOperationIds = downloadCancellation.operationIdsOrEmpty(songKey)
            if (
                trackedOperationIds.isEmpty() &&
                    shouldRetainUnresolvedCancellationSnapshot(
                        snapshotBoundary = cancellationRecovery.hasCancellationSnapshotBoundary(songKey),
                        snapshotResolved = downloadCancellation.isSnapshotResolved(songKey),
                        operationIds = trackedOperationIds
                    )
            ) {
                scheduleCancellationConvergence(
                    context = appContext,
                    songKey = songKey,
                    cancellationGeneration = cancellationGeneration,
                    operationIds = trackedOperationIds
                )
            } else if (trackedOperationIds.isEmpty()) {
                cancellationRecovery.clearCancellationTracking(songKey)
            } else {
                scheduleCancellationConvergence(
                    context = appContext,
                    songKey = songKey,
                    cancellationGeneration = cancellationGeneration,
                    operationIds = trackedOperationIds
                )
            }
        } else {
            scheduleCancellationConvergence(
                context = appContext,
                songKey = songKey,
                cancellationGeneration = cancellationGeneration,
                operationIds = operationIds
            )
        }
    }
}
