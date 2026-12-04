package moe.ouom.neriplayer.core.download.manager.batch.clear

import moe.ouom.neriplayer.core.download.manager.batch.*
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearOwnershipCapture
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearOwnership
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchClearCapture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.StateEntry
import moe.ouom.neriplayer.core.download.manager.batch.request.clearPendingDownloadQueue
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.policy.clear.DownloadClearRoomTimeoutException
import moe.ouom.neriplayer.core.download.policy.clear.shouldDeferDownloadClearAfterConvergenceRound
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.core.download.presentation.isDownloadTaskCancellationCandidate
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import moe.ouom.neriplayer.data.model.stableKey

private class TaskClearConvergence(
    persistedClearOwnership: DownloadClearOwnership?,
    val capturedClearOwnership: DownloadClearOwnershipCapture?,
    batchClearCapture: DownloadBatchClearCapture,
    activeBatchJobsAtClearStart: Set<Job>,
    val initiallyVisibleTasks: List<DownloadTask>,
    val initiallyCancellationTasks: List<DownloadTask>
) {
    val cancellationTasksBySongKey = linkedMapOf<String, DownloadTask>()
    val clearOperationIds = linkedSetOf<String>().apply {
        addAll(persistedClearOwnership?.operationIds.orEmpty())
        addAll(capturedClearOwnership?.operationIds.orEmpty())
        addAll(batchClearCapture.operationIdentities.map { it.operationId })
    }
    val clearOperationRequests = linkedMapOf<String, DownloadExecutionRequest>()
    // operation payload 在轻量 owner 捕获后按 operationId 分批读取，
    // 避免清空开始时一次性解析全部 sourceHintJson
    val clearSongKeys = linkedSetOf<String>()
    val clearWorkingFilesBySongKey = linkedMapOf<String, MutableSet<File>>()
    init {
        capturedClearOwnership?.pendingWorkingDownloads?.forEach { pending ->
            val songKey = pending.song.stableKey()
            clearWorkingFilesBySongKey
                .getOrPut(songKey) { linkedSetOf() }
                .add(pending.workingFile)
        }
    }
    val clearBatchJobs = activeBatchJobsAtClearStart.toMutableSet()
    val cancellationGenerations = linkedMapOf<String, Long?>()
    var initialHostCancellationSnapshotCaptured = false
    var clearConvergenceRound = 0
    var clearDeferredForRetry = false
}

private class TaskClearRoundTasks(
    val cancellationTasks: List<DownloadTask>,
    val visibleSongKeys: Set<String>,
    val newlyDiscoveredOperationIds: MutableSet<String>
)

internal class DownloadTaskClearConvergence(
    private val clearCoordinator: DownloadClearCoordinator,
    private val clearFence: DownloadClearFence,
    private val clearProgress: DownloadClearProgress,
    private val clearRecovery: DownloadClearRecovery,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val downloadTaskCancellation: DownloadTaskCancellation
) {
    internal suspend fun convergeDurableTaskClear(
        session: TaskClearSession,
        batchClearCapture: DownloadBatchClearCapture,
        capturedClearOwnership: DownloadClearOwnershipCapture?,
        initiallyVisibleTasks: List<DownloadTask>,
        initiallyCancellationTasks: List<DownloadTask>
    ): Boolean {
        with(session) {
            lateinit var convergence: TaskClearConvergence
            downloadAdmissionGate.runClear(clearToken) {
                convergence = TaskClearConvergence(
                    persistedClearOwnership, capturedClearOwnership, batchClearCapture,
                    activeBatchJobsAtClearStart, initiallyVisibleTasks, initiallyCancellationTasks
                )
                convergeTaskClearLoop(session, convergence)
            }
            return convergence.clearDeferredForRetry
        }
    }

    private fun deferClearForRetry(
        session: TaskClearSession,
        convergence: TaskClearConvergence,
        reason: String,
        failedItemCount: Int
    ) {
        with(session) {
            with(convergence) {
                clearDeferredForRetry = true
                val previousProgress = downloadClear.visibility.progress.value
                val totalItems = maxOf(
                    previousProgress?.totalItemCount ?: 0,
                    failedItemCount.coerceAtLeast(1)
                )
                val completedItems = maxOf(
                    previousProgress?.completedItemCount ?: 0,
                    (totalItems - failedItemCount).coerceAtLeast(0)
                ).coerceAtMost(totalItems)
                downloadClear.visibility.update(
                    token = clearToken,
                    phase = DownloadClearVisibility.ClearPhase.CLEANING,
                    completedSteps = 2,
                    affectedItemCount = maxOf(
                        clearSongKeys.size,
                        previousProgress?.affectedItemCount ?: 0
                    ),
                    failedItemCount = failedItemCount.coerceAtMost(totalItems),
                    completedItemCount = completedItems,
                    totalItemCount = totalItems
                )
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                NPLogger.d(
                    TAG,
                    "下载清空已交给持久恢复，保留本轮 owner: " +
                        "round=$clearConvergenceRound, failed=$failedItemCount, " +
                        "reason=$reason"
                )
            }
        }
    }

    private suspend fun convergeTaskClearLoop(
        session: TaskClearSession,
        convergence: TaskClearConvergence
    ) {
        with(session) {
            with(convergence) {
                while (true) {
                    if (!PersistentDownloadClearFenceStore.isTaskClearActive(appContext)) {
                        return
                    }
                    try {
                        val roundTasks = captureTaskClearRoundTasks(session, convergence)
                        val cancellationCandidates = recordTaskClearRoundCancellation(
                            session, convergence, roundTasks
                        )
                        val settlement = settleTaskClearRound(
                            session, convergence, roundTasks.cancellationTasks,
                            cancellationCandidates
                        )
                        if (!settlement.isSettled) {
                            if (handleUnsettledTaskClear(session, convergence, settlement)) continue
                            return
                        }
                        purgeSettledTaskClear(session, convergence)
                        return
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (timeout: DownloadClearRoomTimeoutException) {
                        deferClearForRetry(
                            session,
                            convergence,
                            reason = "room_timeout",
                            failedItemCount = clearSongKeys.size.coerceAtLeast(1)
                        )
                        if (purpose == DownloadClearPurpose.TASK_PROGRESS) {
                            clearRecovery.scheduleDeferredTaskClearRecovery(
                                context = appContext,
                                purpose = purpose
                            )
                        } else {
                            clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(appContext)
                        }
                        NPLogger.w(
                            TAG,
                            "下载清空 Room 查询超时，保留 durable fence 等待后台恢复: " +
                                timeout.message
                        )
                        return
                    } catch (error: Exception) {
                        clearConvergenceRound += 1
                        val failureReason = if (error is java.io.IOException) {
                            "io_exception"
                        } else {
                            "exception"
                        }
                        NPLogger.e(
                            TAG,
                            "下载清空流程失败，保持栅栏并重试: ${error.message}",
                            error
                        )
                        if (shouldDeferDownloadClearAfterConvergenceRound(clearConvergenceRound)) {
                            deferClearForRetry(
                                session,
                                convergence,
                                reason = failureReason,
                                failedItemCount = clearSongKeys.size.coerceAtLeast(1)
                            )
                            return
                        }
                        taskStore.clearAllTasks()
                        clearCoordinator.stopDownloadExecutionImmediately(
                            context = appContext,
                            reason = "retrying failed download clear",
                            stableKeys = clearOwnerStableKeys,
                            operationIds = clearOperationIds
                        )
                        delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                    }
                }
            }
        }
    }

    private suspend fun captureTaskClearRoundTasks(
        session: TaskClearSession,
        convergence: TaskClearConvergence
    ): TaskClearRoundTasks {
        with(session) {
            with(convergence) {
                clearSongKeys += clearOwnerStableKeys
                val lateVisibleTasks = taskStore.currentTasks().filter { task ->
                    task.song.stableKey() in clearOwnerStableKeys
                }
                val lateCancellationTasks = lateVisibleTasks
                    .filter(::isDownloadTaskCancellationCandidate)
                (initiallyCancellationTasks + lateCancellationTasks).forEach { task ->
                    cancellationTasksBySongKey[task.song.stableKey()] = task
                }
                val cancellationTasks = cancellationTasksBySongKey.values.toList()
                taskStore.clearAllTasks()
                val visibleSongKeys = (initiallyVisibleTasks + lateVisibleTasks)
                    .mapTo(linkedSetOf()) { task -> task.song.stableKey() }
                val allOperationIdentities = if (
                    initialHostCancellationSnapshotCaptured ||
                        capturedClearOwnership != null
                ) {
                    emptyList()
                } else {
                    withDownloadClearRoomTimeout(
                        operation = "list operation identities for clear"
                    ) {
                        DownloadExecutionRoomStore.listOperationIdentitiesForStableKeys(
                            context = appContext,
                            stableKeys = clearOwnerStableKeys
                        )
                    }
                }
                val newlyDiscoveredOperationIds = linkedSetOf<String>()
                allOperationIdentities.forEach { identity ->
                    if (clearOperationIds.add(identity.operationId)) {
                        newlyDiscoveredOperationIds += identity.operationId
                    }
                    clearSongKeys += identity.stableKey
                }
                if (
                    !initialHostCancellationSnapshotCaptured &&
                        !PersistentDownloadClearFenceStore
                            .isOwnershipCaptureComplete(appContext)
                ) {
                    clearFenceEpoch?.let { epoch ->
                        PersistentDownloadClearFenceStore.setOwnership(
                            context = appContext,
                            expectedEpoch = epoch,
                            ownership = DownloadClearOwnership(
                                operationIds = clearOperationIds,
                                stableKeys = clearOwnerStableKeys
                            )
                        )
                    }
                }
                val pendingWorkingDownloads = ManagedDownloadStorage
                    .listPendingResumableDownloads(appContext)
                    .filter { pendingDownload ->
                        pendingDownload.song.stableKey() in clearOwnerStableKeys
                    }
                pendingWorkingDownloads.forEach { pendingDownload ->
                    val songKey = pendingDownload.song.stableKey()
                    clearSongKeys += songKey
                    clearWorkingFilesBySongKey
                        .getOrPut(songKey) { linkedSetOf() }
                        .add(pendingDownload.workingFile)
                }
                return TaskClearRoundTasks(cancellationTasks, visibleSongKeys, newlyDiscoveredOperationIds)
            }
        }
    }

    private suspend fun recordTaskClearRoundCancellation(
        session: TaskClearSession,
        convergence: TaskClearConvergence,
        roundTasks: TaskClearRoundTasks
    ): List<StateEntry> {
        with(session) {
            with(convergence) {
                val newlyDiscoveredOperationIds = roundTasks.newlyDiscoveredOperationIds
                val cancellationSnapshot = clearFence.requestAllDownloadOperationCancellation(
                    context = appContext,
                    operationIds = clearOperationIds
                )
                val cancellationCandidates = cancellationSnapshot.entries
                cancellationSnapshot.operationIds.forEach { operationId ->
                    if (clearOperationIds.add(operationId)) {
                        newlyDiscoveredOperationIds += operationId
                    }
                }
                cancellationCandidates.forEach { entry ->
                    clearOperationRequests[entry.request.operationId] = entry.request
                }
                // 快速阶段已把可取消任务写为 CANCEL_REQUESTED，跨提交边界的
                // 任务则只保留用户停止标记。两者都不会再次出现在取消快照里，
                // 但仍需带着 lease 身份进入后台收敛，避免下一次下载被旧 claim 阻塞
                withDownloadClearRoomTimeout(
                    operation = "read clear operation snapshots"
                ) {
                    DownloadExecutionRoomStore.readOperationSnapshots(
                        context = appContext,
                        operationIds = newlyDiscoveredOperationIds
                    )
                }.values
                    .filter { snapshot ->
                        snapshot.state == "CANCEL_REQUESTED" ||
                            snapshot.state in CLEAR_LEASE_RELEASE_OPERATION_STATES
                    }
                    .forEach { snapshot ->
                        clearOperationRequests.putIfAbsent(
                            snapshot.request.operationId,
                            snapshot.request
                        )
                }
                clearSongKeys += roundTasks.visibleSongKeys
                clearSongKeys += cancellationSnapshot.stableKeys
                if (!initialHostCancellationSnapshotCaptured) {
                    // 在首次 Provider 扫描前先写入真实高水位，避免长扫描期间
                    // 页面一直显示 0% (0 项) 而被误判成卡死
                    val initialProgressTotal = maxOf(
                        clearSongKeys.size,
                        initiallyVisibleTasks.size,
                        1
                    )
                    downloadClear.visibility.update(
                        token = clearToken,
                        phase = DownloadClearVisibility.ClearPhase.CLEANING,
                        completedSteps = 2,
                        affectedItemCount = clearSongKeys.size,
                        failedItemCount = 0,
                        completedItemCount = 0,
                        totalItemCount = initialProgressTotal
                    )
                    clearProgress.persistDownloadClearProgress(appContext, clearToken)
                }
                val newlyDiscoveredSongKeys = clearSongKeys.filterTo(linkedSetOf()) { songKey ->
                    songKey !in cancellationGenerations
                }
                newlyDiscoveredSongKeys.forEach(downloadCancellation::markCancelled)
                val newlyDiscoveredCancellation =
                    downloadTaskCancellation.invalidateDownloadRequestGenerations(newlyDiscoveredSongKeys)
                val newlyDiscoveredGenerations =
                    newlyDiscoveredCancellation.generationsBySongKey
                newlyDiscoveredGenerations.forEach { (songKey, generation) ->
                    cancellationGenerations.putIfAbsent(songKey, generation)
                }
                clearPendingDownloadQueue(
                    context = appContext,
                    stableKeys = clearOwnerStableKeys
                )
                if (!initialHostCancellationSnapshotCaptured) {
                    clearCoordinator.stopDownloadExecutionImmediately(
                        context = appContext,
                        reason = "durable download cancellation recorded",
                        stableKeys = clearOwnerStableKeys,
                        operationIds = clearOperationIds
                    )
                } else if (newlyDiscoveredOperationIds.isNotEmpty()) {
                    DownloadExecutionHosts.default.cancelAll(
                        context = appContext,
                        operationIds = newlyDiscoveredOperationIds
                    )
                }
                initialHostCancellationSnapshotCaptured = true
                return cancellationCandidates
            }
        }
    }

    private suspend fun settleTaskClearRound(
        session: TaskClearSession,
        convergence: TaskClearConvergence,
        cancellationTasks: List<DownloadTask>,
        cancellationCandidates: List<StateEntry>
    ): DownloadClearSettlement {
        with(session) {
            with(convergence) {
                val finalizedCancellationCount =
                    withDownloadClearRoomTimeout(
                        operation = "finalize clear cancellations"
                    ) {
                        DownloadExecutionRoomStore.finalizeRequestedCancellations(
                            context = appContext,
                            operationIds = clearOperationIds
                        )
                    }
                cancelBatchDownloadJobsForClear(
                    batchJobs = clearBatchJobs,
                    reason = "cancel all download tasks"
                )
                clearSongKeys.forEach(audioCancellation::cancelSongDownload)
                taskStore.clearAllTasks()
                downloadClear.visibility.update(
                    token = clearToken,
                    phase = DownloadClearVisibility.ClearPhase.CLEANING,
                    completedSteps = 2,
                    affectedItemCount = clearSongKeys.size
                )
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                NPLogger.d(
                    TAG,
                    "取消全部下载任务: memory=${cancellationTasks.size}, " +
                        "operations=${cancellationCandidates.size}, " +
                        "finalized=$finalizedCancellationCount, " +
                        "batchJobs=${clearBatchJobs.size}"
                )
                val settlement = clearCoordinator.cancelDownloadTasksInBackground(
                    context = appContext,
                    tasks = cancellationTasks,
                    batchJobs = clearBatchJobs,
                    additionalSongKeys = clearSongKeys,
                    cancelledSongKeysSnapshot = clearSongKeys,
                    cancellationGenerations = cancellationGenerations,
                    operationRequests = clearOperationRequests.values,
                    executionOperationIds = clearOperationIds,
                    workingFilesBySongKey = clearWorkingFilesBySongKey,
                    clearToken = clearToken,
                    skipProviderArtifactCleanup =
                        purpose == DownloadClearPurpose.FULL_LIBRARY_DELETE
                )
                clearProgress.updateDownloadClearSettlementProgress(
                    context = appContext,
                    token = clearToken,
                    affectedItemCount = clearSongKeys.size,
                    settlement = settlement
                )
                return settlement
            }
        }
    }

    private suspend fun handleUnsettledTaskClear(
        session: TaskClearSession,
        convergence: TaskClearConvergence,
        settlement: DownloadClearSettlement
    ): Boolean {
        with(session) {
            with(convergence) {
                if (settlement.providerCleanupInFlight) {
                    deferClearForRetry(
                        session,
                        convergence,
                        reason = "provider_cleanup_in_flight",
                        failedItemCount = settlement.residualPendingArtifactCount
                            .coerceAtLeast(1)
                    )
                    when (purpose) {
                        DownloadClearPurpose.TASK_PROGRESS -> {
                            clearRecovery.scheduleDeferredTaskClearRecovery(
                                context = appContext,
                                purpose = purpose
                            )
                        }

                        DownloadClearPurpose.FULL_LIBRARY_DELETE -> {
                            clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(appContext)
                        }
                    }
                    return false
                }
                clearConvergenceRound += 1
                NPLogger.w(
                    TAG,
                    "下载清空仍在等待执行收敛: activeSongs=" +
                        "${settlement.activeSongKeys.size}, activeOperations=" +
                        "${settlement.activeOperationIds.size}, " +
                        "batchJobsSettled=${settlement.batchJobsSettled}, " +
                        "residualWorking=${settlement.residualWorkingSongKeys.size}, " +
                        "residualPending=" +
                        settlement.residualPendingArtifactCount
                )
                if (shouldDeferDownloadClearAfterConvergenceRound(clearConvergenceRound)) {
                    deferClearForRetry(
                        session,
                        convergence,
                        reason = "residual_artifacts_or_active_execution",
                        failedItemCount = (
                            settlement.residualPendingArtifactCount +
                                settlement.residualWorkingSongKeys.size +
                                settlement.activeSongKeys.size +
                                settlement.activeOperationIds.size
                            ).coerceAtLeast(1)
                    )
                    return false
                }
                taskStore.clearAllTasks()
                clearCoordinator.stopDownloadExecutionImmediately(
                    context = appContext,
                    reason = "waiting for download clear convergence",
                    stableKeys = clearOwnerStableKeys,
                    operationIds = clearOperationIds
                )
                delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                return true
            }
        }
    }

    private suspend fun purgeSettledTaskClear(
        session: TaskClearSession,
        convergence: TaskClearConvergence
    ) {
        with(session) {
            with(convergence) {
                downloadClear.visibility.update(
                    token = clearToken,
                    phase = DownloadClearVisibility.ClearPhase.PURGING,
                    completedSteps = 3,
                    affectedItemCount = clearSongKeys.size
                )
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                val deletedOperationCount =
                    withDownloadClearRoomTimeout(
                        operation = "purge cleared download operations"
                    ) {
                        DownloadExecutionRoomStore.purgeFullyClearedOperations(
                            context = appContext,
                            operationIds = clearOperationIds
                        )
                    }
                clearSongKeys.forEach(downloadCancellation::unmarkCancelled)
                NPLogger.d(
                    TAG,
                    "下载清空已物理移除持久任务: operations=$deletedOperationCount, " +
                        "songs=${clearSongKeys.size}"
                )
                taskStore.clearAllTasks()
                // 3/4 表示文件与 Room 已经清理完成。4/4 必须等 durable fence
                // 真正释放后再发布，避免留下“4/4 + fence 仍激活”的持久死状态
            }
        }
    }
}
