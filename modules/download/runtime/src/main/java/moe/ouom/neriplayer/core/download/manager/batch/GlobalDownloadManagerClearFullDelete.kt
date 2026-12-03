package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearFenceReleaseResult
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.catalog.cancelScheduledDownloadedSongsCatalogPersist
import moe.ouom.neriplayer.core.download.manager.catalog.persistConfirmedEmptyDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.persistDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.publishConfirmedDeleteRecoveryCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.publishDownloadedSongs
import moe.ouom.neriplayer.core.download.manager.runtime.wakeDownloadExecutionPump
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal fun GlobalDownloadManager.scheduleFullLibraryDeleteRecoveryAfterProviderCleanup(context: Context): Boolean {
    val cleanup = downloadClearProviderCleanupCoordinator.activeOrNull()
        ?.takeUnless { it.operation.isCompleted } ?: return false
    val shouldObserve = synchronized(deferredFullDeleteProviderCleanupRecoveryLock) {
        if (deferredFullDeleteProviderCleanup === cleanup.operation) {
            false
        } else {
            deferredFullDeleteProviderCleanup = cleanup.operation
            true
        }
    }
    if (!shouldObserve) {
        return true
    }
    val appContext = context.applicationContext
    cleanup.operation.invokeOnCompletion {
        val shouldResume = synchronized(deferredFullDeleteProviderCleanupRecoveryLock) {
            if (deferredFullDeleteProviderCleanup === cleanup.operation) {
                deferredFullDeleteProviderCleanup = null
                true
            } else {
                false
            }
        }
        if (
            shouldResume &&
                PersistentDownloadClearFenceStore.isActive(appContext) &&
                PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
        ) {
            deferredFullDeleteProviderCleanupRecoveryPending.set(true)
            scheduleDeferredFullLibraryDeleteRecovery(appContext)
        }
    }
    return true
}

internal suspend fun GlobalDownloadManager.isFullLibraryDeleteCancellationSettled(context: Context): Boolean {
    if (downloadClearProviderCleanupCoordinator.hasUnfinishedCleanup()) {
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
            AudioDownloadManager.isSongDownloadActive(identity.stableKey)
    }
}

internal fun GlobalDownloadManager.scheduleDeferredFullLibraryDeleteRecovery(context: Context) {
    if (!deferredFullDeleteRecoveryScheduled.compareAndSet(false, true)) {
        return
    }
    deferredFullDeleteProviderCleanupRecoveryPending.set(false)
    val appContext = context.applicationContext
    scope.launch {
        var recoveryProgressId = downloadedSongDeleteProgressMutable.value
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
                    requestAllDownloadTaskCancellation(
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
                    recoveryProgressId = downloadedSongDeleteProgressMutable.value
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
            deferredFullDeleteRecoveryScheduled.set(false)
            if (PersistentDownloadedSongDeleteIntentStore.hasPending(appContext) &&
                !downloadClearProviderCleanupCoordinator.hasUnfinishedCleanup()
            ) {
                markFullLibraryDeleteRecoveryFailed(recoveryProgressId)
            }
            if (
                deferredFullDeleteProviderCleanupRecoveryPending.compareAndSet(true, false)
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
private suspend fun GlobalDownloadManager.runWithFullLibraryDeleteLease(
    context: Context,
    block: suspend () -> Boolean
): Boolean = downloadedSongDeleteMutex.withLock {
    val lease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context)
        ?: return@withLock false
    try {
        block()
    } finally {
        lease.close()
    }
}

/** 只把本轮恢复跟踪的全库删除进度标为失败，之后新开始的删除不受影响 */
private fun GlobalDownloadManager.markFullLibraryDeleteRecoveryFailed(recoveryProgressId: Long?) {
    downloadedSongDeleteProgressMutable.update { progress ->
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
private suspend fun GlobalDownloadManager.releaseFinishedFullLibraryDeleteFence(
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
    requestAllDownloadTaskCancellation(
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

internal suspend fun GlobalDownloadManager.replayFullLibraryDeleteWithoutCatalog(context: Context): Boolean {
    val appContext = context.applicationContext
    val intent = PersistentDownloadedSongDeleteIntentStore.read(appContext) ?: return false
    val progress = downloadedSongDeleteProgressMutable.value
        ?.takeIf { it.fullLibraryDelete }
        ?: DownloadedSongDeleteProgress(
            deleteId = downloadedSongDeleteIdGenerator.incrementAndGet(),
            phase = DownloadedSongDeletePhase.READING_DELETE_PLAN,
            requestedSongCount = intent.targets.size,
            fullLibraryDelete = true
        ).also { downloadedSongDeleteProgressMutable.value = it }
    fun updateProgress(
        phase: DownloadedSongDeletePhase,
        total: Int? = null,
        completed: Int = 0,
        failed: Int = 0
    ) {
        downloadedSongDeleteProgressMutable.update { current ->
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
        managedDownloadDeletePlanner.buildFullLibraryDeletePlan(appContext)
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
    publishConfirmedDeleteRecoveryCatalog(appContext, intent, deletedReferences)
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
private suspend fun GlobalDownloadManager.finalizeFullLibraryDeleteReplay(appContext: Context): Boolean {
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
        publishDownloadedSongs(appContext, emptyList(), persistCatalog = false)
    }
    cancelScheduledDownloadedSongsCatalogPersist()
    val catalogPersisted = catalogPersistence.mutex.withLock {
        persistConfirmedEmptyDownloadedSongsCatalog(appContext)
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
    finishReleasedTaskClearState(appContext)
    wakeDownloadExecutionPump(appContext, "full_library_delete_released")
    return true
}

internal suspend fun GlobalDownloadManager.finishUnconfirmedFullLibraryDelete(context: Context): Boolean {
    val appContext = context.applicationContext
    if (!isFullLibraryDeleteCancellationSettled(appContext)) return false
    val clearEpoch = PersistentDownloadClearFenceStore.currentEpoch(appContext)
    cancelScheduledDownloadedSongsCatalogPersist()
    val catalogPersisted = catalogPersistence.mutex.withLock {
        persistDownloadedSongsCatalog(appContext, downloadedSongCatalog.songs.value)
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
    finishReleasedTaskClearState(appContext)
    wakeDownloadExecutionPump(appContext, "full_library_delete_unconfirmed")
    return true
}
