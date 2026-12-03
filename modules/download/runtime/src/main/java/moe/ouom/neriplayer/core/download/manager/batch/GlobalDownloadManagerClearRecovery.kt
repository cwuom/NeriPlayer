package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearFenceReleaseResult
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.catalog.DeleteRecoveryCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_HARD_DEADLINE_MS
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS
import moe.ouom.neriplayer.core.download.policy.clear.hasDownloadClearExceededDeadline
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal class DownloadClearRecovery(
    private val scope: CoroutineScope,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val catalogPersistence: DownloadCatalogPersistenceState<FastIndexPersistenceRequest>,
    private val catalogPublication: DownloadCatalogPublication,
    private val catalogScan: DownloadCatalogScan,
    private val clearCoordinator: DownloadClearCoordinator,
    private val clearFence: DownloadClearFence,
    private val deleteRecoveryCatalog: DeleteRecoveryCatalog,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val scheduling: DownloadScheduling,
    private val port: DownloadClearRecoveryPort
) {
    internal fun scheduleFullLibraryDeleteRecoveryAfterProviderCleanup(context: Context): Boolean {
        val cleanup = downloadClear.providerCleanupCoordinator.activeOrNull()
            ?.takeUnless { it.operation.isCompleted } ?: return false
        val shouldObserve = downloadClear.observeFullDeleteProviderCleanup(cleanup.operation)
        if (!shouldObserve) {
            return true
        }
        val appContext = context.applicationContext
        cleanup.operation.invokeOnCompletion {
            val shouldResume = downloadClear.releaseFullDeleteProviderCleanup(cleanup.operation)
            if (
                shouldResume &&
                    PersistentDownloadClearFenceStore.isActive(appContext) &&
                    PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
            ) {
                downloadClear.markFullDeleteProviderCleanupRecoveryPending()
                scheduleDeferredFullLibraryDeleteRecovery(appContext)
            }
        }
        return true
    }

    internal suspend fun isFullLibraryDeleteCancellationSettled(context: Context): Boolean {
        if (downloadClear.providerCleanupCoordinator.hasUnfinishedCleanup()) {
            return false
        }
        if (assetEnrichmentCoordinator.activeOperationIds().isNotEmpty()) {
            return false
        }
        val cancellationIdentities = runCatching {
            DownloadExecutionRoomStore.listCancellationIdentitiesAnyLibrary(context)
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "全选删除恢复无法确认取消 owner，保留恢复意图: ${error.message}",
                error
            )
            return false
        }
        return cancellationIdentities.none { identity ->
            DownloadExecutionHosts.default.isExecuting(identity.operationId) ||
                audioOperations.isSongDownloadActive(identity.stableKey)
        }
    }

    internal fun scheduleDeferredFullLibraryDeleteRecovery(context: Context) {
        if (!downloadClear.tryScheduleDeferredFullDeleteRecovery()) {
            return
        }
        downloadClear.clearFullDeleteProviderCleanupRecoveryPending()
        val appContext = context.applicationContext
        scope.launch {
            var recoveryProgressId = downloadedSongDeletes.progress.value
                ?.takeIf { it.fullLibraryDelete }?.deleteId
            try {
                delay(100L.milliseconds)
                repeat(3) { attempt ->
                    if (!PersistentDownloadClearFenceStore.isActive(appContext)) {
                        return@launch
                    }
                    val intent = PersistentDownloadedSongDeleteIntentStore.read(appContext)
                    if (intent == null) {
                        if (!releaseFinishedFullLibraryDeleteFence(appContext, attempt)) {
                            NPLogger.e(TAG, "全选删除恢复意图不可读，保留栅栏等待下次启动")
                            return@launch
                        }
                        return@repeat
                    }
                    val currentRootKey = ManagedDownloadStorage.currentSnapshotCacheKey(appContext)
                    if (intent.rootKey != currentRootKey) {
                        NPLogger.e(
                            TAG,
                            "全选删除恢复意图与当前目录不匹配，保留栅栏: " +
                                "intentRoot=${intent.rootKey}, currentRoot=$currentRootKey"
                        )
                        return@launch
                    }
                    // 恢复路径不能再次调用 deleteDownloadedSongsWithResult。
                    // 该入口会重新建立全库删除会话，在已有 FULL fence 时等待
                    // 自身释放，形成递归等待。先单独收敛任务取消，再按目录快照
                    // 回放物理删除，完全不依赖 catalog
                    val cancellationSettled = withTimeoutOrNull(
                        DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS.milliseconds
                    ) {
                        port.requestAllDownloadTaskCancellation(
                            purpose = DownloadClearPurpose.FULL_LIBRARY_DELETE,
                            forceConvergence = true
                        ).join()
                        isFullLibraryDeleteCancellationSettled(appContext)
                    } == true
                    if (!cancellationSettled) {
                        val providerCleanupObserved =
                            scheduleFullLibraryDeleteRecoveryAfterProviderCleanup(appContext)
                        NPLogger.w(
                            TAG,
                            "全选删除恢复仍在等待旧清空，保留 fence 后续重试: " +
                                "attempt=${attempt + 1}/3, " +
                                "providerCleanupObserved=$providerCleanupObserved"
                        )
                        if (providerCleanupObserved) {
                            // 当前 Provider 调用仍持有目录 lease。等待 completion 回调
                            // 重新调度，避免每秒重复进入同一轮清空
                            return@launch
                        }
                        if (attempt < 2) {
                            delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                        }
                        return@repeat
                    }
                    if (!PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)) {
                        // 正常删除可能在本轮收敛期间完成并清掉 intent，回到循环开头确认栅栏已释放
                        return@repeat
                    }
                    val replayed = runWithFullLibraryDeleteLease(appContext) {
                        replayFullLibraryDeleteWithoutCatalog(appContext)
                    }
                    if (recoveryProgressId == null) {
                        recoveryProgressId = downloadedSongDeletes.progress.value
                            ?.takeIf { it.fullLibraryDelete }?.deleteId
                    }
                    if (replayed) {
                        NPLogger.i(TAG, "进程重启后的全选删除已按目录快照收敛")
                        return@launch
                    }
                    NPLogger.w(
                        TAG,
                        "进程重启后的全选删除仍有残留: attempt=${attempt + 1}/3"
                    )
                    if (attempt < 2) {
                        delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                    }
                }
                if (PersistentDownloadedSongDeleteIntentStore.hasPending(appContext) &&
                    PersistentDownloadedSongDeleteIntentStore.read(appContext) != null &&
                    runWithFullLibraryDeleteLease(appContext) {
                        finishUnconfirmedFullLibraryDelete(appContext)
                    }
                ) {
                    markFullLibraryDeleteRecoveryFailed(recoveryProgressId)
                    NPLogger.w(TAG, "全选删除复查仍有未确认引用，已归档并释放下载栅栏")
                    return@launch
                }
                NPLogger.w(TAG, "全选删除恢复达到本轮重试上限，保留持久意图")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "全选删除恢复失败，保留持久意图: ${error.message}",
                    error
                )
            } finally {
                downloadClear.finishDeferredFullDeleteRecovery()
                if (PersistentDownloadedSongDeleteIntentStore.hasPending(appContext) &&
                    !downloadClear.providerCleanupCoordinator.hasUnfinishedCleanup()
                ) {
                    markFullLibraryDeleteRecoveryFailed(recoveryProgressId)
                }
                if (
                    downloadClear.consumeFullDeleteProviderCleanupRecoveryPending()
                ) {
                    scheduleDeferredFullLibraryDeleteRecovery(appContext)
                }
            }
        }
    }

    /**
     * 在删除锁和目录删除 lease 内执行全库删除收尾，目录迁移占用 lease 时直接返回 false
     *
     * 正常删除和无 catalog 恢复共用同一把锁。否则恢复线程可能先删完引用，
     * 正常会话随后把空删除结果误判为失败并复活歌曲
     */
    private suspend fun runWithFullLibraryDeleteLease(
        context: Context,
        block: suspend () -> Boolean
    ): Boolean = downloadedSongDeletes.mutex.withLock {
        val lease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context)
            ?: return@withLock false
        try {
            block()
        } finally {
            lease.close()
        }
    }

    /** 只把本轮恢复跟踪的全库删除进度标为失败，之后新开始的删除不受影响 */
    private fun markFullLibraryDeleteRecoveryFailed(recoveryProgressId: Long?) {
        downloadedSongDeletes.updateProgress { progress ->
            progress?.takeIf { it.fullLibraryDelete && it.deleteId == recoveryProgressId }
                ?.copy(phase = DownloadedSongDeletePhase.FAILED) ?: progress
        }
    }

    /**
     * 释放已完成全库删除遗留的 FULL 栅栏，返回 false 表示不属于这种状态、调用方应保留栅栏
     *
     * intent 只在删除确认落盘或归档后才会消失，此时栅栏已经没有要保护的事务，
     * 例如 intent 清理后栅栏写盘失败。启动恢复用同样的强制收敛释放它，进程内若不处理，
     * 下载会一直被挡到下次启动。intent 文件仍在但读不出时不能走这里
     */
    private suspend fun releaseFinishedFullLibraryDeleteFence(
        context: Context,
        attempt: Int
    ): Boolean {
        if (PersistentDownloadedSongDeleteIntentStore.hasPending(context) ||
            !PersistentDownloadClearFenceStore.hasPersistedFence(context) ||
            PersistentDownloadClearFenceStore.activePurpose(context) !=
            DownloadClearPurpose.FULL_LIBRARY_DELETE
        ) {
            return false
        }
        // 不加超时地等待：收敛推迟时会回调本恢复入口，调度标记仍被本轮持有，
        // 回调直接返回，不会和收敛互相重新调度；重试次数由外层循环限定
        port.requestAllDownloadTaskCancellation(
            purpose = DownloadClearPurpose.FULL_LIBRARY_DELETE,
            forceConvergence = true
        ).join()
        if (PersistentDownloadClearFenceStore.hasPersistedFence(context)) {
            NPLogger.w(TAG, "已完成全选删除的下载栅栏本轮未释放: attempt=${attempt + 1}/3")
            if (attempt < 2) {
                delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
            }
        }
        return true
    }

    internal suspend fun replayFullLibraryDeleteWithoutCatalog(context: Context): Boolean {
        val appContext = context.applicationContext
        val intent = PersistentDownloadedSongDeleteIntentStore.read(appContext) ?: return false
        val progress = downloadedSongDeletes.progress.value
            ?.takeIf { it.fullLibraryDelete }
            ?: DownloadedSongDeleteProgress(
                deleteId = downloadedSongDeletes.nextDeleteId(),
                phase = DownloadedSongDeletePhase.READING_DELETE_PLAN,
                requestedSongCount = intent.targets.size,
                fullLibraryDelete = true
            ).also { downloadedSongDeletes.publishProgress(it) }
        fun updateProgress(
            phase: DownloadedSongDeletePhase,
            total: Int? = null,
            completed: Int = 0,
            failed: Int = 0
        ) {
            downloadedSongDeletes.updateProgress { current ->
                if (current?.deleteId != progress.deleteId) current else current.copy(
                    phase = phase,
                    totalReferenceCount = total,
                    completedReferenceCount = completed,
                    failedReferenceCount = failed
                )
            }
        }
        updateProgress(DownloadedSongDeletePhase.READING_DELETE_PLAN)
        val plan = try {
            ManagedDownloadStorage.buildFullLibraryDeletePlan(appContext)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(TAG, "无 catalog 全库删除快照失败: ${error.message}", error)
            return false
        }
        val requestedReferences = plan.requestedReferences
        if (!PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(
                appContext, ManagedDownloadStorage.currentSnapshotCacheKey(appContext), requestedReferences
            )) return false
        updateProgress(DownloadedSongDeletePhase.DELETING_REFERENCES, requestedReferences.size)
        val completed = AtomicInteger()
        val failed = AtomicInteger()
        val deletedReferences = try {
            if (requestedReferences.isEmpty()) {
                emptySet()
            } else {
                ManagedDownloadStorage.deleteFullLibraryReferences(
                    context = appContext,
                    references = requestedReferences,
                    onDeleteAttemptFinished = { _, deleted ->
                        if (deleted) completed.incrementAndGet() else failed.incrementAndGet()
                        updateProgress(
                            DownloadedSongDeletePhase.DELETING_REFERENCES,
                            requestedReferences.size, completed.get(), failed.get()
                        )
                    }
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(TAG, "无 catalog 全库删除引用失败: ${error.message}", error)
            return false
        }
        deleteRecoveryCatalog.publishConfirmedDeleteRecoveryCatalog(appContext, intent, deletedReferences)
        val remainingReferences = requestedReferences - deletedReferences
        if (remainingReferences.isNotEmpty() || !plan.snapshotComplete) {
            updateProgress(
                DownloadedSongDeletePhase.FAILED, requestedReferences.size,
                deletedReferences.size, maxOf(remainingReferences.size, plan.unresolvedPendingReferences.size)
            )
            NPLogger.w(
                TAG,
                "无 catalog 全库删除仍有未确认引用: " +
                    "requested=${requestedReferences.size}, " +
                    "remaining=${remainingReferences.size}, snapshotComplete=${plan.snapshotComplete}"
            )
            return false
        }
        updateProgress(DownloadedSongDeletePhase.FINALIZING, requestedReferences.size, deletedReferences.size)
        if (!finalizeFullLibraryDeleteReplay(appContext)) {
            return false
        }
        updateProgress(DownloadedSongDeletePhase.COMPLETED, requestedReferences.size, deletedReferences.size)
        return true
    }

    /**
     * 无 catalog 全库删除的收尾：artifact、fast index 和空 catalog 都确认后，依次清除删除意图与 fence
     *
     * 任一步未确认都返回 false 并保留恢复意图，下一轮恢复从快照重新回放
     */
    private suspend fun finalizeFullLibraryDeleteReplay(appContext: Context): Boolean {
        val artifactCleanup = runCatching {
            managedDownloadArtifactCoordinator
                .deleteAllAfterCancellationSettled(appContext)
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "无 catalog 全库删除 artifact 收尾失败: ${error.message}",
                error
            )
        }.getOrNull()
        if (artifactCleanup?.isComplete != true) {
            NPLogger.w(
                TAG,
                "无 catalog 全库删除发现活动 artifact 租约，保留恢复意图"
            )
            return false
        }
        val fastIndexCleared = runCatching {
            ManagedDownloadStorage.clearFastIndexForConfirmedEmptyLibrary(appContext)
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "无 catalog 全库删除 fast index 收尾失败: ${error.message}",
                error
            )
        }.getOrDefault(false)
        if (!fastIndexCleared) {
            return false
        }
        synchronized(downloadedSongCatalog.mutationLock) {
            catalogPublication.publishDownloadedSongs(appContext, emptyList(), persistCatalog = false)
        }
        catalogPublication.cancelScheduledDownloadedSongsCatalogPersist()
        val catalogPersisted = catalogPersistence.mutex.withLock {
            catalogScan.persistConfirmedEmptyDownloadedSongsCatalog(appContext)
        }
        if (!catalogPersisted) {
            NPLogger.w(TAG, "无 catalog 全库删除 catalog 未确认落盘，保留恢复意图")
            return false
        }
        if (!PersistentDownloadedSongDeleteIntentStore.clear(appContext)) {
            NPLogger.w(TAG, "无 catalog 全库删除恢复意图未清理，保留栅栏")
            return false
        }
        if (PersistentDownloadClearFenceStore.hasPersistedFence(appContext) &&
            !PersistentDownloadClearFenceStore.clear(appContext)
        ) {
            NPLogger.w(TAG, "无 catalog 全库删除栅栏未释放，等待下次恢复")
            return false
        }
        clearPersistedDownloadClearProgress(appContext)
        clearFence.finishReleasedTaskClearState(appContext)
        scheduling.wakeDownloadExecutionPump(appContext, "full_library_delete_released")
        return true
    }

    internal suspend fun finishUnconfirmedFullLibraryDelete(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!isFullLibraryDeleteCancellationSettled(appContext)) return false
        val clearEpoch = PersistentDownloadClearFenceStore.currentEpoch(appContext)
        catalogPublication.cancelScheduledDownloadedSongsCatalogPersist()
        val catalogPersisted = catalogPersistence.mutex.withLock {
            catalogScan.persistDownloadedSongsCatalog(appContext, downloadedSongCatalog.songs.value)
        }
        if (!catalogPersisted ||
            !PersistentDownloadedSongDeleteIntentStore.archiveUnconfirmed(appContext, clearEpoch)
        ) {
            return false
        }
        var fenceReleased = false
        for (attempt in 1..DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS) {
            when (PersistentDownloadClearFenceStore.clearIfCurrent(appContext, clearEpoch)) {
                DownloadClearFenceReleaseResult.RELEASED -> {
                    fenceReleased = true
                    break
                }
                DownloadClearFenceReleaseResult.SUPERSEDED -> return false
                DownloadClearFenceReleaseResult.FAILED -> {
                    if (attempt < DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS) {
                        delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                    }
                }
            }
        }
        if (!fenceReleased) return false
        clearPersistedDownloadClearProgress(appContext)
        clearFence.finishReleasedTaskClearState(appContext)
        scheduling.wakeDownloadExecutionPump(appContext, "full_library_delete_unconfirmed")
        return true
    }

    internal fun scheduleDeferredTaskClearRecovery(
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
                if (clearFence.finishReleasedTaskClearState(appContext)) {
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
                        port.requestAllDownloadTaskCancellation(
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
                    if (clearFence.finishReleasedTaskClearState(appContext)) {
                        return@launch
                    }
                    delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                }
                clearFence.finishReleasedTaskClearState(appContext)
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

    internal fun scheduleTaskClearHardDeadline(context: Context) {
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

    internal fun escalateExpiredTaskClear(context: Context): Boolean {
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
            clearCoordinator.stopDownloadExecutionImmediately(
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
}

internal interface DownloadClearRecoveryPort {
    fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS,
        forceConvergence: Boolean = false
    ): Job
}
