package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.runtime.*
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.player.download.*
import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.PendingArtifactScanResult
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.policy.resolveDownloadClearRetainedTotalItemCount
import moe.ouom.neriplayer.core.download.policy.shouldBlockDownloadClearForPendingArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.buildWorkingHlsCheckpointFile
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.buildWorkingResumeMetadataFile
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deletePendingWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest

/** 清空时仍需保留 lease 身份，等待后台完成提交边界收敛 */
internal val CLEAR_LEASE_RELEASE_OPERATION_STATES = setOf(
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

/** pending 产物清理和目录复查的结果，决定本轮能否继续删除工作文件 */
internal data class DownloadClearPendingArtifactState(
    val cleanupResidualSongKeys: Set<String>,
    val cleanupFailed: Boolean,
    val scan: PendingArtifactScanResult
) {
    // 按 operation 清理时，无主扫描可能尚未返回最终结果
    // 后续完整扫描若确认残留都属于已提交核心音频，就不能把保护性保留
    // 当成清理失败，否则清空栅栏会在没有阻塞条目时反复重试
    val blocksClear: Boolean
        get() = shouldBlockDownloadClearForPendingArtifacts(
            scanComplete = scan.isComplete,
            blockingArtifactCount = scan.blockingCount
        ) || cleanupFailed
}

/** 目录迁移占用下载目录时保留全部残留，等迁移结束后的下一轮再清理 */
private fun deferDownloadClearForDirectoryMutation(
    request: DownloadClearSettlementRequest,
    activeKeys: Set<String>
): DownloadClearSettlement {
    val residualSongKeys = (activeKeys + request.operationRequests.map {
        it.song.stableKey()
    }).filter(String::isNotBlank).toSet()
    NPLogger.w(
        TAG,
        "目录迁移占用下载目录，延后清空物理清理: songs=${residualSongKeys.size}"
    )
    return DownloadClearSettlement(
        activeSongKeys = emptySet(),
        activeOperationIds = emptySet(),
        batchJobsSettled = true,
        residualPendingArtifactSongKeys = residualSongKeys,
        residualPendingArtifactCount = 1
    )
}

/**
 * 清掉没有 Room operation 认领、也未跨过 core commit 的 pending 孤儿
 *
 * 清空是用户明确的破坏性操作，新版本 .tmp 只保存下载中间产物。
 * 即使 Room operation 已在进程重启前丢失，也要清掉这些孤儿，已提交 core 的引用由 storage 层继续保护
 */
private suspend fun cleanupOrphanPendingArtifactsForClear(
    appContext: Context,
    protectedPendingReferences: Set<String>,
    onProgress: ((Int, Int) -> Unit)?
): StartupRecoveryResult = try {
    ManagedDownloadStorage.cleanupUnownedPendingDownloadArtifactsForClear(
        context = appContext,
        protectedReferences = protectedPendingReferences,
        onProgress = onProgress ?: { _, _ -> }
    )
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Throwable) {
    NPLogger.w(
        TAG,
        "清空孤儿 pending 收敛异常，保留栅栏重试: ${error.message}",
        error
    )
    StartupRecoveryResult(failedCount = 1)
}

/** 复查目录中剩余的 pending 产物；读不到快照时按未完成扫描处理 */
private suspend fun scanDownloadClearPendingArtifacts(
    appContext: Context,
    protectedPendingReferences: Set<String>
): PendingArtifactScanResult = try {
    ManagedDownloadStorage.scanPendingDownloadArtifacts(
        context = appContext,
        protectedReferences = protectedPendingReferences
    )
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: Throwable) {
    NPLogger.w(
        TAG,
        "下载清空无法确认 pending artifact 快照，保持栅栏重试: " +
            error.message,
        error
    )
    PendingArtifactScanResult(
        count = 1,
        isComplete = false
    )
}

internal fun hasWorkingDownloadArtifact(workingFile: File): Boolean {
    return workingFile.exists() ||
        buildWorkingResumeMetadataFile(workingFile).exists() ||
        buildWorkingHlsCheckpointFile(workingFile).exists()
}

internal class DownloadClearArtifacts(
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val clearProgress: DownloadClearProgress,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>
) {
    /**
     * 阶段 5：持有目录删除 lease 后物理清理 pending 产物和工作文件
     *
     * 前置：执行已全部退出且不是全库删除；目录迁移占用 lease 时不删除任何文件并返回残留。
     * 后置：lease 在返回前释放
     */
    internal suspend fun cleanupDownloadClearArtifactsUnderLease(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>
    ): DownloadClearSettlement {
        val deleteLease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(
            request.appContext
        ) ?: return deferDownloadClearForDirectoryMutation(request, activeKeys)
        try {
            releaseDownloadClearOperationLeases(request)
            val pendingArtifacts = cleanupDownloadClearPendingArtifacts(request, activeKeys)
            if (pendingArtifacts.blocksClear) {
                return reportBlockedDownloadClearArtifacts(request, activeKeys, pendingArtifacts)
            }
            return deleteDownloadClearWorkingFiles(request, activeKeys)
        } finally {
            deleteLease.close()
        }
    }

    /** 释放本轮 operation 的 artifact 租约；新请求已接管的 operation 保持原样 */
    private suspend fun releaseDownloadClearOperationLeases(
        request: DownloadClearSettlementRequest
    ) {
        request.operationRequests.distinctBy(DownloadExecutionRequest::operationId).forEach { operation ->
            val songKey = operation.song.stableKey()
            if (!cancellationRecovery.isCancellationCleanupStillCurrent(songKey, request.cancellationGenerations[songKey])) {
                NPLogger.d(
                    TAG,
                    "跳过过期 operation 租约取消: " +
                        "song=${operation.song.name}, operationId=${operation.operationId}"
                )
                return@forEach
            }
            catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                context = request.appContext,
                song = operation.song,
                operationId = operation.operationId,
                expectedLeaseId = operation.artifactLeaseId,
                boundedRoomWait = true
            )
        }
    }

    /**
     * 批量删除本轮 pending 音频与恢复元数据，再清理无主孤儿并复查目录
     *
     * 清理或扫描失败都不抛出，只把结果标为阻塞，让持久 fence 保留到下一轮
     */
    private suspend fun cleanupDownloadClearPendingArtifacts(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>
    ): DownloadClearPendingArtifactState {
        val appContext = request.appContext
        // pending 音频和恢复元数据统一批量删除。逐 operation 扫描 staging 目录会把
        // 大批量清空退化为 O(歌曲数) 次目录遍历，且更容易撞上 SAF 瞬时失败。
        val clearProgressReporter = request.clearToken?.let { token ->
            clearProgress.createDownloadClearProgressReporter(
                token = token,
                affectedItemCount = activeKeys.size
            )
        }
        val protectedPendingReferences = linkedSetOf<String>()
        val pendingCleanup = commitArtifacts.cleanupCancelledPendingDownloadArtifacts(
            context = appContext,
            operationRequests = request.operationRequests,
            cancellationGenerations = request.cancellationGenerations,
            onProgress = clearProgressReporter,
            protectedReferencesOut = protectedPendingReferences,
            boundedRoomWait = true
        )
        val orphanPendingCleanup = cleanupOrphanPendingArtifactsForClear(
            appContext = appContext,
            protectedPendingReferences = protectedPendingReferences,
            onProgress = clearProgressReporter
        )
        protectedPendingReferences += orphanPendingCleanup.protectedReferences
        val orphanPendingCleanupFailed = orphanPendingCleanup.failedCount > 0
        if (orphanPendingCleanupFailed) {
            NPLogger.w(
                TAG,
                "清空孤儿 pending 尚未完全收敛，保留栅栏重试: " +
                    "failed=${orphanPendingCleanup.failedCount}, " +
                    "protected=${orphanPendingCleanup.protectedCount}"
            )
        }
        return DownloadClearPendingArtifactState(
            cleanupResidualSongKeys = pendingCleanup.residualSongKeys,
            cleanupFailed = pendingCleanup.failedCount > 0 || orphanPendingCleanupFailed,
            scan = scanDownloadClearPendingArtifacts(appContext, protectedPendingReferences)
        )
    }

    /** pending 产物仍阻塞清空：发布并持久化残留进度，返回残留结算让 fence 保留 */
    private fun reportBlockedDownloadClearArtifacts(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>,
        pendingArtifacts: DownloadClearPendingArtifactState
    ): DownloadClearSettlement {
        val pendingArtifactScan = pendingArtifacts.scan
        val blockingArtifactCount = pendingArtifactScan.blockingCount
        // 阻塞只表示仍有残留待重试，不会把已经完成的目录扫描降级为未知
        val scanComplete = pendingArtifactScan.isComplete
        val artifactProgress = downloadClear.visibility.resolveArtifactProgress(
            artifactCount = blockingArtifactCount,
            scanComplete = scanComplete,
            cleanupFailed = pendingArtifacts.cleanupFailed
        )
        request.clearToken?.let { token ->
            publishBlockedDownloadClearArtifactProgress(
                context = request.appContext,
                token = token,
                activeKeys = activeKeys,
                artifactProgress = artifactProgress,
                scanComplete = scanComplete
            )
        }
        NPLogger.w(
            TAG,
            "下载清空发现 pending artifact 尚未收敛，暂不 purge: " +
                "count=${pendingArtifactScan.count}, " +
                "protected=${pendingArtifactScan.protectedCount}, " +
                "blocking=$blockingArtifactCount, " +
                "complete=${pendingArtifactScan.isComplete}, " +
                "effectiveComplete=$scanComplete, " +
                "residualArtifactCount=${artifactProgress.totalItemCount}, " +
                "cleanupResidualSongs=${pendingArtifacts.cleanupResidualSongKeys.size}, " +
                "cleanupFailed=${pendingArtifacts.cleanupFailed}"
        )
        return DownloadClearSettlement(
            activeSongKeys = emptySet(),
            activeOperationIds = emptySet(),
            batchJobsSettled = true,
            residualPendingArtifactSongKeys = pendingArtifacts.cleanupResidualSongKeys,
            residualPendingArtifactCount = artifactProgress.totalItemCount
        )
    }

    /** 用目录扫描得到的残留数量更新清空进度并落盘，供进程重启后恢复横幅 */
    private fun publishBlockedDownloadClearArtifactProgress(
        context: Context,
        token: DownloadAdmissionGate.ClearToken,
        activeKeys: Set<String>,
        artifactProgress: DownloadClearVisibility.ArtifactProgress,
        scanComplete: Boolean
    ) {
        val currentProgress = downloadClear.visibility.progress.value
        // 完整扫描已经给出当前目录的真实待清理数量，不能再带入
        // 上一轮任务总数，否则目录只剩少量文件时进度仍无法收敛
        val retainedTotalItemCount = resolveDownloadClearRetainedTotalItemCount(
            currentTotalItemCount = currentProgress?.totalItemCount,
            artifactTotalItemCount = artifactProgress.totalItemCount,
            scanComplete = scanComplete
        )
        downloadClear.visibility.update(
            token = token,
            phase = DownloadClearVisibility.ClearPhase.CLEANING,
            completedSteps = 2,
            affectedItemCount = maxOf(
                activeKeys.size,
                currentProgress?.affectedItemCount ?: 0
            ),
            failedItemCount = artifactProgress.failedItemCount
                .coerceAtMost(retainedTotalItemCount),
            completedItemCount = artifactProgress.completedItemCount
                .coerceAtMost(retainedTotalItemCount),
            totalItemCount = retainedTotalItemCount,
            resetItemWatermark = scanComplete
        )
        clearProgress.persistDownloadClearProgress(
            context = context,
            token = token
        )
    }

    /**
     * 删除仍属于本轮的工作文件与恢复凭据，并复查残留
     *
     * 后置：返回的 residualWorkingSongKeys 非空时调用方继续保留 fence
     */
    private fun deleteDownloadClearWorkingFiles(
        request: DownloadClearSettlementRequest,
        activeKeys: Set<String>
    ): DownloadClearSettlement {
        val appContext = request.appContext
        val batchCleanupKeys = activeKeys
            .filter { songKey -> cancellationRecovery.isCancellationCleanupStillCurrent(songKey, request.cancellationGenerations[songKey]) }
            .toSet()
        request.workingFilesBySongKey.forEach { (songKey, workingFiles) ->
            if (songKey !in batchCleanupKeys) return@forEach
            workingFiles.forEach(::deleteWorkingDownloadArtifacts)
        }
        deletePendingWorkingDownloadArtifacts(
            appContext,
            batchCleanupKeys
        )
        val pendingWorkingSongKeys = ManagedDownloadStorage
            .listPendingResumableDownloads(appContext)
            .mapTo(linkedSetOf()) { pendingDownload ->
                pendingDownload.song.stableKey()
            }
        val residualWorkingSongKeys = activeKeys
            .filter { songKey -> cancellationRecovery.isCancellationCleanupStillCurrent(songKey, request.cancellationGenerations[songKey]) }
            .filterTo(linkedSetOf()) { songKey ->
                val rememberedFiles = request.workingFilesBySongKey[songKey].orEmpty()
                rememberedFiles.any(::hasWorkingDownloadArtifact) ||
                    songKey in pendingWorkingSongKeys
            }
        return DownloadClearSettlement(
            activeSongKeys = emptySet(),
            activeOperationIds = emptySet(),
            batchJobsSettled = true,
            residualWorkingSongKeys = residualWorkingSongKeys,
            residualPendingArtifactSongKeys = emptySet(),
            residualPendingArtifactCount = 0
        )
    }
}
