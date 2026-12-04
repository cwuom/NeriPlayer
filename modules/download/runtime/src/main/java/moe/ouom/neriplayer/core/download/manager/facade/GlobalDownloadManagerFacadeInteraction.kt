package moe.ouom.neriplayer.core.download.manager.facade

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.policy.shouldPauseDownloadsForWifiDisconnect
import moe.ouom.neriplayer.core.download.policy.shouldRevokeMobileDataDownloadOverrideForWifiDisconnect
import moe.ouom.neriplayer.core.download.manager.admission.admitArtifactRecoveryMutation
import moe.ouom.neriplayer.core.download.manager.admission.dismissMobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadAdmissionTicketCurrent
import moe.ouom.neriplayer.core.download.manager.admission.promoteWaitingStorageMutationsForRecovery
import moe.ouom.neriplayer.core.download.manager.batch.markBatchDownloadPresentationTerminal
import moe.ouom.neriplayer.core.download.manager.batch.pauseDownloadTasksForNetworkPolicy
import moe.ouom.neriplayer.core.download.manager.batch.recoverPendingDownloadsOnCurrentNetwork
import moe.ouom.neriplayer.core.download.manager.batch.startBatchDownload
import moe.ouom.neriplayer.core.download.manager.catalog.hasBlockingActiveDownloadOperationsForRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.waitForActiveDownloadJobsToSettle
import moe.ouom.neriplayer.core.download.manager.catalog.waitForQueuedTasksToAttachToBatch
import moe.ouom.neriplayer.core.download.manager.recovery.reconcilePendingDownloadArtifacts
import moe.ouom.neriplayer.core.download.manager.recovery.recoverPendingResumableDownloads
import moe.ouom.neriplayer.core.download.manager.recovery.repairFinalizedDownloadedCoversFromRoot
import moe.ouom.neriplayer.core.download.manager.runtime.batchOperationIdForAttempt
import moe.ouom.neriplayer.core.download.manager.runtime.captureWifiBoundNetworkPolicySnapshot
import moe.ouom.neriplayer.core.download.manager.runtime.currentActiveNetworkPolicyTasks
import moe.ouom.neriplayer.core.download.manager.runtime.pauseActiveDownloadsForNetworkPolicyIfNeeded
import moe.ouom.neriplayer.core.download.manager.runtime.pauseActiveDownloadsForUnknownNetwork
import moe.ouom.neriplayer.core.download.manager.runtime.scheduleUserDownload
import moe.ouom.neriplayer.core.download.manager.runtime.wakeDownloadExecutionPump
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.core.download.presentation.shouldHandoffBlockedWifiRecoveryToSharedPump
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.MobileDataDownloadInterruptionRequest
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal fun GlobalDownloadManager.confirmTrafficRiskDownloadImpl(
    context: Context,
    request: TrafficRiskDownloadRequest
) {
    if (request.isBatch) {
        startBatchDownload(context, request.songs, skipTrafficRiskPrompt = true)
        return
    }
    request.songs.firstOrNull()?.let { song ->
        scheduleUserDownload(context, song, skipTrafficRiskPrompt = true)
    }
}

internal fun GlobalDownloadManager.updateTaskStatusImpl(
    songKey: String,
    status: DownloadStatus,
    expectedAttemptId: Long? = null,
    settleBatchPresentation: Boolean = true,
    operationId: String? = null,
    failureReason: DownloadFailureReason? = null
) {
    val updated = taskStore.updateTaskStatus(
        songKey = songKey,
        status = status,
        expectedAttemptId = expectedAttemptId,
        failureReason = failureReason
    )
    if ((!updated && operationId.isNullOrBlank()) || !settleBatchPresentation) {
        return
    }
    val terminalOperationId = operationId?.takeIf(String::isNotBlank)
        ?: batchOperationIdForAttempt(songKey, expectedAttemptId)
    when (status) {
        DownloadStatus.COMPLETED -> markBatchDownloadPresentationTerminal(
            songKey = songKey,
            attemptId = expectedAttemptId,
            terminalState = BatchDownloadTerminalState.COMPLETED,
            operationId = terminalOperationId
        )

        DownloadStatus.FAILED -> markBatchDownloadPresentationTerminal(
            songKey = songKey,
            attemptId = expectedAttemptId,
            terminalState = BatchDownloadTerminalState.FAILED,
            operationId = terminalOperationId
        )

        DownloadStatus.CANCELLED -> markBatchDownloadPresentationTerminal(
            songKey = songKey,
            attemptId = expectedAttemptId,
            terminalState = BatchDownloadTerminalState.CANCELLED,
            operationId = terminalOperationId
        )

        DownloadStatus.QUEUED,
        DownloadStatus.DOWNLOADING,
        DownloadStatus.WAITING_NETWORK -> Unit
    }
}

internal fun GlobalDownloadManager.clearBatchDownloadPresentationImpl(batchId: Long? = null) {
    if (batchId == null) {
        batchPresentations.forgetAllDurableIdentities()
    } else {
        batchPresentations.forgetDurableIdentity(batchId)
    }
    batchPresentations.update { presentations ->
        if (batchId == null) {
            emptyMap()
        } else {
            presentations - batchId
        }
    }
}

internal fun GlobalDownloadManager.interruptDownloadsForWifiDisconnectedImpl(
    callbackNetworkType: TrafficNetworkType?,
    networkGeneration: Long? = null
) {
    val appContext = DownloadHosts.environment.applicationContext
    val capturedNetworkGeneration = networkGeneration
        ?: AudioDownloadManager.networkRecovery.currentDownloadNetworkGeneration()
    val initialNetworkType = appContext.currentDownloadNetworkTypeOrNull()
    if (callbackNetworkType == null || initialNetworkType == null) {
        networkPolicy.revokeMobileDataOverride()
        scope.launch {
            pauseActiveDownloadsForUnknownNetwork(
                context = appContext,
                reason = "wifi_disconnected_unknown_network"
            )
        }
        return
    }
    if (!shouldRevokeMobileDataDownloadOverrideForWifiDisconnect(
            callbackNetworkType = callbackNetworkType,
            currentNetworkType = initialNetworkType
        )
    ) {
        NPLogger.d(
            TAG,
            "忽略未生效的 WIFI 断开回调: callbackType=$callbackNetworkType, " +
                "currentType=$initialNetworkType"
        )
        return
    }
    networkPolicy.revokeMobileDataOverride()
    scope.launch {
        val currentNetworkType = appContext.currentDownloadNetworkTypeOrNull()
        if (currentNetworkType == null) {
            pauseActiveDownloadsForUnknownNetwork(
                context = appContext,
                reason = "wifi_disconnected_network_snapshot_lost"
            )
            return@launch
        }
        if (!shouldPauseDownloadsForWifiDisconnect(
                callbackNetworkType = callbackNetworkType,
                currentNetworkType = currentNetworkType
            )
        ) {
            NPLogger.d(
                TAG,
                "忽略未生效的 WIFI 断开回调: callbackType=$callbackNetworkType, currentType=$currentNetworkType"
            )
            return@launch
        }
        NPLogger.w(
            TAG,
            "WIFI 已断开，开始快速收敛下载网络策略: " +
                "callbackType=$callbackNetworkType, currentType=$currentNetworkType"
        )
        pauseActiveDownloadsForNetworkPolicyIfNeeded(
            context = appContext,
            networkType = currentNetworkType,
            reason = "wifi_disconnected",
            networkGeneration = capturedNetworkGeneration
        )
    }
}

internal fun GlobalDownloadManager.continueDownloadsOnMobileDataImpl(
    context: Context,
    request: MobileDataDownloadInterruptionRequest
) {
    scope.launch {
        continueDownloadsOnMobileDataAndWake(context, request)
    }
}

internal suspend fun GlobalDownloadManager.continueDownloadsOnMobileDataAndWake(
    context: Context,
    request: MobileDataDownloadInterruptionRequest,
    database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
): Boolean {
    val appContext = context.applicationContext
    var accepted = false
    networkPolicy.interruptionRequestMutex.withLock {
        val currentRequest = networkPolicy.currentInterruptionRequest
        if (request.batchIdentities.isEmpty() &&
            (currentRequest?.id != request.id ||
                currentRequest.networkGeneration != request.networkGeneration)
        ) {
            return@withLock
        }
        val currentNetworkType = appContext.currentDownloadNetworkTypeOrNull()
        val currentGeneration = AudioDownloadManager.networkRecovery.currentDownloadNetworkGeneration()
        val identities = request.batchIdentities
            .distinct()
            .map { identity -> identity.toRoomBatchIdentity() }
        val allowedCount = if (identities.isEmpty()) {
            0
        } else {
            runCatching {
                DownloadExecutionRoomStore.allowBatchesMobileData(
                    context = appContext,
                    identities = identities,
                    expectedNetworkGeneration = request.networkGeneration,
                    networkGeneration = currentGeneration,
                    database = database
                )
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                NPLogger.w(
                    TAG,
                    "移动网络确认批次 CAS 失败: ${error.message}",
                    error
                )
                0
            }
        }
        if (identities.isNotEmpty() && allowedCount == 0) {
            NPLogger.w(
                TAG,
                "移动网络确认已无可恢复批次，保留当前任务状态: " +
                    "requestId=${request.id}, allowed=$allowedCount, expected=${identities.size}"
            )
            return@withLock
        }
        if (identities.isEmpty()) {
            synchronized(networkPolicy.wifiBoundPolicyMutationLock) {
                if (appContext.currentDownloadNetworkTypeOrNull() == currentNetworkType &&
                    AudioDownloadManager.networkRecovery.currentDownloadNetworkGeneration() == currentGeneration
                ) {
                    networkPolicy.advanceWifiBoundPolicyEpoch()
                    networkPolicy.allowMobileDataOverride()
                    dismissMobileDataDownloadInterruptionRequest()
                    accepted = true
                }
            }
        } else {
            synchronized(networkPolicy.wifiBoundPolicyMutationLock) {
                // 使确认之前捕获的断网快照失效，不能在新下载开始后再写回等待状态
                networkPolicy.advanceWifiBoundPolicyEpoch()
                if (currentRequest?.id == request.id ||
                    currentRequest?.batchIdentities == request.batchIdentities
                ) {
                    dismissMobileDataDownloadInterruptionRequest()
                }
            }
            // 批次许可已经落盘，之后发生的网络边沿只影响执行时机
            accepted = true
        }
    }
    if (!accepted) return false
    runCatching {
        DownloadExecutionRoomStore.clearRetryDeadlinesForImmediateRecovery(appContext, database)
    }.onFailure { error ->
        if (error is CancellationException) throw error
        NPLogger.w(TAG, "用户继续下载后清除退避失败，保留持久恢复: ${error.message}", error)
    }
    PostCoreDownloadRecoveryWorker.schedule(appContext)
    recoverPendingDownloadsOnCurrentNetwork(appContext)
    return true
}

internal fun GlobalDownloadManager.waitDownloadsForWifiImpl(request: MobileDataDownloadInterruptionRequest) {
    if (networkPolicy.currentInterruptionRequest?.id != request.id) {
        return
    }
    dismissMobileDataDownloadInterruptionRequest()
    networkPolicy.revokeMobileDataOverride()
    scope.launch {
        val appContext = DownloadHosts.environment.applicationContext
        val policySnapshot = captureWifiBoundNetworkPolicySnapshot(
            context = appContext,
            candidateTasks = currentActiveNetworkPolicyTasks()
        )
        val paused = pauseDownloadTasksForNetworkPolicy(
            context = appContext,
            policySnapshot = policySnapshot
        )
        if (!paused &&
            appContext.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI
        ) {
            recoverPendingDownloadsForNetworkRestored(
                context = appContext,
                reason = "user_wait_wifi_network_already_restored"
            )
        }
    }
}

internal suspend fun GlobalDownloadManager.recoverPendingDownloadsFromWifiWakeImpl(
    context: Context,
    admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
): Boolean {
    val appContext = context.applicationContext
    return try {
        withPendingDownloadRecoverySlot("wifi_wake") {
        if (admissionTicket == null ||
            !isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
        ) {
            return@withPendingDownloadRecoverySlot true
        }
        if (appContext.currentDownloadNetworkTypeOrNull() != TrafficNetworkType.WIFI) {
            return@withPendingDownloadRecoverySlot false
        }
        if (!onWifiBoundDownloadNetworkRestored(appContext, "wifi_wake")) {
            return@withPendingDownloadRecoverySlot false
        }
        promoteWaitingStorageMutationsForRecovery(
            context = appContext,
            admissionTicket = admissionTicket
        )
        if (!isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
            return@withPendingDownloadRecoverySlot true
        }
        if (!admitArtifactRecoveryMutation(appContext, admissionTicket) {
                repairFinalizedDownloadedCoversFromRoot(appContext)
            }
        ) {
            return@withPendingDownloadRecoverySlot true
        }
        if (!hasPendingRecoveryCandidates(appContext)) {
            true
        } else {
            reconcilePendingDownloadArtifacts(
                context = appContext,
                admissionTicket = admissionTicket
            )
            if (!isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                return@withPendingDownloadRecoverySlot true
            }
            waitForActiveDownloadJobsToSettle()
            waitForQueuedTasksToAttachToBatch()
            val hasBlockingActiveOperations = hasBlockingActiveDownloadOperationsForRecovery()
            if (shouldHandoffBlockedWifiRecoveryToSharedPump(
                    hasPendingCandidates = true,
                    hasBlockingActiveOperations = hasBlockingActiveOperations
                )
            ) {
                val pumpScheduled = wakeDownloadExecutionPump(
                    context = appContext,
                    reason = "wifi_wake_active_handoff"
                )
                NPLogger.d(
                    TAG,
                    "WIFI 唤醒仍有活动传输，已交给共享下载泵继续排队: " +
                        "pump=$pumpScheduled"
                )
                pumpScheduled
            } else {
                val accepted = recoverPendingResumableDownloads(
                    context = appContext,
                    reason = "wifi_wake",
                    admissionTicket = admissionTicket
                )
                if (!hasPendingRecoveryCandidates(appContext)) {
                    true
                } else {
                    NPLogger.d(
                        TAG,
                        "WIFI 唤醒恢复尚未成为终态，保留 WorkManager 重试: " +
                            "accepted=$accepted"
                    )
                    false
                }
            }
        }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        NPLogger.w(
            TAG,
            "WIFI 唤醒恢复失败，将由 WorkManager 重试: ${error.message}",
            error
        )
        false
    }
}
