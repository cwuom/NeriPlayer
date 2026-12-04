package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongDeleteFailureDismissalStore
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadStartupStateRestore
import moe.ouom.neriplayer.core.download.manager.recovery.LegacyPreviewClips
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoverySummary
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshPreserveReason

internal class DownloadMigrationRecovery(
    private val admission: DownloadAdmission,
    private val catalogScan: DownloadCatalogScan,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val legacyPreviewClipRecovery: LegacyPreviewClips,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val downloadArtifactRecovery: DownloadArtifactRecovery,
    private val downloadStartupStateRestore: DownloadStartupStateRestore
) {
    internal suspend fun reconcileMaterializedLegacyDownloadsImpl(
        context: Context
    ): ManagedLibraryRefreshOutcome {
        val appContext = context.applicationContext
        val admissionTicket = downloadAdmissionGate.openTicketOrNull()
            ?: return ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS)
        return startupRecoveryState.startupRecoveryMutex.withLock {
            if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                return@withLock ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS)
            }
            downloadArtifactRecovery.recoverPendingAudioWritesFromRoot(
                context = appContext,
                admissionTicket = admissionTicket
            )
            downloadArtifactRecovery.recoverUnfinalizedPublishedAudioFromRoot(
                context = appContext,
                admissionTicket = admissionTicket
            )
            downloadStartupStateRestore.recoverPendingDownloadsForStartup(
                context = appContext,
                admissionTicket = admissionTicket
            )
            downloadArtifactRecovery.repairFinalizedDownloadedCoversFromRoot(
                context = appContext,
                admissionTicket = admissionTicket
            )
            if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                return@withLock ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS)
            }
            catalogScan.scanLocalFilesAwaitImpl(appContext, forceRefresh = true).also {
                legacyPreviewClipRecovery.markLegacyPreviewClipsFromRoot(
                    context = appContext,
                    admissionTicket = admissionTicket
                )
            }
        }
    }

    internal suspend fun reconcilePendingDownloadsAfterMigrationBlockedImpl(
        context: Context,
        sourceDirectoryUri: String? = null
    ) {
        val summary = reconcilePendingDownloadsBeforeMigrationDetailedImpl(
            context = context,
            sourceDirectoryUri = sourceDirectoryUri
        )
        if (!summary.isConverged) {
            NPLogger.i(
                TAG,
                "迁移 pending 尚未收敛，保留凭据等待下次 Worker: " +
                    "remaining=${summary.remainingArtifactCount}, " +
                    "initialComplete=${summary.initialScanComplete}, " +
                    "pendingComplete=${summary.pendingScanComplete}"
            )
        }
    }

    internal suspend fun reconcilePendingDownloadsBeforeMigrationDetailedImpl(
        context: Context,
        sourceDirectoryUri: String? = null,
        directoryMutationLeaseOwned: Boolean = false
    ): PendingDownloadRecoverySummary {
        val appContext = context.applicationContext
        return startupRecoveryState.startupRecoveryMutex.withLock {
            fun emptySummary(): PendingDownloadRecoverySummary {
                return PendingDownloadRecoverySummary(
                    leaseAcquired = directoryMutationLeaseOwned
                )
            }
            if (PersistentDownloadClearFenceStore.isActive(appContext)) {
                NPLogger.d(TAG, "下载清空栅栏仍在生效，延后迁移前 pending 收敛")
                return@withLock emptySummary()
            }
            val admissionTicket = downloadAdmissionGate.openTicketOrNull()
            if (
                admissionTicket == null ||
                    !admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
            ) {
                NPLogger.d(
                    TAG,
                    "下载清空准入未打开，延后迁移前 pending 收敛"
                )
                return@withLock emptySummary()
            }
            val initialState = ManagedLibraryProcessingCoordinator.restore(appContext)
            if (initialState is ManagedLibraryProcessingState.Running) {
                NPLogger.d(
                    TAG,
                    "已有目录处理正在运行，迁移前 pending 收敛延后: " +
                        "operationId=${initialState.operationId}"
                )
                return@withLock emptySummary()
            }
            if (
                initialState is ManagedLibraryProcessingState.WaitingForRetry &&
                    initialState.reason != ManagedLibraryProcessingReason.DIRECTORY_CHANGE
            ) {
                NPLogger.d(
                    TAG,
                    "已有其他类型处理等待重试，迁移前 pending 收敛延后: " +
                        "operationId=${initialState.operationId}"
                )
                return@withLock emptySummary()
            }
            val mutationLease = if (directoryMutationLeaseOwned) {
                null
            } else {
                try {
                    ManagedDownloadDirectoryMutationFence.closeAndDrain()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.w(
                        TAG,
                        "迁移前 pending 收敛无法取得目录租约: ${error.message}",
                        error
                    )
                    return@withLock emptySummary()
                }
            }
            try {
                // 清空可能在等待目录租约时启动，重新确认持久栅栏后再触碰 pending
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    NPLogger.d(
                        TAG,
                        "下载清空栅栏在迁移前租约取得后生效，延后 pending 收敛"
                    )
                    return@withLock emptySummary()
                }
                val stateWhileLeased = ManagedLibraryProcessingCoordinator.restore(appContext)
                if (stateWhileLeased is ManagedLibraryProcessingState.Running) {
                    NPLogger.d(
                        TAG,
                        "取得目录租约后发现目录处理已开始，迁移前 pending 收敛延后: " +
                            "operationId=${stateWhileLeased.operationId}"
                    )
                    return@withLock emptySummary()
                }
                if (
                    stateWhileLeased is ManagedLibraryProcessingState.WaitingForRetry &&
                        stateWhileLeased.reason != ManagedLibraryProcessingReason.DIRECTORY_CHANGE
                    ) {
                    NPLogger.d(TAG, "目录租约内发现其他处理状态，迁移前 pending 收敛延后")
                    return@withLock emptySummary()
                }
                recoverMigrationPendingAudio(appContext, sourceDirectoryUri, admissionTicket)
            } finally {
                mutationLease?.close()
            }
        }
    }

    private suspend fun recoverMigrationPendingAudio(
        appContext: Context,
        sourceDirectoryUri: String?,
        admissionTicket: Long
    ): PendingDownloadRecoverySummary {
        NPLogger.i(
            TAG,
            "迁移状态占位前先收敛 pending 音频，使用独占目录租约"
        )
        // 迁移不需要保留下载中的中间产物，先整体删除 .tmp 再做状态检查
        ManagedDownloadStorage.discardMigrationTemporaryDirectory(
            context = appContext,
            directoryUri = sourceDirectoryUri
        )
        val recovery = downloadArtifactRecovery.recoverPendingAudioWritesFromRoot(
            context = appContext,
            directoryMutationLeaseOwned = true,
            directoryUri = sourceDirectoryUri,
            admissionTicket = admissionTicket
        )
        val pendingScan = runCatching {
            // 源目录只用于确认迁移阻塞项，写回仍遵循当前配置根目录
            ManagedDownloadStorage.scanPendingDownloadArtifacts(
                context = appContext,
                directoryUri = sourceDirectoryUri,
                useDefaultRootWhenDirectoryUriMissing = true
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                TAG,
                "迁移前 pending 最终扫描失败，保留源目录凭据: ${error.message}",
                error
            )
            return recovery.copy(
                leaseAcquired = true,
                pendingScanComplete = false
            )
        }
        val summary = recovery.copy(
            leaseAcquired = true,
            pendingScanComplete = pendingScan.isComplete,
            // metadata-only 凭据会被迁移保留，只有与 pending 音频配对的项需要恢复
            remainingArtifactCount = pendingScan.migrationBlockingArtifactCount
        )
        NPLogger.i(
            TAG,
            "迁移前 pending 收敛检查完成: " +
                "audio=${summary.discoveredAudioCount}, " +
                "attempted=${summary.attemptedAudioCount}, " +
                "failed=${summary.failedAudioCount}, " +
                "remaining=${summary.remainingArtifactCount}, " +
                "metadataOnly=${pendingScan.migrationMetadataOnlyArtifactCount}, " +
                "complete=${summary.pendingScanComplete}"
        )
        return summary
    }

    internal fun dismissDownloadedSongDeleteFailure(context: Context, deleteId: Long) {
        synchronized(downloadedSongCatalog.mutationLock) {
            val progress = downloadedSongDeletes.progress.value
            if (progress == null || progress.deleteId != deleteId ||
                progress.phase != DownloadedSongDeletePhase.FAILED
            ) {
                return
            }
            downloadedSongDeletes.updateFailureDismissed(true)
            DownloadedSongDeleteFailureDismissalStore.write(context, true)
        }
    }

    internal fun resetDownloadedSongDeleteFailureDismissal(context: Context) {
        synchronized(downloadedSongCatalog.mutationLock) {
            downloadedSongDeletes.updateFailureDismissed(false)
            DownloadedSongDeleteFailureDismissalStore.write(context, false)
        }
    }
}
