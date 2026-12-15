package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadPendingRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadNetworkPolicy
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.NETWORK_POLICY_OPERATION_STATES
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.policy.shouldContinueWifiRecoveryProbe
import moe.ouom.neriplayer.core.download.presentation.shouldHandoffBlockedWifiRecoveryToSharedPump
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val WIFI_RECOVERY_PROBE_DELAY_MS = 300L

internal const val WIFI_RECOVERY_PROBE_ATTEMPTS = 6

internal fun resolveBatchWaitingOperationStableKeyImpl(
    directRequest: DownloadExecutionRequest?,
    metadataStableKey: String?,
    identityStableKey: String?
): String? {
    return directRequest?.song?.stableKey()?.trim()?.takeIf(String::isNotBlank)
        ?: metadataStableKey?.trim()?.takeIf(String::isNotBlank)
        ?: identityStableKey?.trim()?.takeIf(String::isNotBlank)
}

internal fun isBatchWaitingOperationReadableImpl(
    directRequest: DownloadExecutionRequest?,
    metadataAvailable: Boolean,
    stableKey: String?,
    identityStableKey: String?
): Boolean {
    if (directRequest == null && !metadataAvailable) return false
    if (stableKey.isNullOrBlank()) return false
    return directRequest == null ||
        identityStableKey.isNullOrBlank() ||
        directRequest.song.stableKey() == identityStableKey
}

internal class DownloadRecoveryCandidates(private val downloadTasks: StateFlow<List<DownloadTask>>) {
    internal fun hasPendingRecoveryCandidatesImpl(context: Context): Boolean {
        val appContext = context.applicationContext
        if (isDownloadClearFenceActive(appContext)) {
            return false
        }
        val durableCandidates = runCatching {
            DownloadExecutionRoomStore.hasAnyByStatesAnyLibrary(
                context = appContext,
                states = NETWORK_POLICY_OPERATION_STATES
            )
        }.getOrElse { error ->
            NPLogger.d(
                TAG,
                "检查持久下载候选失败，保守保留恢复机会: ${error.message}"
            )
            true
        }
        if (durableCandidates) {
            return true
        }
        if (listPendingQueuedDownloads(appContext).isNotEmpty()) {
            return true
        }
        if (ManagedDownloadStorage.listPendingResumableDownloads(appContext).isNotEmpty()) {
            return true
        }
        return downloadTasks.value.any { task ->
            task.status == DownloadStatus.WAITING_NETWORK
        }
    }
}

internal interface DownloadRecoveryTriggersPort {
    fun onWifiBoundDownloadNetworkRestoredImpl(
        context: Context,
        reason: String,
        networkGeneration: Long
    ): Boolean
}

internal class DownloadRecoveryTriggers(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val taskStore: DownloadTaskStore,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val downloadArtifactRecovery: DownloadArtifactRecovery,
    private val downloadPendingRecovery: DownloadPendingRecovery,
    private val downloadRecoveryCandidates: DownloadRecoveryCandidates,
    private val downloadInteractionPort: DownloadInteractionPort,
    private val downloadNetworkPolicy: DownloadNetworkPolicy
) {
    internal fun onWifiBoundDownloadNetworkRestoredImpl(
        context: Context,
        reason: String,
        networkGeneration: Long = audioNetworkRecovery.currentDownloadNetworkGeneration()
    ): Boolean {
        val appContext = context.applicationContext
        val capturedNetworkGeneration = networkGeneration.coerceAtLeast(0L)
        synchronized(networkPolicy.wifiBoundPolicyMutationLock) {
            if (appContext.currentDownloadNetworkTypeOrNull() != TrafficNetworkType.WIFI) {
                return false
            }
            networkPolicy.advanceWifiBoundPolicyEpoch()
            networkPolicy.revokeMobileDataOverride()
            networkPolicy.dismissInterruptionRequest()
        }
        scope.launch {
            if (isDownloadClearFenceActive(appContext)) {
                return@launch
            }
            val clearResult = runCatching {
                DownloadExecutionRoomStore.clearAllOpenBatchNetworkPolicyFences(
                    context = appContext,
                    networkGeneration = capturedNetworkGeneration
                )
            }
            clearResult.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "清除批次网络等待状态失败，保留后续恢复路径: ${error.message}",
                    error
                )
            }
            val rearmedRetryableKeys = runCatching {
                DownloadExecutionRoomStore.clearRetryDeadlinesForImmediateRecovery(appContext)
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "网络恢复后重排下载退避队列失败，保留持久截止时间: ${error.message}",
                    error
                )
            }.getOrDefault(emptySet())
            val networkStillCurrent =
                appContext.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI &&
                    audioNetworkRecovery.currentDownloadNetworkGeneration() ==
                    capturedNetworkGeneration
            if (!networkStillCurrent || isDownloadClearFenceActive(appContext)) {
                NPLogger.d(
                    TAG,
                    "WIFI 围栏解除完成前网络代次已变化，跳过旧恢复唤醒: " +
                        "reason=$reason, generation=$capturedNetworkGeneration"
                )
                return@launch
            }
            val pumpScheduled = scheduling.wakeDownloadExecutionPump(
                context = appContext,
                reason = "wifi_network_fence_released_$reason"
            )
            val postCoreScheduled = PostCoreDownloadRecoveryWorker.wake(appContext)
            if (clearResult.isFailure || !pumpScheduled) {
                WifiBoundDownloadWakeWorker.scheduleAll(appContext)
            }
            NPLogger.d(
                TAG,
                "WIFI 下载网络围栏已收敛并唤醒共享泵: reason=$reason, " +
                    "generation=$capturedNetworkGeneration, " +
                    "cleared=${clearResult.getOrDefault(0)}, " +
                    "rearmed=${rearmedRetryableKeys.size}, pump=$pumpScheduled, " +
                    "postCore=$postCoreScheduled"
            )
        }
        NPLogger.d(TAG, "WIFI 下载网络已恢复，正在解除批次网络围栏: reason=$reason")
        return true
    }

    internal fun recoverPendingDownloadsAfterStorageMutationImpl(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            startupRecoveryState.withPendingDownloadRecoverySlot("directory_mutation_complete") {
                ManagedDownloadDirectoryMutationFence.awaitOpen()
                if (ManagedDownloadDirectoryMutationFence.isActive(appContext)) {
                    return@withPendingDownloadRecoverySlot
                }
                val admissionTicket = downloadAdmissionGate.openTicketOrNull() ?: run {
                    NPLogger.d(TAG, "清空期间跳过目录变更后的下载恢复")
                    return@withPendingDownloadRecoverySlot
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                // 失败或被杀的迁移仍持有 durable checkpoint，不能在重试前
                // 把旧根的 pending 当成当前根的孤儿处理
                if (ManagedDownloadMigrationWorker.hasPersistedMigrationRecovery(appContext)) {
                    NPLogger.d(
                        TAG,
                        "迁移恢复凭据仍在，延后目录变更后的 artifact 收敛"
                    )
                    return@withPendingDownloadRecoverySlot
                }
                // 迁移完成后先回放 .tmp/legacy pending 凭据，再清理无法继续的
                // 半成品，此时目录栅栏已经打开，不会与复制阶段竞争
                downloadArtifactRecovery.recoverPendingAudioWritesFromRoot(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                // 迁移前置恢复会把 core 音频提升为正式文件但不会在栅栏内
                // 启动增强队列，释放后立即补回这些可播放但未收尾的条目
                downloadArtifactRecovery.recoverUnfinalizedPublishedAudioFromRoot(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                val artifactRecovery = runCatching {
                    var recovery = StartupRecoveryResult(
                        failedCount = 1
                    )
                    val admitted = admission.admitArtifactRecoveryMutation(
                        context = appContext,
                        admissionTicket = admissionTicket
                    ) {
                        recovery =
                            ManagedDownloadStorage.reconcilePendingArtifactsAfterStorageMutation(
                                appContext
                            )
                    }
                    if (admitted) recovery else StartupRecoveryResult(
                        failedCount = 1
                    )
                }.getOrElse { error ->
                    NPLogger.w(
                        TAG,
                        "迁移后 pending artifact 收敛失败，保留凭据等待重试: " +
                            error.message,
                        error
                    )
                    StartupRecoveryResult(failedCount = 1)
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                if (artifactRecovery.failedCount > 0) {
                    NPLogger.w(
                        TAG,
                        "迁移后仍有未确认 artifact，保留恢复入口: " +
                            "failed=${artifactRecovery.failedCount}"
                    )
                }
                val promotedCount = admission.promoteWaitingStorageMutationsForRecovery(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                scheduling.wakeDownloadExecutionPump(
                    context = appContext,
                    reason = "directory_mutation_complete"
                )
                if (promotedCount > 0) {
                    downloadPendingRecovery.recoverPendingResumableDownloads(
                        context = appContext,
                        reason = "directory_mutation_complete",
                        admissionTicket = admissionTicket
                    )
                }
            }
        }
    }

    internal fun wakeDownloadExecutionPumpAfterCoreCommitImpl(
        context: Context,
        operationId: String? = null,
        attemptId: Long? = null,
        transferOwnerToken: Long? = null
    ): Boolean {
        val releaseAccepted = operationId?.let { normalizedOperationId ->
            runCatching {
                DownloadExecutionHosts.onCoreCommitted(
                    context = context.applicationContext,
                    operationId = normalizedOperationId,
                    attemptId = attemptId,
                    transferOwnerToken = transferOwnerToken
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "Core Commit 后释放传输槽位失败，等待 execute finally 收敛: " +
                        "operationId=$normalizedOperationId, error=${error.message}",
                    error
                )
            }.getOrDefault(false)
        } ?: true
        if (!releaseAccepted) {
            NPLogger.d(
                TAG,
                "忽略未匹配的 Core Commit 传输槽位回调: " +
                    "operationId=$operationId, attemptId=$attemptId, token=$transferOwnerToken"
            )
        }
        val wakeAccepted = runCatching {
            scheduling.wakeDownloadExecutionPump(
                context = context,
                reason = "core_commit_durable",
                // Core Commit 已经向当前泵发送 transfer-release 信号；已有
                // owner 时不要再登记 successor，否则每首歌都会制造一条
                // WorkManager 接力链，拖慢真正的补位和尾项收口
                requestSuccessorWhenBusy = false
            )
        }.onFailure { error ->
            // 唤醒失败不能把已经 durable 的音频重新判成传输失败
            NPLogger.w(
                TAG,
                "core commit 后唤醒下载泵失败，保留持久队列: ${error.message}",
                error
            )
        }.getOrDefault(false)
        return releaseAccepted && wakeAccepted
    }

    internal fun wakeDownloadExecutionPumpAfterTransferAdmissionDeferredImpl(context: Context) {
        runCatching {
            scheduling.wakeDownloadExecutionPump(
                context = context.applicationContext,
                reason = "transfer_admission_deferred"
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "传输槽位延期后唤醒下载泵失败，保留持久队列: ${error.message}",
                error
            )
        }
    }

    internal fun wakeDownloadExecutionPumpAfterParallelismChangedImpl(context: Context) {
        runCatching {
            scheduling.wakeDownloadExecutionPump(
                context = context.applicationContext,
                reason = "parallelism_changed"
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "并行数变化后唤醒下载泵失败，保留持久队列: ${error.message}",
                error
            )
        }
    }

    internal fun recoverPendingDownloadsForNetworkRestoredImpl(context: Context, reason: String) {
        val appContext = context.applicationContext
        val admissionTicket = downloadAdmissionGate.openTicketOrNull()
        if (admissionTicket == null) {
            NPLogger.d(TAG, "清空期间跳过网络恢复: reason=$reason")
            return
        }
        scope.launch {
            // 网络回调会早于启动恢复，先恢复持久任务，避免目录查询抢在 Room 进度前执行
            startupRecoveryState.awaitStartupProgressRestore()
            startupRecoveryState.withPendingDownloadRecoverySlot("network:$reason") {
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                val restoredNetworkType = appContext.currentDownloadNetworkTypeOrNull()
                    ?: return@withPendingDownloadRecoverySlot
                if (restoredNetworkType != TrafficNetworkType.WIFI) {
                    val rearmedRetryableKeys = runCatching {
                        DownloadExecutionRoomStore.clearRetryDeadlinesForImmediateRecovery(
                            appContext
                        )
                    }.onFailure { error ->
                        NPLogger.w(
                            TAG,
                            "移动网络恢复后重排下载退避队列失败，保留持久唤醒: " +
                                error.message,
                            error
                        )
                    }.getOrDefault(emptySet())
                    val pumpScheduled = scheduling.wakeDownloadExecutionPump(
                        context = appContext,
                        reason = "confirmed_network_recovered_$reason"
                    )
                    PostCoreDownloadRecoveryWorker.wake(appContext)
                    NPLogger.d(
                        TAG,
                        "已在确认可用的移动网络上立即恢复可运行下载: " +
                            "count=${rearmedRetryableKeys.size}, pump=$pumpScheduled"
                    )
                    return@withPendingDownloadRecoverySlot
                }
                if (!onWifiBoundDownloadNetworkRestoredImpl(appContext, "recovery_$reason")) {
                    return@withPendingDownloadRecoverySlot
                }
                admission.promoteWaitingStorageMutationsForRecovery(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                // 核心文件可能在进程终止后仍然存在，但内存任务和可续传记录已经丢失
                // 因此先修复收尾，再检查普通队列
                downloadArtifactRecovery.recoverPendingAudioWritesFromRoot(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                downloadArtifactRecovery.recoverUnfinalizedPublishedAudioFromRoot(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                if (!admission.admitArtifactRecoveryMutation(appContext, admissionTicket) {
                        downloadArtifactRecovery.repairFinalizedDownloadedCoversFromRoot(appContext)
                    }
                ) {
                    return@withPendingDownloadRecoverySlot
                }
                if (!downloadRecoveryCandidates.hasPendingRecoveryCandidatesImpl(appContext)) {
                    return@withPendingDownloadRecoverySlot
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                batchPresentation.waitForActiveDownloadJobsToSettle()
                batchPresentation.waitForQueuedTasksToAttachToBatch()
                val hasBlockingActiveOperations = batchPresentation.hasBlockingActiveDownloadOperationsForRecovery()
                if (shouldHandoffBlockedWifiRecoveryToSharedPump(
                        hasPendingCandidates = true,
                        hasBlockingActiveOperations = hasBlockingActiveOperations
                    )
                ) {
                    val pumpScheduled = scheduling.wakeDownloadExecutionPump(
                        context = appContext,
                        reason = "network_recovery_active_handoff"
                    )
                    if (!pumpScheduled) {
                        WifiBoundDownloadWakeWorker.scheduleAll(appContext)
                    }
                    NPLogger.d(
                        TAG,
                        "WIFI 恢复仍有活动传输，已交给共享下载泵继续排队: " +
                            "pump=$pumpScheduled"
                    )
                    return@withPendingDownloadRecoverySlot
                }
                downloadPendingRecovery.recoverPendingResumableDownloads(
                    context = appContext,
                    reason = reason,
                    admissionTicket = admissionTicket
                )
                delay(1_500L.milliseconds)
            }
        }
    }

    internal fun scheduleWifiRecoveryProbeImpl(context: Context, reason: String) {
        val appContext = context.applicationContext
        val admissionTicket = downloadAdmissionGate.openTicketOrNull()
        if (admissionTicket == null) {
            NPLogger.d(TAG, "清空期间跳过 WIFI 恢复探测: reason=$reason")
            return
        }
        networkPolicy.startWifiRecoveryProbeIfIdle {
            scope.launch {
                try {
                    repeat(WIFI_RECOVERY_PROBE_ATTEMPTS) { attempt ->
                        if (attempt > 0) {
                            delay(WIFI_RECOVERY_PROBE_DELAY_MS.milliseconds)
                        }
                        if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                            return@launch
                        }
                        val networkType = runCatching {
                            appContext.currentDownloadNetworkTypeOrNull()
                        }.getOrNull()
                        val hasPendingCandidates = runCatching {
                            downloadRecoveryCandidates.hasPendingRecoveryCandidatesImpl(appContext)
                        }.getOrElse { error ->
                            NPLogger.d(
                                TAG,
                                "WIFI 恢复探测无法读取候选，保留下一次探测: " +
                                    "reason=$reason, error=${error.message}"
                            )
                            true
                        }
                        if (!shouldContinueWifiRecoveryProbe(
                                networkType = networkType,
                                hasPendingCandidates = hasPendingCandidates,
                                attempt = attempt,
                                maxAttempts = WIFI_RECOVERY_PROBE_ATTEMPTS
                            ) &&
                            !(networkType == TrafficNetworkType.WIFI && hasPendingCandidates)
                        ) {
                            return@launch
                        }
                        val settled = downloadInteractionPort.recoverPendingDownloadsFromWifiWakeImpl(
                            context = appContext,
                            admissionTicket = admissionTicket
                        )
                        if (settled) {
                            return@launch
                        }
                    }
                } finally {
                    networkPolicy.clearWifiRecoveryProbe()
                }
            }
        }
    }

    internal fun requestPendingDownloadRecoveryDecisionIfNeededImpl(
        context: Context,
        reason: String
    ) {
        val appContext = context.applicationContext
        val admissionTicket = downloadAdmissionGate.openTicketOrNull()
        if (admissionTicket == null) {
            NPLogger.d(TAG, "清空期间跳过移动网络下载恢复复查: reason=$reason")
            return
        }
        scope.launch {
            startupRecoveryState.withPendingDownloadRecoverySlot("decision:$reason") {
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                val networkType = appContext.currentDownloadNetworkTypeOrNull()
                if (networkType == TrafficNetworkType.WIFI) {
                    onWifiBoundDownloadNetworkRestoredImpl(appContext, "decision_$reason")
                    NPLogger.d(TAG, "跳过移动网络下载恢复复查: 当前是 WIFI, reason=$reason")
                    return@withPendingDownloadRecoverySlot
                }
                val currentTasks = taskStore.currentTasks()
                val waitingTaskCount = currentTasks.count { task ->
                    task.status == DownloadStatus.WAITING_NETWORK
                }
                val activeTaskCount = currentTasks.count { task ->
                    task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING
                }
                NPLogger.d(
                    TAG,
                    "复查移动网络下载恢复: reason=$reason, networkType=$networkType, " +
                        "waiting=$waitingTaskCount, active=$activeTaskCount, " +
                        "batchJobs=${batchPresentations.activeJobCount}, " +
                        "single=${taskStore.isSingleDownloading}, " +
                        "pendingDialog=${networkPolicy.currentInterruptionRequest != null}"
                )
                if (networkType == null) {
                    downloadNetworkPolicy.pauseActiveDownloadsForUnknownNetwork(
                        context = appContext,
                        reason = reason,
                        admissionTicket = admissionTicket
                    )
                    if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                        return@withPendingDownloadRecoverySlot
                    }
                    downloadNetworkPolicy.deferPendingDownloadRecoveryForNetworkPolicyIfNeeded(
                        context = appContext,
                        reason = reason,
                        admissionTicket = admissionTicket
                    )
                    return@withPendingDownloadRecoverySlot
                }
                if (
                    downloadNetworkPolicy.pauseActiveDownloadsForNetworkPolicyIfNeeded(
                        context = appContext,
                        networkType = networkType,
                        reason = reason,
                        admissionTicket = admissionTicket
                    )
                ) {
                    return@withPendingDownloadRecoverySlot
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                if (!downloadRecoveryCandidates.hasPendingRecoveryCandidatesImpl(appContext)) {
                    NPLogger.d(TAG, "跳过移动网络下载恢复复查: 没有恢复候选, reason=$reason")
                    return@withPendingDownloadRecoverySlot
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                batchPresentation.waitForActiveDownloadJobsToSettle()
                batchPresentation.waitForQueuedTasksToAttachToBatch()
                if (batchPresentation.hasBlockingActiveDownloadOperationsForRecovery()) {
                    NPLogger.d(TAG, "跳过移动网络下载恢复复查: 仍有活动下载, reason=$reason")
                    return@withPendingDownloadRecoverySlot
                }
                val deferredSongKeys = downloadNetworkPolicy.deferPendingDownloadRecoveryForNetworkPolicyIfNeeded(
                    context = appContext,
                    reason = reason,
                    admissionTicket = admissionTicket
                )
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return@withPendingDownloadRecoverySlot
                }
                downloadPendingRecovery.recoverPendingResumableDownloads(
                    context = appContext,
                    reason = reason,
                    excludedSongKeys = deferredSongKeys,
                    admissionTicket = admissionTicket
                )
            }
        }
    }
}
