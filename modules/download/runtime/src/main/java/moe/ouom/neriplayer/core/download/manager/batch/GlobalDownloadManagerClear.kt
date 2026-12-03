package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.manager.runtime.DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.policy.awaitBatchDownloadJobsSettled
import moe.ouom.neriplayer.core.download.policy.awaitDownloadClearProviderCleanup
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask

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

internal suspend fun GlobalDownloadManager.cancelDownloadTasksInBackground(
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
internal suspend fun GlobalDownloadManager.runDownloadClearSettlement(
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
    return cleanupDownloadClearArtifactsUnderLease(request, activeKeys)
}

/** 新请求已接管的歌曲不再属于本轮清空，旧清空不能标记或删除它的状态 */
internal fun GlobalDownloadManager.isDownloadClearCleanupCurrent(
    request: DownloadClearSettlementRequest,
    songKey: String
): Boolean = cancellationRecovery.isCancellationCleanupStillCurrent(songKey, request.cancellationGenerations[songKey])

internal fun settledDownloadClear(): DownloadClearSettlement = DownloadClearSettlement(
    activeSongKeys = emptySet(),
    activeOperationIds = emptySet(),
    batchJobsSettled = true
)

/**
 * 阶段 1：处理上一轮遗留的 Provider 清理
 *
 * 旧 epoch 的清理已完成就确认并返回 null 继续本轮；旧 epoch 仍在运行，
 * 或本 epoch 的清理没有在等待预算内结束时，返回 providerCleanupInFlight 结算
 */
private suspend fun GlobalDownloadManager.reconcileEarlierProviderCleanup(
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
private suspend fun GlobalDownloadManager.awaitDownloadClearExecutionSettled(
    request: DownloadClearSettlementRequest,
    activeKeys: Set<String>
): DownloadClearSettlement? {
    val currentCancellationKeys = activeKeys
        .filter { songKey -> isDownloadClearCleanupCurrent(request, songKey) }
        .toSet()
    currentCancellationKeys.forEach(downloadCancellation::markCancelled)
    val activeDownloadTaskKeys = request.tasks.mapNotNullTo(linkedSetOf()) { task ->
        val songKey = task.song.stableKey()
        when {
            songKey !in activeKeys -> null
            task.status == DownloadStatus.DOWNLOADING -> songKey
            AudioDownloadManager.operationRegistry.isSongDownloadActive(songKey) -> songKey
            else -> null
        }
    }
    currentCancellationKeys
        .filter(AudioDownloadManager.operationRegistry::isSongDownloadActive)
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

/** 资产整理的取消结果：本轮 operation 范围、是否按时退出、仍在运行的 operation */
private data class DownloadClearEnrichmentSettlement(
    val operationIds: Set<String>,
    val settled: Boolean,
    val activeOperationIds: Set<String>
)

/**
 * 取消并等待资产整理：调用方给出 operation 时只取消这些，否则取消全部
 *
 * 超时不抛出，由 settled=false 让本轮保持未收敛
 */
private suspend fun GlobalDownloadManager.cancelDownloadClearEnrichment(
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
private suspend fun GlobalDownloadManager.awaitDownloadClearProviderCleanupRound(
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

internal fun GlobalDownloadManager.pendingDownloadClearProviderCleanupSettlement(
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

internal suspend fun GlobalDownloadManager.awaitDownloadCancellationsSettled(songKeys: Set<String>): Set<String> {
    if (songKeys.isEmpty()) {
        return emptySet()
    }
    val deadlineAt = System.currentTimeMillis() + DOWNLOAD_CANCEL_SETTLE_TIMEOUT_MS
    while (System.currentTimeMillis() < deadlineAt) {
        if (songKeys.none(AudioDownloadManager.operationRegistry::isSongDownloadActive)) {
            break
        }
        delay(50L.milliseconds)
    }
    val stuckKeys = songKeys.filter(AudioDownloadManager.operationRegistry::isSongDownloadActive)
    if (stuckKeys.isNotEmpty()) {
        NPLogger.w(TAG, "等待批量取消清理超时: count=${stuckKeys.size}")
    }
    return stuckKeys.toSet()
}

internal suspend fun GlobalDownloadManager.awaitBatchDownloadJobsAfterCancellation(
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
