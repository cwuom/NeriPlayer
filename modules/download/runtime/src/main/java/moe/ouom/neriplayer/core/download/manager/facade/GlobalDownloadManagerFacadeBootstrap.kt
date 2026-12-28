package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import androidx.annotation.VisibleForTesting
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongDeleteFailureDismissalStore
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.host.TERMINAL_OPERATION_PRUNE_LIMIT
import moe.ouom.neriplayer.core.download.execution.host.TERMINAL_OPERATION_RETENTION_MS
import moe.ouom.neriplayer.core.download.execution.notification.DownloadExecutionNotificationController
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.DownloadStorageRecoveryWorker
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearRecovery
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClear
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressController
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DOWNLOAD_LIBRARY_SCAN_TARGET_MS
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadStartupStateRestore
import moe.ouom.neriplayer.core.download.manager.recovery.LegacyPreviewClips
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.manager.state.PostponedArtifactRecovery
import moe.ouom.neriplayer.core.download.observability.DownloadStartupRecoveryJournal
import moe.ouom.neriplayer.core.download.observability.DownloadStartupTrace
import moe.ouom.neriplayer.core.download.policy.runDownloadStartupRecoverySafely
import moe.ouom.neriplayer.core.download.policy.shouldRunInitialDownloadScan
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.data.model.download.BatchDownloadOverallProgress
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val STARTUP_INITIAL_SCAN_WAIT_TIMEOUT_MS =
    DOWNLOAD_LIBRARY_SCAN_TARGET_MS

internal const val STARTUP_RECOVERY_RETRY_DELAY_MS = 350L

internal const val STARTUP_RECOVERY_MAX_ATTEMPTS = 3

internal class DownloadStartup(
    private val activeDownloadOperationsFlow: StateFlow<Boolean>,
    private val admission: DownloadAdmission,
    private val batchDownloadProgressFlow: StateFlow<BatchDownloadOverallProgress?>,
    private val catalogPublication: DownloadCatalogPublication,
    private val catalogScan: DownloadCatalogScan,
    private val clearRecovery: DownloadClearRecovery,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val legacyPreviewClipRecovery: LegacyPreviewClips,
    private val progressController: DownloadProgressController,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val downloadStartupStateRestore: DownloadStartupStateRestore,
    private val downloadTaskClear: DownloadTaskClear,
    private val downloadArtifactRecovery: DownloadArtifactRecovery
) {
    internal fun initializeImpl(context: Context) {
        if (!startupRecoveryState.tryStartInitialization()) return
        val appContext = context.applicationContext
        restoreDownloadedSongDeleteFailureDismissal(appContext)
        val previousStartup = DownloadStartupRecoveryJournal.read(appContext)
        DownloadStartupRecoveryJournal.install(appContext)
        // 先记录启动恢复起点，后续轻量泵和首个真实传输共享同一代次
        val startupGeneration = DownloadStartupTrace.begin(previousStartup?.generation)
        previousStartup?.let { record ->
            NPLogger.d(
                TAG,
                "发现上一次启动恢复现场: generation=${record.generation}, " +
                    "phase=${record.phase}, reason=${record.blockedReason}"
            )
        }
        progressController.observeDownloadProgress(activeDownloadOperationsFlow, batchDownloadProgressFlow)
        DownloadExecutionNotificationController.initialize(appContext)
        downloadStartupStateRestore.observeStorageStartupRecovery(appContext)
        // 在调度启动协程前恢复持久横幅，让重启中的迁移首帧就能显示
        ManagedLibraryProcessingCoordinator.restoreImmediately(appContext)
        // 空间不足时由独立 worker 低频探测，避免共享泵在满盘上忙等
        DownloadStorageRecoveryWorker.schedule(appContext)
        scope.launch {
            // 启动恢复请求绑定创建时的代次，清空期间排队的旧请求不能换用新票据
            val startupAdmissionTicket = downloadAdmissionGate.openTicketOrNull()
            val startupRecovered = runDownloadStartupRecoverySafely(
                block = {
                    runStartupRecoveryAttempt(appContext, startupAdmissionTicket, startupGeneration)
                },
                maxAttempts = STARTUP_RECOVERY_MAX_ATTEMPTS,
                retryDelayMs = STARTUP_RECOVERY_RETRY_DELAY_MS,
                onFailure = { error ->
                    NPLogger.e(
                        TAG,
                        "下载启动恢复尝试失败，保留持久化状态等待重试: " +
                            "error=${error.message}",
                        error
                    )
                }
            )
            if (!startupRecovered) {
                startupRecoveryState.markStartupProgressRestoreReady()
                scheduling.wakeStartupDownloadExecutionAfterProgressRestore(
                    context = appContext,
                    generation = startupGeneration
                )
            }
        }
    }

    internal suspend fun runStartupRecoveryAttempt(
        appContext: Context,
        startupAdmissionTicket: Long?,
        startupGeneration: Long
    ) {
        val restoredProcessingState =
            ManagedLibraryProcessingCoordinator.restore(appContext)
        var restoredDirectoryOperationId = restoredProcessingState
            .takeIf {
                it.reason == ManagedLibraryProcessingReason.DIRECTORY_CHANGE
            }
            ?.operationId
        startupRecoveryState.startupRecoveryMutex.withLock recovery@{
            if (resumePersistedClearAtStartup(appContext, restoredDirectoryOperationId)) {
                return@recovery
            }
            if (
                startupAdmissionTicket == null ||
                    !admission.isDownloadAdmissionTicketCurrent(
                        appContext,
                        startupAdmissionTicket
                    )
            ) {
                startupRecoveryState.markStartupProgressRestoreReady()
                NPLogger.d(TAG, "启动恢复票据已失效，跳过旧恢复请求")
                return@recovery
            }
            restoreStartupDownloadExecution(appContext, startupAdmissionTicket, startupGeneration)
            // 迁移凭据必须先于任何旧库回填或目录 I/O 恢复。迁移 worker
            // 会独占目录栅栏并在最终扫描发布后再放行后续启动流程
            val migrationRecoveryPresent = try {
                ManagedDownloadMigrationWorker.hasPersistedMigrationRecovery(appContext)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "迁移恢复凭据检查失败，保守跳过启动目录操作: ${error.message}",
                    error
                )
                restoredDirectoryOperationId?.let { operationId ->
                    ManagedLibraryProcessingCoordinator.waitingForRetry(
                        appContext,
                        operationId
                    )
                }
                return@recovery
            }
            val resumedMigrationWorkId = try {
                ManagedDownloadMigrationWorker.resumePersistedRequestIfNeeded(appContext)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "迁移恢复检查暂时失败，保留请求并跳过启动目录操作: ${error.message}",
                    error
                )
                restoredDirectoryOperationId?.let { operationId ->
                    ManagedLibraryProcessingCoordinator.waitingForRetry(
                        appContext,
                        operationId
                    )
                }
                return@recovery
            }
            // 终态迁移可能在上次进程终止时只留下 WaitingForRetry。恢复器会在
            // 无活动 Worker 时收尾该状态，因此不能继续用启动前捕获的旧 operationId。
            restoredDirectoryOperationId = ManagedLibraryProcessingCoordinator.state.value
                .takeIf {
                    it.reason == ManagedLibraryProcessingReason.DIRECTORY_CHANGE
                }
                ?.operationId
            if (resumedMigrationWorkId != null || migrationRecoveryPresent) {
                NPLogger.i(
                    TAG,
                    if (resumedMigrationWorkId != null) {
                        "启动恢复迁移任务，跳过并行目录扫描: workId=$resumedMigrationWorkId"
                    } else {
                        "检测到待处理迁移凭据，跳过并行目录扫描，等待显式恢复"
                    }
                )
                return@recovery
            }
            recoverAndScanStartupCatalog(appContext, startupAdmissionTicket, restoredDirectoryOperationId)
        }
    }

    private suspend fun resumePersistedClearAtStartup(
        appContext: Context,
        restoredDirectoryOperationId: String?
    ): Boolean {
        // 物理删除已经完成但 catalog 或 intent 尚未同时落盘时
        // 上一进程可能先释放了下载栅栏，重新启动时以 intent 为准
        // 先重建 FULL 栅栏，再进入统一回放路径
        val pendingFullDeleteIntent =
            PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
        if (!pendingFullDeleteIntent &&
            PersistentDownloadedSongDeleteIntentStore.hasUnconfirmedForEpoch(
                appContext, PersistentDownloadClearFenceStore.currentEpoch(appContext)
            ) &&
            PersistentDownloadClearFenceStore.hasPersistedFence(appContext) &&
            PersistentDownloadClearFenceStore.activePurpose(appContext) ==
                DownloadClearPurpose.FULL_LIBRARY_DELETE
        ) {
            // 崩溃可能发生在归档未确认引用之后、释放下载栅栏之前
            PersistentDownloadClearFenceStore.clear(appContext)
        }
        if (!PersistentDownloadClearFenceStore.isActive(appContext) &&
            pendingFullDeleteIntent
        ) {
            PersistentDownloadClearFenceStore.beginClear(
                DownloadClearPurpose.FULL_LIBRARY_DELETE
            )
            if (!PersistentDownloadClearFenceStore.activate(appContext)) {
                NPLogger.w(
                    TAG,
                    "待完成的全选删除栅栏暂未落盘，保留恢复意图等待重试"
                )
            }
        }
        if (PersistentDownloadClearFenceStore.isActive(appContext)) {
            startupRecoveryState.markStartupProgressRestoreReady()
            val persistedClearPurpose =
                PersistentDownloadClearFenceStore.activePurpose(appContext)
            val clearPurpose = if (
                pendingFullDeleteIntent
            ) {
                DownloadClearPurpose.FULL_LIBRARY_DELETE
            } else {
                persistedClearPurpose
            }
            NPLogger.w(
                TAG,
                "检测到未完成的下载清空，跳过启动恢复并继续收敛: purpose=$clearPurpose"
            )
            DownloadExecutionHosts.cancelAllOwned(appContext)
            if (clearPurpose == DownloadClearPurpose.FULL_LIBRARY_DELETE &&
                PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
            ) {
                // 全选删除必须先恢复旧 catalog，再按持久意图回放
                // 否则进程在隐藏 catalog 后死亡会只剩一条无目标的清空栅栏
                catalogScan.restorePersistedDownloadedSongs(appContext)
                clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(appContext)
            } else {
                // 清空的是任务展示，不是已经提交的音频，先恢复 catalog
                // 防止进程死亡后的瞬时空扫描把可播放歌曲变成白色条目
                catalogScan.restorePersistedDownloadedSongs(appContext)
                clearRecovery.scheduleTaskClearHardDeadline(appContext)
                downloadTaskClear.requestAllDownloadTaskCancellation(
                    purpose = clearPurpose,
                    forceConvergence = true
                )
                // 进程重启不能让栅栏一直等到下一次启动，持久栅栏存在时做一次有界重试
                clearRecovery.scheduleDeferredTaskClearRecovery(
                    context = appContext,
                    purpose = clearPurpose
                )
            }
            restoredDirectoryOperationId?.let { operationId ->
                ManagedLibraryProcessingCoordinator.waitingForRetry(
                    appContext,
                    operationId
                )
            }
            return true
        }
        return false
    }

    private suspend fun restoreStartupDownloadExecution(
        appContext: Context,
        startupAdmissionTicket: Long,
        startupGeneration: Long
    ) {
        // 先记录系统用户主动结束进程，再恢复任务卡片；否则旧的 RUNNING
        // 行会在卡片恢复后才被标记，下一轮刷新可能永久保留旧进度状态
        val processStoppedKeys = DownloadExecutionHosts.default
            .markUserRequestedProcessExitOperations(appContext)
        if (processStoppedKeys.isNotEmpty()) {
            NPLogger.i(
                TAG,
                "检测到系统用户停止进程，恢复未完成 UIDT 下载: " +
                    "count=${processStoppedKeys.size}"
            )
        }
        val orphanedRunningKeys = runCatching {
            DownloadExecutionRoomStore.requeueOrphanedRunningOperations(appContext)
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "回收旧进程传输或提交任务失败，保留状态等待下次启动: " +
                    error.message,
                error
            )
            emptySet()
        }
        if (orphanedRunningKeys.isNotEmpty()) {
            NPLogger.i(
                TAG,
                "旧进程传输和未确认提交已重新排队: count=${orphanedRunningKeys.size}"
            )
        }
        // 先恢复 Room 进度再打开交互闸门，避免重启 Worker 以空任务列表运行
        downloadStartupStateRestore.repairPersistedPostCoreBatchCompletions(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        downloadStartupStateRestore.restorePersistedBatchDownloadPresentations(appContext)
        if (appContext.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI) {
            val startupNetworkGeneration =
                audioNetworkRecovery.currentDownloadNetworkGeneration()
            runCatching {
                DownloadExecutionRoomStore.clearAllOpenBatchNetworkPolicyFences(
                    context = appContext,
                    networkGeneration = startupNetworkGeneration
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "在线冷启动解除旧网络等待围栏失败，保留网络唤醒兜底: " +
                        error.message,
                    error
                )
            }
        }
        val rearmedRetryableKeys = try {
            DownloadExecutionRoomStore.rearmRetryableOperationsAfterProcessRestart(
                appContext
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "重启下载退避队列失败，保留原截止时间等待持久唤醒: ${error.message}",
                error
            )
            emptySet()
        }
        if (rearmedRetryableKeys.isNotEmpty()) {
            NPLogger.i(
                TAG,
                "重启待重试下载已立即重新排队: count=${rearmedRetryableKeys.size}"
            )
        }
        downloadStartupStateRestore.restorePersistedDownloadProgress(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        scheduling.resumePostCoreDownloadsAfterProgressRestore(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        scheduling.wakeStartupDownloadExecutionAfterProgressRestore(
            context = appContext,
            generation = startupGeneration
        )
    }

    @VisibleForTesting
    internal suspend fun recoverAndScanStartupCatalog(
        appContext: Context,
        startupAdmissionTicket: Long,
        restoredDirectoryOperationId: String?
    ) {
        // 旧下载数据库回填不得阻塞首屏，目录和 catalog 恢复完成后由调度器后台执行
        DownloadHosts.environment.awaitInteractiveContent()
        val startupRecovery = ManagedDownloadStorage.consumeStartupRecoveryResult()
        if (startupRecovery.failedCount > 0) {
            NPLogger.w(
                TAG,
                "启动存储恢复存在未确认项，安排持久临时写入清理复查: " +
                    "failed=${startupRecovery.failedCount}"
            )
            commitArtifacts.schedulePersistedTerminalTemporaryWriteCleanup(appContext)
        }
        val restoredCatalog = catalogScan.restorePersistedDownloadedSongs(appContext)
        DownloadExecutionRoomStore.createOperationStore().pruneTerminalOperations(
            context = appContext,
            cutoffMs = System.currentTimeMillis() -
                TERMINAL_OPERATION_RETENTION_MS,
            limit = TERMINAL_OPERATION_PRUNE_LIMIT
        )
        downloadStartupStateRestore.recoverPendingDownloadsForStartup(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        downloadArtifactRecovery.repairFinalizedDownloadedCoversFromRoot(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        legacyPreviewClipRecovery.markLegacyPreviewClipsFromRoot(
            context = appContext,
            admissionTicket = startupAdmissionTicket
        )
        moe.ouom.neriplayer.data.local.database.maintenance.LegacyJsonCleanupRequests.schedule(
            appContext,
            "download-startup"
        )
        if (
            !shouldRunInitialDownloadScan(
                catalogReady = restoredCatalog,
                hasRecoveredEntries = startupRecovery.hasRecoveredEntries
            ) && restoredDirectoryOperationId == null
        ) {
            return
        }
        // 让首屏协程先获得一次调度机会，避免为目录扫描固定空等
        yield()
        // 等待期间也可能换目录，收尾要认的是扫描开始时的目录
        val recovery = PostponedArtifactRecovery(
            rootKey = ManagedDownloadStorage.currentSnapshotRootKey(appContext),
            admissionTicket = startupAdmissionTicket
        )
        val refreshOutcome = withTimeoutOrNull(STARTUP_INITIAL_SCAN_WAIT_TIMEOUT_MS.milliseconds) {
            catalogScan.scanLocalFilesAwaitImpl(
                appContext,
                forceRefresh = true
            )
        }
        if (refreshOutcome == null) {
            NPLogger.w(
                TAG,
                "启动目录扫描超过交互等待预算，继续后台扫描并保留恢复状态: " +
                    "timeoutMs=$STARTUP_INITIAL_SCAN_WAIT_TIMEOUT_MS"
            )
            restoredDirectoryOperationId?.let { operationId ->
                ManagedLibraryProcessingCoordinator.waitingForRetry(
                    appContext,
                    operationId
                )
            }
            // 先记下再安排对账，扫描恰好在超时前后发布时由对账扫描接手
            startupRecoveryState.postponedArtifactRecovery.postpone(recovery)
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            return
        }
        if (refreshOutcome is ManagedLibraryRefreshOutcome.Published) {
            admission.scheduleStartupArtifactRecovery(appContext)
        } else {
            // 只等下一次发布，不主动补扫：目录刚读失败，马上再扫可能把暂时读空当成真的空，误清下载列表
            startupRecoveryState.postponedArtifactRecovery.postpone(recovery)
            NPLogger.w(
                TAG,
                "初始下载目录扫描未发布，保留 artifact 收尾凭据等待后续重试: " +
                    "outcome=${refreshOutcome::class.simpleName}"
            )
        }
        restoredDirectoryOperationId?.let { operationId ->
            if (refreshOutcome is ManagedLibraryRefreshOutcome.Published) {
                ManagedLibraryProcessingCoordinator.complete(
                    appContext,
                    operationId
                )
            } else {
                ManagedLibraryProcessingCoordinator.waitingForRetry(
                    appContext,
                    operationId
                )
            }
        }
    }

    internal fun restoreDownloadedSongDeleteFailureDismissal(context: Context) {
        downloadedSongDeletes.updateFailureDismissed(
            DownloadedSongDeleteFailureDismissalStore.read(context)
        )
    }
}
