package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.resolveStoredAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.policy.CompletedDownloadFinalizationAction
import moe.ouom.neriplayer.core.download.policy.commit.shouldDemotePublishedAudioForFinalization
import moe.ouom.neriplayer.core.download.policy.resolveCompletedDownloadFinalizationAction
import moe.ouom.neriplayer.core.download.presentation.shouldApplyTaskMutation
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStatus

private data class FinalizationAudio(
    val songKey: String,
    val storedAudio: StoredEntry,
    val completedAudio: StoredEntry?
)

internal class DownloadFinalization(
    private val admission: DownloadAdmission,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val catalogPublication: DownloadCatalogPublication,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val completedAudioReferences: AudioDownloadReferenceRegistry,
    private val coreCommit: DownloadCoreCommit,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val scheduling: DownloadScheduling,
    private val taskStore: DownloadTaskStore,
    private val port: DownloadFinalizationPort
) {
    internal suspend fun finalizeCompletedDownload(
        context: Context,
        song: SongItem,
        expectedAttemptId: Long? = null,
        operationId: String? = null,
        expectedArtifactLeaseId: String? = null,
        storedAudioHint: StoredEntry? = null,
        allowMissingTask: Boolean = false,
        directoryMutationLeaseOwned: Boolean = false,
        directoryUri: String? = null,
        admissionTicket: Long? = null,
        admissionAlreadyHeld: Boolean = false,
        expeditedAssetEnrichment: Boolean = false
    ) {
        val appContext = context.applicationContext
        if (!admissionAlreadyHeld) {
            val effectiveAdmissionTicket = admissionTicket
                ?: admission.openDownloadAdmissionTicketOrNull(appContext)
            if (effectiveAdmissionTicket == null) {
                NPLogger.d(
                    TAG,
                    "下载清空期间跳过完成收尾: song=${song.name}, operationId=$operationId"
                )
                return
            }
            val admitted = admission.admitDownloadMutation(
                context = appContext,
                admissionTicket = effectiveAdmissionTicket,
                stableKey = song.stableKey(),
                operationId = operationId
            ) {
                finalizeCompletedDownload(
                    context = appContext,
                    song = song,
                    expectedAttemptId = expectedAttemptId,
                    operationId = operationId,
                    expectedArtifactLeaseId = expectedArtifactLeaseId,
                    storedAudioHint = storedAudioHint,
                    allowMissingTask = allowMissingTask,
                    directoryMutationLeaseOwned = directoryMutationLeaseOwned,
                    directoryUri = directoryUri,
                    admissionTicket = effectiveAdmissionTicket,
                    admissionAlreadyHeld = true,
                    expeditedAssetEnrichment = expeditedAssetEnrichment
                )
            }
            if (!admitted) {
                NPLogger.d(
                    TAG,
                    "下载清空代次已失效，跳过完成收尾: " +
                        "song=${song.name}, operationId=$operationId"
                )
            }
            return
        }
        val sidecarReferences: DownloadedSidecarReferences? = null
        val (songKey, resolvedStoredAudio, completedAudio) = resolveFinalizationAudio(
            context, appContext, song, expectedAttemptId, operationId,
            expectedArtifactLeaseId, storedAudioHint, allowMissingTask, admissionTicket, sidecarReferences
        ) ?: return

        if (
            commitArtifacts.handleCancelledCompletedDownload(
                context = context,
                song = song,
                songKey = songKey,
                storedAudio = resolvedStoredAudio,
                sidecarReferences = sidecarReferences,
                expectedAttemptId = expectedAttemptId,
                operationId = operationId,
                expectedArtifactLeaseId = expectedArtifactLeaseId
            )
        ) {
            completedAudioReferences.releaseCompletedAudioReference(
                songKey = songKey,
                expectedAudio = completedAudio ?: resolvedStoredAudio
            )
            return
        }

        commitFinalizationAudio(
            context, song, songKey, resolvedStoredAudio, expectedAttemptId, operationId,
            expectedArtifactLeaseId, allowMissingTask, directoryMutationLeaseOwned,
            directoryUri, admissionTicket, expeditedAssetEnrichment
        )
    }

    private suspend fun recoverMissingFinalizationAudio(
        appContext: Context,
        context: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        expectedArtifactLeaseId: String?,
        expectedAttemptId: Long?
    ) {
        NPLogger.w(TAG, "下载完成但暂未找到音频引用，保留任务等待自动恢复: ${song.name}")
        port.updateTaskStatus(
            songKey,
            DownloadStatus.QUEUED,
            expectedAttemptId = expectedAttemptId
        )
        val operationRetryPersisted = operationId?.let { id ->
            try {
                DownloadExecutionRoomStore.updateState(
                    context = appContext,
                    operationId = id,
                    state = "RETRYABLE",
                    errorCode = "AUDIO_REFERENCE_MISSING"
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "持久化缺失音频引用重试状态失败，保留 artifact 恢复: " +
                        "song=${song.name}, operationId=$id, error=${error.message}",
                    error
                )
                false
            }
        } ?: false
        catalogArtifacts.markDownloadArtifactRetryable(
            context = context,
            song = song,
            leaseId = expectedArtifactLeaseId,
            errorCode = "AUDIO_REFERENCE_MISSING"
        )
        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        admission.scheduleStartupArtifactRecovery(appContext)
        val pumpScheduled = scheduling.wakeDownloadExecutionPump(
            context = appContext,
            reason = "completed_audio_reference_missing"
        )
        NPLogger.d(
            TAG,
            "缺失音频引用已转入自动恢复: song=${song.name}, " +
                "operationId=$operationId, persisted=$operationRetryPersisted, " +
                "pump=$pumpScheduled"
        )
    }

    private suspend fun resolveFinalizationAudio(
        context: Context,
        appContext: Context,
        song: SongItem,
        expectedAttemptId: Long?,
        operationId: String?,
        expectedArtifactLeaseId: String?,
        storedAudioHint: StoredEntry?,
        allowMissingTask: Boolean,
        admissionTicket: Long?,
        sidecarReferences: DownloadedSidecarReferences?
    ): FinalizationAudio? {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = appContext,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            NPLogger.d(
                TAG,
                "完成收尾准入票据已失效，保留持久凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }
        val songKey = song.stableKey()
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(appContext, operationId)) {
            NPLogger.d(TAG, "持久下载状态禁止自动收尾: operationId=$operationId")
            return null
        }
        val currentTask = taskStore.findTask(songKey)
        if (
            (currentTask == null && !allowMissingTask) ||
            (currentTask != null && !shouldApplyTaskMutation(currentTask, expectedAttemptId))
        ) {
            NPLogger.d(
                TAG,
                "忽略过期下载完成回调: song=${song.name}, expectedAttemptId=$expectedAttemptId, currentAttemptId=${currentTask?.attemptId}"
            )
            commitArtifacts.rollbackStaleCompletedDownload(
                context = context,
                song = song,
                // 过期回调不能认领当前内存桥, 它可能已经属于更新后的下载
                storedAudio = storedAudioHint,
                sidecarReferences = sidecarReferences,
                operationId = operationId
            )
            storedAudioHint?.let { staleAudio ->
                completedAudioReferences.releaseCompletedAudioReference(
                    songKey = songKey,
                    expectedAudio = staleAudio
                )
            }
            return null
        }
        // core 音频已通过完整性校验，完成回调开始后的收尾阶段仍需保留引用供首播复用
        val completedAudio = completedAudioReferences.peekCompletedAudioReference(song)
        if (expectedArtifactLeaseId != null) {
            runCatching {
                managedDownloadArtifactCoordinator.markCommitting(
                    context = context,
                    song = song,
                    expectedLeaseId = expectedArtifactLeaseId
                )
            }.onFailure { error ->
                NPLogger.w(TAG, "更新下载 artifact 提交状态失败: ${error.message}")
            }
        }
        val storedAudio = storedAudioHint
            ?: completedAudio
            ?: downloadRuntime.resolveStoredAudio(context, song)
            ?: ManagedDownloadStorage.findDownloadedAudio(context, song, forceRefresh = true)
        when (
            resolveCompletedDownloadFinalizationAction(
                hasStoredAudio = storedAudio != null,
                cancelled = downloadCancellation.isCancelled(songKey)
            )
        ) {
            CompletedDownloadFinalizationAction.ROLLBACK_CANCELLED -> {
                commitArtifacts.handleCancelledCompletedDownload(
                    context = context,
                    song = song,
                    songKey = songKey,
                    storedAudio = storedAudio,
                    sidecarReferences = sidecarReferences,
                    expectedAttemptId = expectedAttemptId,
                    operationId = operationId,
                    expectedArtifactLeaseId = expectedArtifactLeaseId
                )
                return null
            }
            CompletedDownloadFinalizationAction.COMPLETE_WITHOUT_STORED_AUDIO -> {
                recoverMissingFinalizationAudio(appContext, context, song, songKey, operationId, expectedArtifactLeaseId, expectedAttemptId)
                return null
            }
            CompletedDownloadFinalizationAction.COMPLETE -> Unit
        }
        return storedAudio?.let { FinalizationAudio(songKey, it, completedAudio) }
    }

    private suspend fun commitFinalizationAudio(
        context: Context,
        song: SongItem,
        songKey: String,
        resolvedStoredAudio: StoredEntry,
        expectedAttemptId: Long?,
        operationId: String?,
        expectedArtifactLeaseId: String?,
        allowMissingTask: Boolean,
        directoryMutationLeaseOwned: Boolean,
        directoryUri: String?,
        admissionTicket: Long?,
        expeditedAssetEnrichment: Boolean
    ) {
        val directoryCommitOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: "untracked-finalization:$songKey"
        val directoryCommitLease = if (directoryMutationLeaseOwned) {
            null
        } else {
            ManagedDownloadDirectoryMutationFence.acquireCommitLeaseOrNull(
                context = context,
                operationId = directoryCommitOperationId
            ) ?: throw DownloadStorageMutationDeferredException(directoryCommitOperationId)
        }
        try {
            val existingMetadata = downloadedAudioMetadataStore.read(
                context = context.applicationContext,
                audio = resolvedStoredAudio
            )
            val audioForFinalization = if (
                !resolvedStoredAudio.isPendingAudioWrite &&
                    shouldDemotePublishedAudioForFinalization(existingMetadata)
            ) {
                ManagedDownloadStorage.demotePublishedAudioForFinalization(
                    context = context.applicationContext,
                    audio = resolvedStoredAudio,
                    expectedMetadataFinalized = existingMetadata?.downloadFinalized
                ) ?: run {
                    NPLogger.w(
                        TAG,
                        "未最终化音频无法安全回退为 pending，保留等待重试: " +
                            "song=${song.name}, file=${resolvedStoredAudio.name}"
                    )
                    return
                }
            } else {
                resolvedStoredAudio
            }
            val finalizationMetadata = if (audioForFinalization === resolvedStoredAudio) {
                existingMetadata
            } else {
                downloadedAudioMetadataStore.read(
                    context = context.applicationContext,
                    audio = audioForFinalization
                )
            }
            // v15 元数据只作为输入，所有完成任务统一进入核心提交和增强流程
            coreCommit.completeCoreDownloadAndEnqueueEnrichment(
                context = context.applicationContext,
                song = song,
                storedAudio = audioForFinalization,
                existingMetadata = finalizationMetadata,
                artifactLeaseId = expectedArtifactLeaseId,
                expectedAttemptId = expectedAttemptId,
                operationId = operationId,
                allowMissingTask = allowMissingTask,
                directoryMutationLeaseOwned = directoryMutationLeaseOwned,
                directoryUri = directoryUri,
                admissionTicket = admissionTicket,
                expeditedAssetEnrichment = expeditedAssetEnrichment
            )
        } finally {
            directoryCommitLease?.close()
        }
    }
}

internal interface DownloadFinalizationPort {
    fun updateTaskStatus(
        songKey: String,
        status: DownloadStatus,
        expectedAttemptId: Long? = null,
        settleBatchPresentation: Boolean = true,
        operationId: String? = null,
        failureReason: DownloadFailureReason? = null
    )
}
