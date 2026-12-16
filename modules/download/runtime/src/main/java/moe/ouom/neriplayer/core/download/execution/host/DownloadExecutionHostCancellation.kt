package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import android.os.Build
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.policy.shouldRequireExplicitResume
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal fun cancelExecutionBackends(context: Context, operationId: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        cancelUidt(context, operationId)
    }
    ForegroundDownloadWorker.cancel(context, operationId)
}

internal class DownloadExecutionHostCancellation(
    private val operationStore: DownloadExecutionOperationStore,
    private val sdkInt: Int,
    private val admission: DownloadExecutionAdmission,
    private val ownership: DownloadExecutionScheduleOwnership,
    private val scheduling: DownloadExecutionHostScheduling,
    private val audioOperations: () -> AudioDownloadOperationRegistry,
    private val audioCancellation: () -> AudioDownloadCancellation
) {
    fun cancel(
        context: Context,
        operationId: String
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        val appContext = context.applicationContext
        ownership.removeScheduleOwner(normalizedId)
        synchronized(ownership.backendOwnershipLock) {
            ownership.removeBackendOwner(normalizedId)
        }
        scheduling.removeDeferredRequests(normalizedId)
        WifiBoundDownloadWakeWorker.cancel(appContext, normalizedId)
        val request = operationStore.read(appContext, normalizedId)
        val cancelAccepted = request != null &&
            operationStore.requestCancel(appContext, normalizedId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            cancelUidt(appContext, normalizedId)
        }
        ForegroundDownloadWorker.cancel(appContext, normalizedId)
        if (cancelAccepted) {
            GlobalDownloadManager.cancelDownloadOperationFromHost(
                songKey = request.song.stableKey(),
                operationId = normalizedId
            )
        }
        request?.song?.stableKey()?.let { songKey ->
            ownership.removeSongOperation(songKey, normalizedId)
        }
        scheduling.releaseHostAdmissionIfIdle(appContext, normalizedId)
    }

    fun cancelForSong(
        context: Context,
        songKey: String
    ) {
        val appContext = context.applicationContext
        buildList {
            ownership.operationForSong(songKey)?.let(::add)
            addAll(operationStore.findOperationIdsForSong(appContext, songKey))
        }.distinct().forEach { operationId ->
            cancel(appContext, operationId)
        }
    }

    fun cancelAll(
        context: Context,
        operationIds: Collection<String>
    ) {
        val normalizedIds = operationIds.mapNotNull(::normalizeDownloadOperationId).toSet()
        if (normalizedIds.isEmpty()) return
        val appContext = context.applicationContext
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            UidtDownloadJobService.cancelAll(appContext, normalizedIds)
        }
        ForegroundDownloadWorker.cancelAll(appContext, normalizedIds)
        WifiBoundDownloadWakeWorker.cancelAll(appContext, normalizedIds)
        normalizedIds.forEach { operationId ->
            ownership.removeScheduleOwner(operationId)
            synchronized(ownership.backendOwnershipLock) {
                ownership.removeBackendOwner(operationId)
            }
        }
        val idleOperationIds = synchronized(admission.executionAdmissionLock) {
            normalizedIds.filterNot(admission::isExecuting)
        }
        ownership.removeOperationsFromIndex(normalizedIds)
        scheduling.removeAllDeferredRequests(normalizedIds)
        if (idleOperationIds.isNotEmpty()) {
            idleOperationIds.forEach { operationId ->
                scheduling.releaseHostAdmissionIfIdle(appContext, operationId)
            }
        }
    }

    internal fun cancelAllOwned(context: Context) {
        val appContext = context.applicationContext
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            UidtDownloadJobService.cancelAllOwned(appContext)
        }
        ForegroundDownloadWorker.cancelAllOwned(appContext)
        WifiBoundDownloadWakeWorker.cancelAllOwned(appContext)
        val ownedOperationIds = buildSet {
            ownership.addIndexedOperationIdsTo(this)
            addAll(
                scheduling.deferredOperationIds()
            )
            synchronized(admission.executionAdmissionLock) {
                admission.addAdmittedOperationIdsTo(this)
            }
        }
        val idleOperationIds = synchronized(admission.executionAdmissionLock) {
            ownedOperationIds.filterNot(admission::isExecuting)
        }
        NPLogger.i("DownloadExecutionHost", "取消全部后台下载宿主: owned=${ownedOperationIds.size}, idle=${idleOperationIds.size}")
        idleOperationIds.forEach { operationId ->
            scheduling.releaseHostAdmissionIfIdle(appContext, operationId)
        }
        ownership.clearScheduleOwners()
        synchronized(ownership.backendOwnershipLock) {
            ownership.clearBackendOwners()
        }
        ownership.clearSongIndex()
        scheduling.clearDeferredRequests()
    }

    fun stopForSong(
        context: Context,
        songKey: String,
        preventReschedule: Boolean
    ) {
        val appContext = context.applicationContext
        buildList {
            ownership.operationForSong(songKey)?.let(::add)
            addAll(operationStore.findOperationIdsForSong(appContext, songKey))
        }.distinct().forEach { operationId ->
            stop(appContext, operationId, preventReschedule)
        }
    }

    fun stop(
        context: Context,
        operationId: String,
        preventReschedule: Boolean
    ) {
        stopInternal(
            context = context,
            operationId = operationId,
            preventReschedule = preventReschedule,
            cancelExecutionBackends = true
        )
    }

    internal fun stopForSystemRetry(
        context: Context,
        operationId: String
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        prepareSchedulerStop(normalizedId, preventReschedule = false)
        stopInternal(
            context = context,
            operationId = normalizedId,
            preventReschedule = false,
            cancelExecutionBackends = false
        )
    }

    internal fun prepareSchedulerStop(
        operationId: String,
        preventReschedule: Boolean
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        synchronized(admission.executionAdmissionLock) {
            if (!admission.isExecuting(normalizedId)) return
            if (preventReschedule) {
                admission.markExplicitSchedulerStop(normalizedId)
                admission.clearSystemRetryStop(normalizedId)
            } else if (!admission.isExplicitSchedulerStopPending(normalizedId)) {
                admission.markSystemRetryStop(normalizedId)
            }
        }
        // 先于 Job/Worker 的取消建立保留标记，避免宿主回调与下载收尾并发时删除 staging
        if (audioOperations().isCoreCommitted(normalizedId)) {
            // core 已经提交后，onStopJob 只能中断宿主，不得撤销增强阶段的引用所有权
            audioCancellation().clearOperationPauseForExecutionHost(normalizedId)
        } else {
            audioCancellation().pauseOperationDownloadForExecutionHost(normalizedId)
        }
    }

    fun externallyStoppedSongKeys(context: Context): Set<String> {
        return operationStore.stoppedSongKeys(context.applicationContext)
    }

    fun requiresExplicitResume(
        context: Context,
        operationId: String?
    ): Boolean {
        val normalizedId = operationId?.let(::normalizeDownloadOperationId) ?: return false
        val appContext = context.applicationContext
        val request = operationStore.read(appContext, normalizedId) ?: return false
        if (!request.userInitiated || sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return false
        }
        val state = operationStore.currentState(appContext, normalizedId)
        return shouldRequireExplicitResume(
            userInitiated = request.userInitiated,
            state = state,
            hasPendingUidtJob = hasPendingUidtJob(appContext, normalizedId),
            stopRequestedByUser = operationStore.isStopped(appContext, normalizedId),
            cancellationRequestedByUser = operationStore.isUserCancellationRequested(
                appContext,
                normalizedId
            ),
            resumePending = operationStore.isExplicitResumePending(appContext, normalizedId)
        )
    }

    fun operationIdForSong(context: Context, songKey: String): String? {
        return operationStore.findOperationIdForSong(
            context.applicationContext,
            songKey
        )
    }

    internal fun stopInternal(
        context: Context,
        operationId: String,
        preventReschedule: Boolean,
        cancelExecutionBackends: Boolean
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        val appContext = context.applicationContext
        val request = operationStore.read(appContext, normalizedId) ?: return
        PersistentDownloadClearFenceStore.withSchedulingPermit(
            context = appContext,
            onFenceActive = {
                cancel(appContext, normalizedId)
            },
            stableKey = request.song.stableKey(),
            operationId = normalizedId
        ) {
            val currentState = operationStore.currentState(appContext, normalizedId)
            if (!shouldHandleHostStop(currentState)) {
                // onStopJob 可能先于这里建立暂停标记。核心已提交时只清掉
                // 这个过期标记，不能让后台资产收尾被误判为用户取消
                audioCancellation().pauseOperationDownloadForExecutionHost(
                    operationId = normalizedId,
                    durableState = currentState
                )
                if (preventReschedule) {
                    WifiBoundDownloadWakeWorker.cancel(appContext, normalizedId)
                }
                if (cancelExecutionBackends) {
                    cancelExecutionBackends(appContext, normalizedId)
                }
                ownership.removeSongOperation(request.song.stableKey(), normalizedId)
                scheduling.releaseHostAdmissionIfIdle(appContext, normalizedId)
                return@withSchedulingPermit
            }
            ownership.indexOperation(request.song.stableKey(), normalizedId)
            val rescheduleBlocked = shouldBlockHostReschedule(
                preventReschedule = preventReschedule,
                alreadyStoppedByUser = operationStore.isStopped(appContext, normalizedId)
            )
            if (rescheduleBlocked) {
                WifiBoundDownloadWakeWorker.cancel(appContext, normalizedId)
            }
            val retryPrepared = if (rescheduleBlocked) {
                operationStore.markStopped(appContext, normalizedId)
                false
            } else {
                // 让暂停的 operation 成为队列刷新时唯一可恢复的任务
                operationStore.updateState(
                    context = appContext,
                    operationId = normalizedId,
                    state = "RETRYABLE",
                    errorCode = "HOST_STOPPED"
                )
            }
            NPLogger.i(
                "DownloadExecutionHost",
                "后台宿主停止下载: operationId=$normalizedId, song=${request.song.name}, state=$currentState, " +
                    "userStopped=$rescheduleBlocked, retryPrepared=$retryPrepared"
            )
            if (cancelExecutionBackends) {
                cancelExecutionBackends(appContext, normalizedId)
            }
            GlobalDownloadManager.stopDownloadOperation(
                context = appContext,
                songKey = request.song.stableKey(),
                expectedAttemptId = request.attemptId,
                rememberForRetry = retryPrepared,
                operationId = normalizedId,
                knownOperationState = currentState
            )
            if (rescheduleBlocked || !retryPrepared) {
                ownership.removeSongOperation(request.song.stableKey(), normalizedId)
            }
            scheduling.releaseHostAdmissionIfIdle(appContext, normalizedId)
        }
    }
}
