package moe.ouom.neriplayer.core.download.manager.batch.clear

import moe.ouom.neriplayer.core.download.manager.batch.*
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearOwnershipCapture
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearOwnership
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchClearCapture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.OperationIdentity
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.core.download.policy.shouldRetainDownloadClearVisibility
import moe.ouom.neriplayer.core.download.presentation.isDownloadTaskCancellationCandidate
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal class TaskClearSession(
    val appContext: Context,
    val purpose: DownloadClearPurpose,
    val forceConvergence: Boolean,
    val hadPersistedClearFence: Boolean,
    val persistedClearOwnership: DownloadClearOwnership?,
    val activeBatchJobsAtClearStart: Set<Job>,
    val clearToken: DownloadAdmissionGate.ClearToken,
    val taskPresentationToken: DownloadTaskStore.ClearPresentationToken,
    val clearOwnership: DownloadClearOwnership?,
    val clearFenceEpoch: Long?,
    var clearOwnerStableKeys: Set<String>,
    var preClearedTasks: List<DownloadTask>?
) {
    var retainClearVisibility = false
    var detachedFastTaskClear = false
}

internal class DownloadTaskClear(
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val catalogPublication: DownloadCatalogPublication,
    private val clearCoordinator: DownloadClearCoordinator,
    private val clearFence: DownloadClearFence,
    private val clearProgress: DownloadClearProgress,
    private val clearRecovery: DownloadClearRecovery,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val progressCheckpoints: DownloadProgressCheckpointState,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val downloadTaskClearConvergence: DownloadTaskClearConvergence
) {
    internal fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS,
        forceConvergence: Boolean = false
    ): Job {
        val appContext = DownloadHosts.environment.applicationContext
        // 全库删除先落盘删除意图再建立栅栏，不能把意图本身当成已有栅栏，
        // 否则 requestAllDownloadTaskCancellation 会返回等待自身释放的 Job
        val hadPersistedClearFence = PersistentDownloadClearFenceStore.hasPersistedFence(
            appContext
        )
        if (hadPersistedClearFence && !forceConvergence) {
            val activePurpose = PersistentDownloadClearFenceStore.activePurpose(appContext)
            if (
                activePurpose == DownloadClearPurpose.FULL_LIBRARY_DELETE &&
                    PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
            ) {
                clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(appContext)
            } else {
                clearRecovery.scheduleDeferredTaskClearRecovery(
                    context = appContext,
                    purpose = activePurpose
                )
            }
            NPLogger.d(
                TAG,
                "已有下载清空栅栏，复用当前恢复流程并等待完成: purpose=$activePurpose"
            )
            return scope.launch {
                awaitDownloadClearFenceRelease(appContext)
            }
        }
        val activeBatchJobsAtClearStart = batchPresentations.activeJobsSnapshot().toSet()
        val persistedClearOwnership = if (hadPersistedClearFence) {
            PersistentDownloadClearFenceStore.ownership(appContext)
        } else {
            null
        }
        // 先 hydrate 单调持久 epoch，避免进程重启后新的内存清空回退到旧代次
        PersistentDownloadClearFenceStore.currentEpoch(appContext)
        val clearToken = downloadAdmissionGate.beginClear()
        progressCheckpoints.latestProgressStore.clear()
        val preClearTasks = taskStore.currentTasks()
        val initialClearItemCount = maxOf(
            preClearTasks.size,
            persistedClearOwnership?.stableKeys?.size ?: 0
        )
        // 先发布高水位，再切换任务展示，避免页面出现 0% (0项)
        downloadClear.visibility.begin(
            token = clearToken,
            affectedItemCount = initialClearItemCount,
            totalItemCount = 0,
            purpose = purpose
        )
        // 清空代次先锁住任务存储，异步清理启动前也不会让旧回调重新建卡片
        val taskPresentationToken = taskStore.beginClearPresentation(
            cleanupStableKeys = persistedClearOwnership?.stableKeys
        )
        val clearOwnerStableKeys = taskPresentationToken.blockedStableKeys.toSet()
        val clearOwnership = if (purpose == DownloadClearPurpose.TASK_PROGRESS) {
            DownloadClearOwnership(
                operationIds = persistedClearOwnership?.operationIds.orEmpty(),
                stableKeys = clearOwnerStableKeys
            )
        } else {
            null
        }
        val clearFenceEpoch = if (clearToken.ownsClear) {
            PersistentDownloadClearFenceStore.beginClear(
                purpose = purpose,
                ownership = clearOwnership
            )
        } else {
            null
        }
        networkPolicy.dismissInterruptionRequest()
        if (!clearToken.ownsClear) {
            return scope.launch {
                downloadAdmissionGate.awaitClear(clearToken)
            }
        }
        val session = TaskClearSession(
            appContext = appContext,
            purpose = purpose,
            forceConvergence = forceConvergence,
            hadPersistedClearFence = hadPersistedClearFence,
            persistedClearOwnership = persistedClearOwnership,
            activeBatchJobsAtClearStart = activeBatchJobsAtClearStart,
            clearToken = clearToken,
            taskPresentationToken = taskPresentationToken,
            clearOwnership = clearOwnership,
            clearFenceEpoch = clearFenceEpoch,
            clearOwnerStableKeys = clearOwnerStableKeys,
            preClearedTasks = taskPresentationToken.visibleTasks
        )
        return scope.launch {
            runTaskClear(session)
        }
    }

    private suspend fun runTaskClear(
        session: TaskClearSession
    ) {
        with(session) {
            // 持久化、Room 和 Provider 工作都在下载管理器后台调度器执行
            // 持久栅栏必须在后台确认成功后才推进取消阶段
            val fenceActivatedImmediately = PersistentDownloadClearFenceStore.activate(
                context = appContext,
                ownership = clearOwnership
            )
            val startFastClearUndispatched =
                purpose == DownloadClearPurpose.TASK_PROGRESS &&
                !forceConvergence &&
                fenceActivatedImmediately
            if (fenceActivatedImmediately && !hadPersistedClearFence) {
                // 栅栏确认后立即保存高水位，进程被回收时页面仍能恢复细分进度
                downloadClear.visibility.markFencePersisted(clearToken)
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
            }
            try {
                executeTaskClear(
                    session,
                    fenceActivatedImmediately,
                    startFastClearUndispatched
                )
            } finally {
                finishTaskClearPresentation(session)
            }
        }
    }

    private suspend fun executeTaskClear(
        session: TaskClearSession,
        fenceActivatedImmediately: Boolean,
        startFastClearUndispatched: Boolean
    ) {
        with(session) {
            prepareTaskClearPresentation(session, startFastClearUndispatched)
            if (!ensureTaskClearFence(session, fenceActivatedImmediately)) return
            val batchClearCapture = beginTaskClearBatches(session) ?: return
            if (batchClearCapture.stableKeys.isNotEmpty()) {
                clearOwnerStableKeys = clearOwnerStableKeys + batchClearCapture.stableKeys
                taskStore.addClearPresentationOwnership(
                    token = taskPresentationToken,
                    stableKeys = batchClearCapture.stableKeys
                )
            }
            if (purpose == DownloadClearPurpose.TASK_PROGRESS) {
                clearRecovery.scheduleTaskClearHardDeadline(appContext)
            }
            downloadClear.visibility.markFencePersisted(clearToken)
            if (!startFastClearUndispatched) {
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                downloadClear.visibility.update(
                    token = clearToken,
                    phase = DownloadClearVisibility.ClearPhase.CANCELLING,
                    completedSteps = 1,
                    affectedItemCount = preClearedTasks?.size
                        ?: taskStore.currentTasks().size
                )
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                batchPresentations.clearBatchDownloadPresentation()
            }

            val capturedClearOwnership = if (
                purpose == DownloadClearPurpose.TASK_PROGRESS &&
                    !PersistentDownloadClearFenceStore.isOwnershipCaptureComplete(appContext)
            ) {
                captureTaskClearOwnership(session, batchClearCapture) ?: return
            } else {
                null
            }
            val initiallyVisibleTasks = preClearedTasks ?: taskStore.currentTasks()
            val initiallyCancellationTasks = initiallyVisibleTasks
                .filter(::isDownloadTaskCancellationCandidate)
            if (!startFastClearUndispatched) {
                taskStore.clearAllTasks()
            }
            detachCapturedTaskClear(session)
            if (tryFastTaskClear(session, initiallyVisibleTasks, startFastClearUndispatched)) return
            if (downloadTaskClearConvergence.convergeDurableTaskClear(
                    session, batchClearCapture, capturedClearOwnership,
                    initiallyVisibleTasks, initiallyCancellationTasks
                )
            ) {
                retainClearVisibility = true
                NPLogger.d(
                    TAG,
                    "下载清空本轮已退出，后台继续等待清理结果"
                )
                return
            }
            finalizeTaskClear(session, batchClearCapture)
        }
    }

    private suspend fun prepareTaskClearPresentation(
        session: TaskClearSession,
        startFastClearUndispatched: Boolean
    ) {
        with(session) {
            if (startFastClearUndispatched) {
                // 任务展示清空也要和启动恢复共用同一把锁，避免旧快照在清空后回填
                downloadAdmissionGate.runClear(clearToken) {
                    val visibleTasks = preClearedTasks ?: taskStore.currentTasks()
                    preClearedTasks = visibleTasks
                    cancelBatchDownloadJobsForClear(
                        batchJobs = activeBatchJobsAtClearStart,
                        reason = "cancel all download tasks"
                    )
                    batchPresentations.clearBatchDownloadPresentation()
                    taskStore.clearAllTasks()
                    downloadClear.visibility.markFencePersisted(clearToken)
                    downloadClear.visibility.update(
                        token = clearToken,
                        phase = DownloadClearVisibility.ClearPhase.CLEANING,
                        completedSteps = 2,
                        affectedItemCount = visibleTasks.size,
                        failedItemCount = 0,
                        completedItemCount = 0,
                        totalItemCount = maxOf(
                            visibleTasks.size,
                            clearOwnerStableKeys.size
                        )
                    )
                    // 交互路径只需写入一次持久进度，详细 Provider 清理不在这里执行
                    clearProgress.persistDownloadClearProgress(appContext, clearToken)
                }
            }
            if (!startFastClearUndispatched) {
                if (!hadPersistedClearFence) {
                    clearPersistedDownloadClearProgress(appContext)
                } else {
                    clearProgress.restoreDownloadClearProgress(appContext, clearToken)
                }
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
            }
        }
    }

    private suspend fun ensureTaskClearFence(
        session: TaskClearSession,
        fenceActivatedImmediately: Boolean
    ): Boolean {
        with(session) {
            val fenceActivated = fenceActivatedImmediately ||
                clearFence.activateDownloadClearFence(appContext)
            if (!fenceActivated) {
                val requestAbandoned = clearFenceEpoch?.let { epoch ->
                    PersistentDownloadClearFenceStore.abandonUnpersistedRequestIfCurrent(
                        context = appContext,
                        expectedEpoch = epoch
                    )
                } == true
                if (requestAbandoned) {
                    clearPersistedDownloadClearProgress(appContext)
                    NPLogger.e(
                        TAG,
                        "下载清空栅栏未能持久化，回收未落盘请求并保留任务"
                    )
                } else {
                    retainClearVisibility = true
                    downloadClear.visibility.update(
                        token = clearToken,
                        phase = DownloadClearVisibility.ClearPhase.CANCELLING,
                        completedSteps = 0,
                        affectedItemCount = taskStore.currentTasks().size,
                        failedItemCount = 1,
                        completedItemCount = 0,
                        totalItemCount = 1
                    )
                    clearProgress.persistDownloadClearProgress(appContext, clearToken)
                    NPLogger.e(
                        TAG,
                        "下载清空栅栏未能持久化，未删除任务或文件并等待下次恢复"
                    )
                }
                // 持久栅栏未确认时释放本进程闸门，让显式重试可以取得新的 owner
                downloadAdmissionGate.releaseFailedClear(clearToken)
                return false
            }
            return true
        }
    }

    private suspend fun beginTaskClearBatches(
        session: TaskClearSession
    ): DownloadBatchClearCapture? {
        with(session) {
            return try {
                withDownloadClearRoomTimeout(
                    operation = "mark download batches clearing"
                ) {
                    DownloadExecutionRoomStore.beginBatchClear(
                        context = appContext,
                        clearEpoch = requireNotNull(clearFenceEpoch)
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                retainClearVisibility = true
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
                    "下载批次进入 CLEARING 失败，保留 durable fence 等待恢复: " +
                        error.message,
                    error
                )
                null
            }
        }
    }

    private suspend fun captureTaskClearOwnership(
        session: TaskClearSession,
        batchClearCapture: DownloadBatchClearCapture
    ): DownloadClearOwnershipCapture? {
        with(session) {
            val clearStartedAtMs = PersistentDownloadClearFenceStore.requestedAtMs(
                appContext
            ) ?: System.currentTimeMillis()
            val capture = try {
                // owner 捕获属于 durable 收敛，使用独立的 Room 上限而非交互预算
                withDownloadClearRoomTimeout(
                    operation = "capture download clear ownership"
                ) {
                    captureDownloadClearOwnership(
                        context = appContext,
                        clearStartedAtMs = clearStartedAtMs
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "下载清空 owner 快照读取失败，保留栅栏等待重试: " +
                        error.message,
                    error
                )
                null
            }
            val captureWithBatchOwners = capture?.let { ownerCapture ->
                ownerCapture.copy(
                    operationIdentities = (
                        ownerCapture.operationIdentities +
                            batchClearCapture.operationIdentities
                        ).distinctBy(
                            OperationIdentity::operationId
                        )
                )
            }
            if (captureWithBatchOwners == null) {
                deferTaskClearOwnership(session, "下载清空 owner 快照未完成，保持持久栅栏后台重试")
                return null
            }
            val capturedStableKeys = clearOwnerStableKeys + captureWithBatchOwners.stableKeys
            clearOwnerStableKeys = capturedStableKeys
            taskStore.addClearPresentationOwnership(
                token = taskPresentationToken,
                stableKeys = capturedStableKeys
            )
            val ownershipPersisted = clearFenceEpoch?.let { epoch ->
                PersistentDownloadClearFenceStore.setOwnership(
                    context = appContext,
                    expectedEpoch = epoch,
                    ownership = DownloadClearOwnership(
                        operationIds = (
                            persistedClearOwnership?.operationIds.orEmpty() +
                                captureWithBatchOwners.operationIds
                            ).toSet(),
                        stableKeys = capturedStableKeys
                    )
                )
            } ?: false
            if (!ownershipPersisted) {
                deferTaskClearOwnership(session, "下载清空 owner 快照未能持久化，保持栅栏后台重试")
                return null
            }
            return captureWithBatchOwners
        }
    }

    private fun deferTaskClearOwnership(
        session: TaskClearSession,
        message: String
    ) {
        with(session) {
            retainClearVisibility = true
            val currentProgress = downloadClear.visibility.progress.value
            val captureProgressTotal = maxOf(
                currentProgress?.totalItemCount ?: 0,
                clearOwnerStableKeys.size,
                preClearedTasks?.size ?: 0,
                1
            )
            downloadClear.visibility.update(
                token = clearToken,
                phase = DownloadClearVisibility.ClearPhase.CLEANING,
                completedSteps = 2,
                affectedItemCount = maxOf(
                    clearOwnerStableKeys.size,
                    preClearedTasks?.size ?: 0,
                    currentProgress?.affectedItemCount ?: 0
                ),
                failedItemCount = 1,
                completedItemCount = 0,
                totalItemCount = captureProgressTotal
            )
            clearProgress.persistDownloadClearProgress(appContext, clearToken)
            clearRecovery.scheduleDeferredTaskClearRecovery(
                context = appContext,
                purpose = DownloadClearPurpose.TASK_PROGRESS
            )
            NPLogger.w(
                TAG,
                message
            )
        }
    }

    private fun detachCapturedTaskClear(
        session: TaskClearSession
    ) {
        with(session) {
            if (
                purpose == DownloadClearPurpose.TASK_PROGRESS &&
                    PersistentDownloadClearFenceStore
                        .isOwnershipCaptureComplete(appContext)
            ) {
                // owner 已持久化且任务展示已切走后，旧任务只能通过持久 owner
                // 收敛。不能让它们的 Provider I/O 继续阻止其他 stableKey 启动
                if (downloadAdmissionGate.detachClearForDurableRecovery(clearToken)) {
                    detachedFastTaskClear = true
                    NPLogger.d(
                        TAG,
                        "下载清空已脱离内存 gate，后台仅收敛已捕获 owner"
                    )
                }
            }
        }
    }

    private suspend fun tryFastTaskClear(
        session: TaskClearSession,
        initiallyVisibleTasks: List<DownloadTask>,
        startFastClearUndispatched: Boolean
    ): Boolean {
        with(session) {
            if (purpose == DownloadClearPurpose.TASK_PROGRESS && !forceConvergence) {
                val fastPhaseCompleted = try {
                    clearCoordinator.runFastTaskClearPhase(
                        context = appContext,
                        token = clearToken,
                        visibleTasks = initiallyVisibleTasks,
                        ownerStableKeys = clearOwnerStableKeys,
                        persistProgress = !startFastClearUndispatched
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    NPLogger.w(
                        TAG,
                        "下载清空快速阶段异常，转入持久收敛: ${error.message}",
                        error
                    )
                    false
                }
                if (fastPhaseCompleted) {
                    detachedFastTaskClear = true
                    // 分离的清理 Worker 还在确认没有活动临时产物，期间持久栅栏继续生效
                    clearRecovery.scheduleDeferredTaskClearRecovery(
                        context = appContext,
                        purpose = DownloadClearPurpose.TASK_PROGRESS
                    )
                    downloadAdmissionGate.releaseFailedClear(clearToken)
                    return true
                }
                NPLogger.w(
                    TAG,
                    "下载清空快速阶段未完成，转入有界收敛流程"
                )
            }
            return false
        }
    }

    private suspend fun finalizeTaskClear(
        session: TaskClearSession,
        batchClearCapture: DownloadBatchClearCapture
    ) {
        with(session) {
            val batchesFinalized = try {
                withDownloadClearRoomTimeout(
                    operation = "finalize cleared download batches"
                ) {
                    DownloadExecutionRoomStore.finalizeBatchClear(
                        context = appContext,
                        identities = batchClearCapture.identities
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "下载批次终态收敛失败，保留 durable fence 等待恢复: " +
                        error.message,
                    error
                )
                false
            }
            if (!batchesFinalized) {
                retainClearVisibility = true
                if (purpose == DownloadClearPurpose.TASK_PROGRESS) {
                    clearRecovery.scheduleDeferredTaskClearRecovery(
                        context = appContext,
                        purpose = purpose
                    )
                } else {
                    clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(appContext)
                }
                return
            }
            val fenceReleased = clearFence.clearDownloadClearFence(
                context = appContext,
                expectedEpoch = requireNotNull(clearFenceEpoch)
            )
            if (!fenceReleased) {
                retainClearVisibility = true
                val previousProgress = downloadClear.visibility.progress.value
                val affectedItemCount = maxOf(
                    previousProgress?.affectedItemCount ?: 0,
                    preClearedTasks?.size ?: 0,
                    clearOwnerStableKeys.size
                )
                val totalItemCount = maxOf(
                    previousProgress?.totalItemCount ?: 0,
                    affectedItemCount,
                    1
                )
                val failedItemCount = maxOf(
                    previousProgress?.failedItemCount ?: 0,
                    1
                ).coerceAtMost(totalItemCount)
                downloadClear.visibility.update(
                    token = clearToken,
                    phase = DownloadClearVisibility.ClearPhase.CLEANING,
                    completedSteps = 3,
                    affectedItemCount = affectedItemCount,
                    failedItemCount = failedItemCount,
                    completedItemCount = minOf(
                        previousProgress?.completedItemCount ?: 0,
                        (totalItemCount - failedItemCount).coerceAtLeast(0)
                    ),
                    totalItemCount = totalItemCount
                )
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
                NPLogger.e(
                    TAG,
                    "下载清空栅栏释放未确认，保留持久进度并等待下次恢复"
                )
                return
            }
            val finalProgress = downloadClear.visibility.progress.value
            val finalItemCount = finalProgress?.totalItemCount ?: 0
            downloadClear.visibility.update(
                token = clearToken,
                phase = DownloadClearVisibility.ClearPhase.PURGING,
                completedSteps = 4,
                affectedItemCount = finalProgress?.affectedItemCount
                    ?: preClearedTasks?.size
                    ?: 0,
                failedItemCount = 0,
                completedItemCount = finalItemCount,
                totalItemCount = finalItemCount
            )
            // 4/4 只保留在内存里用于本帧收尾，不能再持久化；finally 会立即结束横幅
            clearPersistedDownloadClearProgress(appContext)
            // 栅栏释放后只登记一次后台对账，清空交互路径不等待目录扫描
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
        }
    }

    private fun finishTaskClearPresentation(
        session: TaskClearSession
    ) {
        with(session) {
            // 任务清空横幅只归 TASK/FULL_LIBRARY 的持久 task fence 所有。
            // 全库删除的 delete intent 还在时可以继续阻断新下载，但不能让已经完成的
            // “清空下载任务 4/4”横幅永久挂住。
            val durableTaskClearFenceActive =
                PersistentDownloadClearFenceStore.isTaskProgressActive(appContext)
            if (detachedFastTaskClear && durableTaskClearFenceActive) {
                // 后台任务清空还未确认完成，保留横幅阻止旧任务快照重新出现
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
            } else if (shouldRetainDownloadClearVisibility(
                    retainInMemoryState = retainClearVisibility,
                    durableFenceActive = durableTaskClearFenceActive
                )
            ) {
                clearProgress.persistDownloadClearProgress(appContext, clearToken)
            } else {
                downloadClear.visibility.finish(clearToken)
            }
            if (!durableTaskClearFenceActive) {
                taskStore.finishClearPresentation(taskPresentationToken) {
                    !PersistentDownloadClearFenceStore.isTaskProgressActive(appContext) &&
                        downloadAdmissionGate.openTicketOrNull() == clearToken.generation
                }
            }
            // 快速阶段可能早于 runClear 取得互斥锁，释放仍活跃的 owner 会挡住后续请求
            downloadAdmissionGate.releaseFailedClear(clearToken)
            scheduling.wakeDownloadExecutionPump(appContext, "download_clear_released")
        }
    }
}
