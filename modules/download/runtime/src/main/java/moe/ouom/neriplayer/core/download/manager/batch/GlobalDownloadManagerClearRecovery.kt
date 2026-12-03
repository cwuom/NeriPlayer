package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_HARD_DEADLINE_MS
import moe.ouom.neriplayer.core.download.policy.clear.hasDownloadClearExceededDeadline
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal fun GlobalDownloadManager.scheduleDeferredTaskClearRecovery(
    context: Context,
    purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS
) {
    if (purpose == DownloadClearPurpose.FULL_LIBRARY_DELETE ||
        PersistentDownloadedSongDeleteIntentStore.hasPending(context)
    ) {
        scheduleDeferredFullLibraryDeleteRecovery(context)
        return
    }
    if (purpose == DownloadClearPurpose.TASK_PROGRESS) {
        scheduleTaskClearHardDeadline(context)
    }
    if (!downloadClear.tryScheduleDeferredTaskClearRecovery()) {
        return
    }
    val appContext = context.applicationContext
    scope.launch {
        try {
            delay(100L.milliseconds)
            if (finishReleasedTaskClearState(appContext)) {
                return@launch
            }
            var attempt = 0
            while (PersistentDownloadClearFenceStore.isActive(appContext)) {
                if (PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)) {
                    scheduleDeferredFullLibraryDeleteRecovery(appContext)
                    return@launch
                }
                attempt++
                NPLogger.d(
                    TAG,
                    "开始后台收敛下载清空: attempt=$attempt"
                )
                val retryCompleted = try {
                    requestAllDownloadTaskCancellation(
                        purpose = purpose,
                        forceConvergence = true
                    ).join()
                    true
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    NPLogger.w(
                        TAG,
                        "后台本轮下载清空收敛失败，稍后继续重试: " +
                            error.message,
                        error
                    )
                    false
                }
                if (!retryCompleted) {
                    delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                    continue
                }
                if (finishReleasedTaskClearState(appContext)) {
                    return@launch
                }
                delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
            }
            finishReleasedTaskClearState(appContext)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "后台下载清空收敛失败，保留持久栅栏: ${error.message}",
                error
            )
        } finally {
            downloadClear.finishDeferredTaskClearRecovery()
        }
    }
}

internal fun GlobalDownloadManager.scheduleTaskClearHardDeadline(context: Context) {
    if (!downloadClear.tryScheduleTaskClearHardDeadline()) {
        return
    }
    val appContext = context.applicationContext
    scope.launch {
        try {
            while (true) {
                if (
                    !PersistentDownloadClearFenceStore.isTaskClearActive(appContext) ||
                    PersistentDownloadClearFenceStore.activePurpose(appContext) !=
                        DownloadClearPurpose.TASK_PROGRESS
                ) {
                    return@launch
                }
                val requestedAtMs = PersistentDownloadClearFenceStore.requestedAtMs(
                    appContext
                )
                val remainingMs = if (requestedAtMs == null) {
                    0L
                } else {
                    DOWNLOAD_CLEAR_HARD_DEADLINE_MS -
                        (System.currentTimeMillis() - requestedAtMs)
                }
                if (remainingMs > 0L) {
                    delay(remainingMs.milliseconds)
                    continue
                }
                if (escalateExpiredTaskClear(appContext)) {
                    return@launch
                }
                delay(100L.milliseconds)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "下载清空硬截止恢复失败，保留持久栅栏等待下次启动: ${error.message}",
                error
            )
        } finally {
            downloadClear.finishTaskClearHardDeadline()
        }
    }
}

internal fun GlobalDownloadManager.escalateExpiredTaskClear(context: Context): Boolean {
    val appContext = context.applicationContext
    if (
        !PersistentDownloadClearFenceStore.isTaskClearActive(appContext) ||
        PersistentDownloadClearFenceStore.activePurpose(appContext) !=
            DownloadClearPurpose.TASK_PROGRESS
    ) {
        return false
    }
    val requestedAtMs = PersistentDownloadClearFenceStore.requestedAtMs(appContext)
    if (
        requestedAtMs != null &&
        !hasDownloadClearExceededDeadline(
            requestedAtMs = requestedAtMs,
            nowMs = System.currentTimeMillis()
        )
    ) {
        return false
    }
    val ownershipCaptureComplete =
        PersistentDownloadClearFenceStore.isOwnershipCaptureComplete(appContext)
    val ownership = PersistentDownloadClearFenceStore.ownership(appContext)
    val epoch = PersistentDownloadClearFenceStore.currentEpoch(appContext)
    val previousEpoch = downloadClear.swapLastEscalatedTaskClearEpoch(epoch)
    if (previousEpoch == epoch) return true
    try {
        stopDownloadExecutionImmediately(
            context = appContext,
            reason = "download clear hard deadline escalation",
            stableKeys = if (ownershipCaptureComplete) ownership?.stableKeys else null,
            operationIds = if (ownershipCaptureComplete) ownership?.operationIds else null
        )
    } catch (error: Throwable) {
        downloadClear.rollbackLastEscalatedTaskClearEpoch(epoch, previousEpoch)
        throw error
    }
    NPLogger.w(
        TAG,
        "下载清空达到 3 秒硬截止，已升级停止旧执行并保留持久栅栏: " +
            "ownedSongs=${ownership?.stableKeys?.size ?: 0}, " +
            "ownedOperations=${ownership?.operationIds?.size ?: 0}, " +
            "captureComplete=$ownershipCaptureComplete, " +
            "requestedAtMs=${requestedAtMs ?: 0L}"
    )
    return true
}
