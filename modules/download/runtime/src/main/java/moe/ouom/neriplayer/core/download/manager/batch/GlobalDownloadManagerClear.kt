package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import android.os.SystemClock
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.runtime.DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.awaitBatchDownloadJobsSettled
import moe.ouom.neriplayer.core.download.policy.awaitDownloadClearProviderCleanup
import moe.ouom.neriplayer.core.download.policy.shouldRetainUnresolvedCancellationSnapshot
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

/** 资产整理的取消结果：本轮 operation 范围、是否按时退出、仍在运行的 operation */
private data class DownloadClearEnrichmentSettlement(
    val operationIds: Set<String>,
    val settled: Boolean,
    val activeOperationIds: Set<String>
)

/**
 * 一轮后台清空收敛的输入
 *
 * 集合在入口复制一次。Provider 清理协程可能比调用方活得更久，
 * 调用方的收敛循环随后还会继续修改自己的集合
 */
internal data class DownloadClearSettlementRequest(
    val appContext: Context,
    val tasks: List<DownloadTask>,
    val batchJobs: List<Job>,
    val additionalSongKeys: Set<String>,
    val cancelledSongKeysSnapshot: Set<String>,
    val cancellationGenerations: Map<String, Long?>,
    val operationRequests: List<DownloadExecutionRequest>,
    val executionOperationIds: Set<String>,
    val workingFilesBySongKey: Map<String, List<File>>,
    val clearToken: DownloadAdmissionGate.ClearToken?,
    val awaitProviderCleanup: Boolean,
    val skipProviderArtifactCleanup: Boolean
) {
    /** 本轮要收敛的歌曲：取消快照、待取消任务和调用方新发现的 owner */
    fun activeSongKeys(): Set<String> {
        val persistedKeys = cancelledSongKeysSnapshot
            .filter(String::isNotBlank)
            .toMutableSet()
        val activeKeys = tasks.mapTo(persistedKeys) { it.song.stableKey() }
        additionalSongKeys
            .filter(String::isNotBlank)
            .forEach(activeKeys::add)
        return activeKeys
    }
}

/** 任务展示应在这个预算内消失，Provider 清理转到后台 */
internal const val DOWNLOAD_CLEAR_PRESENTATION_BUDGET_MS = 500L

internal const val DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS = 1_200L

/** 逻辑清空不能超过任务展示的交互预算 */
internal const val DOWNLOAD_CLEAR_INTERACTIVE_BUDGET_MS =
    DOWNLOAD_CLEAR_PRESENTATION_BUDGET_MS

internal const val DOWNLOAD_CLEAR_FAST_DB_WAIT_MS =
    DOWNLOAD_CLEAR_PRESENTATION_BUDGET_MS / 2L

/** 单轮 Provider 清理只等待有限时间，未结束的工作继续持有目录 lease */
internal const val DOWNLOAD_CLEAR_PROVIDER_CLEANUP_WAIT_TIMEOUT_MS = 1_500L

internal fun settledDownloadClear(): DownloadClearSettlement = DownloadClearSettlement(
    activeSongKeys = emptySet(),
    activeOperationIds = emptySet(),
    batchJobsSettled = true
)

internal fun pendingDownloadClearProviderCleanupSettlement(
    activeKeys: Collection<String>,
    operationRequests: Collection<DownloadExecutionRequest>
): DownloadClearSettlement {
    val residualSongKeys = (activeKeys + operationRequests.map { request ->
        request.song.stableKey()
    }).filter(String::isNotBlank).toSet()
    return DownloadClearSettlement(
        activeSongKeys = emptySet(),
        activeOperationIds = emptySet(),
        batchJobsSettled = true,
        residualPendingArtifactSongKeys = residualSongKeys,
        residualPendingArtifactCount = residualSongKeys.size.coerceAtLeast(1),
        providerCleanupInFlight = true
    )
}

internal fun cancelBatchDownloadJobsForClear(
    batchJobs: Collection<Job>,
    reason: String
) {
    batchJobs.forEach { job ->
        runDownloadClearStopAction("取消批量下载协程") {
            job.cancel(CancellationException(reason))
        }
    }
}

internal fun runDownloadClearStopAction(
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

internal class DownloadClearCoordinator(
    private val scope: CoroutineScope,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val clearArtifacts: DownloadClearArtifacts,
    private val clearProgress: DownloadClearProgress,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val downloadRuntime: DownloadRuntime,
    private val executionState: DownloadExecutionState,
    private val port: DownloadClearCoordinatorPort
) {
    internal suspend fun cancelDownloadTasksInBackground(
        context: Context,
        tasks: Collection<DownloadTask>,
        batchJobs: Collection<Job>,
        additionalSongKeys: Collection<String> = emptySet(),
        cancelledSongKeysSnapshot: Collection<String> = emptySet(),
        cancellationGenerations: Map<String, Long?> = emptyMap(),
        operationRequests: Collection<DownloadExecutionRequest> = emptyList(),
        executionOperationIds: Collection<String> = operationRequests.map(
            DownloadExecutionRequest::operationId
        ),
        workingFilesBySongKey: Map<String, Collection<File>> = emptyMap(),
        clearToken: DownloadAdmissionGate.ClearToken? = null,
        awaitProviderCleanup: Boolean = true,
        skipProviderArtifactCleanup: Boolean = false
    ): DownloadClearSettlement {
        return runDownloadClearSettlement(
            DownloadClearSettlementRequest(
                appContext = context.applicationContext,
                tasks = tasks.toList(),
                batchJobs = batchJobs.toList(),
                additionalSongKeys = additionalSongKeys.toSet(),
                cancelledSongKeysSnapshot = cancelledSongKeysSnapshot.toSet(),
                cancellationGenerations = cancellationGenerations.toMap(),
                operationRequests = operationRequests.toList(),
                executionOperationIds = executionOperationIds.toSet(),
                workingFilesBySongKey = workingFilesBySongKey.mapValues { (_, workingFiles) ->
                    workingFiles.toList()
                },
                clearToken = clearToken,
                awaitProviderCleanup = awaitProviderCleanup,
                skipProviderArtifactCleanup = skipProviderArtifactCleanup
            )
        )
    }

    /**
     * 后台清空收敛的阶段目录，任一阶段返回结算即结束本轮
     *
     * 前置：调用方持有本轮清空或处于持久恢复流程；后置：未收敛的结算交给调用方，
     * 由它保留持久 fence 并稍后重试，本函数不释放 fence
     */
    internal suspend fun runDownloadClearSettlement(
        request: DownloadClearSettlementRequest
    ): DownloadClearSettlement {
        if (!PersistentDownloadClearFenceStore.isTaskClearActive(request.appContext)) {
            return settledDownloadClear()
        }
        val activeKeys = request.activeSongKeys()
        // Provider 清理必须跟持久 fence 绑定。交互清空超时后，恢复流程会创建新的
        // 内存 admission generation；继续使用它会把同一轮清理误判成不同工作，
        // 既不能等待原有 lease，也可能让恢复轮次长期停在 pending 状态
        val providerCleanupKey = PersistentDownloadClearFenceStore.currentEpoch(request.appContext)
        if (request.awaitProviderCleanup && !request.skipProviderArtifactCleanup) {
            reconcileEarlierProviderCleanup(request, activeKeys, providerCleanupKey)
                ?.let { return it }
        }
        awaitDownloadClearExecutionSettled(request, activeKeys)?.let { return it }
        if (request.skipProviderArtifactCleanup) {
            // 全库删除会在同一恢复意图下按完整快照删除根文件和受管目录。
            // 这里重复逐 operation 清理 Provider 产物既抢占目录 lease，也会让交互入口误报超时
            return settledDownloadClear()
        }
        if (request.awaitProviderCleanup) {
            return awaitDownloadClearProviderCleanupRound(request, activeKeys, providerCleanupKey)
        }
        return clearArtifacts.cleanupDownloadClearArtifactsUnderLease(request, activeKeys)
    }

    /**
     * 阶段 1：处理上一轮遗留的 Provider 清理
     *
     * 旧 epoch 的清理已完成就确认并返回 null 继续本轮；旧 epoch 仍在运行，
     * 或本 epoch 的清理没有在等待预算内结束时，返回 providerCleanupInFlight 结算
     */
    private suspend fun reconcileEarlierProviderCleanup(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>,
        providerCleanupKey: Long
    ): DownloadClearSettlement? {
        val activeCleanup = downloadClear.providerCleanupCoordinator.activeOrNull() ?: return null
        if (activeCleanup.key != providerCleanupKey && activeCleanup.operation.isCompleted) {
            downloadClear.providerCleanupCoordinator.acknowledge(activeCleanup)
            return null
        }
        if (activeCleanup.key != providerCleanupKey) {
            return pendingDownloadClearProviderCleanupSettlement(
                activeKeys = activeKeys,
                operationRequests = request.operationRequests
            )
        }
        val completedCleanup = awaitDownloadClearProviderCleanup(
            cleanup = activeCleanup.operation,
            timeoutMs = DOWNLOAD_CLEAR_PROVIDER_CLEANUP_WAIT_TIMEOUT_MS
        )
        if (completedCleanup != null) {
            downloadClear.providerCleanupCoordinator.acknowledge(activeCleanup)
            return completedCleanup
        }
        NPLogger.d(
            TAG,
            "Provider 临时文件清理仍在运行，保留目录 lease 等待下一轮恢复: " +
                "timeoutMs=$DOWNLOAD_CLEAR_PROVIDER_CLEANUP_WAIT_TIMEOUT_MS"
        )
        return pendingDownloadClearProviderCleanupSettlement(
            activeKeys = activeKeys,
            operationRequests = request.operationRequests
        )
    }

    /**
     * 阶段 2：标记仍属于本轮的取消，并等待音频下载、批量协程和资产整理退出
     *
     * 返回 null 表示执行已全部退出，可以进入物理清理；非空结算列出仍在运行的执行
     */
    private suspend fun awaitDownloadClearExecutionSettled(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>
    ): DownloadClearSettlement? {
        // 新请求已接管的歌曲不再属于本轮清空，旧清空不能标记或删除它的状态
        val currentCancellationKeys = activeKeys
            .filter { songKey ->
                cancellationRecovery.isCancellationCleanupStillCurrent(songKey, request.cancellationGenerations[songKey])
            }
            .toSet()
        currentCancellationKeys.forEach(downloadCancellation::markCancelled)
        val activeDownloadTaskKeys = request.tasks.mapNotNullTo(linkedSetOf()) { task ->
            val songKey = task.song.stableKey()
            when {
                songKey !in activeKeys -> null
                task.status == DownloadStatus.DOWNLOADING -> songKey
                audioOperations.isSongDownloadActive(songKey) -> songKey
                else -> null
            }
        }
        currentCancellationKeys
            .filter(audioOperations::isSongDownloadActive)
            .forEach(activeDownloadTaskKeys::add)
        val activeSongKeys = awaitDownloadCancellationsSettled(activeDownloadTaskKeys)
        val batchJobsSettled = awaitBatchDownloadJobsAfterCancellation(
            batchJobs = request.batchJobs,
            phase = "clear_all_background_cleanup"
        )
        val enrichment = cancelDownloadClearEnrichment(request.executionOperationIds)
        val activeOperationIds = enrichment.operationIds
            .filter(DownloadExecutionHosts.default::isExecuting)
            .toMutableSet()
            .apply { addAll(enrichment.activeOperationIds) }
        if (
            activeSongKeys.isNotEmpty() ||
            activeOperationIds.isNotEmpty() ||
            !batchJobsSettled ||
            !enrichment.settled
        ) {
            return DownloadClearSettlement(
                activeSongKeys = activeSongKeys,
                activeOperationIds = activeOperationIds,
                batchJobsSettled = batchJobsSettled && enrichment.settled
            )
        }
        return null
    }

    /**
     * 取消并等待资产整理：调用方给出 operation 时只取消这些，否则取消全部
     *
     * 超时不抛出，由 settled=false 让本轮保持未收敛
     */
    private suspend fun cancelDownloadClearEnrichment(
        executionOperationIds: Collection<String>
    ): DownloadClearEnrichmentSettlement {
        val normalizedExecutionOperationIds = executionOperationIds.asSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        val enrichmentJobsSettled = if (normalizedExecutionOperationIds.isEmpty()) {
            assetEnrichmentCoordinator.cancelAllAndJoin(
                reason = "waiting for download clear convergence",
                timeoutMs = DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
            )
        } else {
            assetEnrichmentCoordinator.cancelAndJoin(
                operationIds = normalizedExecutionOperationIds,
                reason = "waiting for download clear convergence",
                timeoutMs = DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
            )
        }
        val activeEnrichmentOperationIds = assetEnrichmentCoordinator.activeOperationIds()
            .let { activeIds ->
                if (normalizedExecutionOperationIds.isEmpty()) {
                    activeIds
                } else {
                    activeIds.intersect(normalizedExecutionOperationIds)
                }
            }
        if (!enrichmentJobsSettled) {
            NPLogger.w(
                TAG,
                "等待下载资产整理取消收敛超时: operations=" +
                    activeEnrichmentOperationIds.size
            )
        }
        return DownloadClearEnrichmentSettlement(
            operationIds = normalizedExecutionOperationIds,
            settled = enrichmentJobsSettled,
            activeOperationIds = activeEnrichmentOperationIds
        )
    }

    /**
     * 阶段 4：把物理清理交给以 fence epoch 为 key 的 Provider 清理协程，并在预算内等待
     *
     * 同一 epoch 只运行一个清理协程；超过等待预算时返回 providerCleanupInFlight，
     * 协程继续持有目录 lease，结果由下一轮的阶段 1 领取
     */
    private suspend fun awaitDownloadClearProviderCleanupRound(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>,
        providerCleanupKey: Long
    ): DownloadClearSettlement {
        val cleanupRequest = request.copy(awaitProviderCleanup = false)
        val cleanup = downloadClear.providerCleanupCoordinator.getOrStart(
            key = providerCleanupKey
        ) {
            runDownloadClearSettlement(cleanupRequest)
        }
        if (cleanup.key != providerCleanupKey) {
            return pendingDownloadClearProviderCleanupSettlement(
                activeKeys = activeKeys,
                operationRequests = request.operationRequests
            )
        }
        val completedCleanup = awaitDownloadClearProviderCleanup(
            cleanup = cleanup.operation,
            timeoutMs = DOWNLOAD_CLEAR_PROVIDER_CLEANUP_WAIT_TIMEOUT_MS
        )
        if (completedCleanup != null) {
            downloadClear.providerCleanupCoordinator.acknowledge(cleanup)
            return completedCleanup
        }
        NPLogger.d(
            TAG,
            "Provider 临时文件清理超过等待预算，保留目录 lease 等待下一轮恢复: " +
                "timeoutMs=$DOWNLOAD_CLEAR_PROVIDER_CLEANUP_WAIT_TIMEOUT_MS"
        )
        return pendingDownloadClearProviderCleanupSettlement(
            activeKeys = activeKeys,
            operationRequests = request.operationRequests
        )
    }

    internal suspend fun awaitDownloadCancellationsSettled(songKeys: Set<String>): Set<String> {
        if (songKeys.isEmpty()) {
            return emptySet()
        }
        val deadlineAt = System.currentTimeMillis() + DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadlineAt) {
            if (songKeys.none(audioOperations::isSongDownloadActive)) {
                break
            }
            delay(50L.milliseconds)
        }
        val stuckKeys = songKeys.filter(audioOperations::isSongDownloadActive)
        if (stuckKeys.isNotEmpty()) {
            NPLogger.w(TAG, "等待批量取消清理超时: count=${stuckKeys.size}")
        }
        return stuckKeys.toSet()
    }

    internal suspend fun awaitBatchDownloadJobsAfterCancellation(
        batchJobs: Collection<Job>,
        phase: String
    ): Boolean {
        val settled = awaitBatchDownloadJobsSettled(
            jobs = batchJobs,
            timeoutMs = DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
        )
        if (!settled) {
            NPLogger.w(
                TAG,
                "等待批量下载协程取消收敛超时: phase=$phase, " +
                    "jobs=${batchJobs.size}, timeoutMs=$DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS"
            )
        }
        return settled
    }

    internal suspend fun runFastTaskClearPhase(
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
        port.clearBatchDownloadPresentation()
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
            audioCancellation.cancelSongDownload(songKey)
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

    internal fun scheduleImmediateDownloadExecutionStop(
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

    internal fun stopDownloadExecutionImmediately(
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
                    audioCancellation.cancelSongDownload(songKey)
                }

                ownedKeys == null && ownedOperationIds == null ->
                    audioCancellation.cancelDownload()
            }
        }
    }

    internal suspend fun cancelAllDownloadTasksAndWait() {
        port.requestAllDownloadTaskCancellation(forceConvergence = true).join()
    }

    internal suspend fun cancelDownloadTaskInBackground(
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
            audioCancellation.cancelOperationDownload(songKey, operationIds)
        } else if (!cancellationRecovery.hasCancellationSnapshotBoundary(songKey)) {
            audioCancellation.cancelSongDownload(songKey)
        }
        val settled = downloadRuntime.awaitSongCancellationSettled(
            songKey = songKey,
            timeoutMs = DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS,
            clearCancellationWhenSettled = false,
            logProgress = logSettlement,
            operationIds = operationIds
        )
        if (!settled) {
            port.scheduleCancellationConvergence(
                context = appContext,
                songKey = songKey,
                cancellationGeneration = cancellationGeneration,
                operationIds = operationIds
            )
            return
        }
        executionState.songExecutionMutex(songKey).withLock withSongExecutionLock@ {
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
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = appContext,
                    song = request.song,
                    operationId = request.operationId,
                    expectedLeaseId = request.artifactLeaseId
                )
            }
            val cleanupSucceeded = when {
                operationRequests.isNotEmpty() -> operationRequests.all { request ->
                    commitArtifacts.cleanupCancelledDownloadArtifacts(
                        context = appContext,
                        song = request.song,
                        operationId = request.operationId
                    )
                }
                operationIds.isEmpty() && !cancellationRecovery.hasCancellationSnapshotBoundary(songKey) ->
                    commitArtifacts.cleanupCancelledDownloadArtifacts(
                        context = appContext,
                        song = task.song,
                        operationId = null
                    )
                else -> true
            }
            if (cleanupSucceeded) {
                downloadCancellation.unmarkCancelled(songKey)
                val trackedOperationIds = downloadCancellation.operationIdsOrEmpty(songKey)
                if (
                    trackedOperationIds.isEmpty() &&
                        shouldRetainUnresolvedCancellationSnapshot(
                            snapshotBoundary = cancellationRecovery.hasCancellationSnapshotBoundary(songKey),
                            snapshotResolved = downloadCancellation.isSnapshotResolved(songKey),
                            operationIds = trackedOperationIds
                        )
                ) {
                    port.scheduleCancellationConvergence(
                        context = appContext,
                        songKey = songKey,
                        cancellationGeneration = cancellationGeneration,
                        operationIds = trackedOperationIds
                    )
                } else if (trackedOperationIds.isEmpty()) {
                    cancellationRecovery.clearCancellationTracking(songKey)
                } else {
                    port.scheduleCancellationConvergence(
                        context = appContext,
                        songKey = songKey,
                        cancellationGeneration = cancellationGeneration,
                        operationIds = trackedOperationIds
                    )
                }
            } else {
                port.scheduleCancellationConvergence(
                    context = appContext,
                    songKey = songKey,
                    cancellationGeneration = cancellationGeneration,
                    operationIds = operationIds
                )
            }
        }
    }
}

internal interface DownloadClearCoordinatorPort {
    fun clearBatchDownloadPresentation(batchId: Long? = null)

    fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS,
        forceConvergence: Boolean = false
    ): Job

    fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String> = emptySet()
    )
}
