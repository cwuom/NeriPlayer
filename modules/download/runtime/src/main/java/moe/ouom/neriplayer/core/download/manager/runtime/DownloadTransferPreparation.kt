package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.PreparedConfirmedDownload
import moe.ouom.neriplayer.core.download.ReleasableSongExecutionLockScope
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.batch.DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.PreExistingDownloadedAudioAction
import moe.ouom.neriplayer.core.download.policy.publication.isUnfinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.resolvePreExistingDownloadedAudioAction
import moe.ouom.neriplayer.core.download.policy.shouldClearNetworkPolicyPauseAfterCancellationSettled
import moe.ouom.neriplayer.core.download.policy.shouldForceFreshStartStorageScan
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.stableKey

internal fun requiresFreshTransfer(
    prepared: PreparedConfirmedDownload
): Boolean {
    return prepared.requiresFreshTransfer ||
        (prepared.artifactClaim as? ManagedDownloadArtifactClaim.Acquired)
            ?.preservesExistingReference == true
}

internal class DownloadTransferPreparation(
    private val batchRequests: DownloadBatchRequests,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val catalogPublication: DownloadCatalogPublication,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val executionState: DownloadExecutionState,
    private val finalization: DownloadFinalization,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val downloadExistingAudio: DownloadExistingAudio,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates,
    private val downloadBatchFinalizationLookup: DownloadBatchFinalizationLookup,
    private val downloadOptimisticCatalogEntry: DownloadOptimisticCatalogEntry,
    private val downloadTransferAdmission: DownloadTransferAdmission,
    private val downloadNetworkPolicy: DownloadNetworkPolicy
) {
    internal suspend fun settleBeforeConfirmedTransfer(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?,
        cleanupBeforeStart: Boolean,
        lock: ReleasableSongExecutionLockScope
    ): Boolean? {
        val attemptId = prepared.attemptId
        val acquiredLeaseId = prepared.acquiredLeaseId
        if (!awaitPreviousDownloadCancellation(appContext, song, songKey, operationId, attemptId, lock)) {
            return null
        }
        audioOperations.removeNetworkPolicyPaused(setOf(songKey))
        if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
            NPLogger.d(TAG, "单曲下载等待取消收敛后已过期: song=${song.name}, generation=$requestGeneration")
            taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
            return null
        }
        if (
            operationId != null &&
                !DownloadExecutionRoomStore.isExecutionOwned(
                    context = appContext,
                    operationId = operationId,
                    stableKey = songKey
                )
        ) {
            acquiredLeaseId?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedLeaseId = leaseId
                )
            }
            taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
            return null
        }
        if (prepared.requiresFinalizationRecovery) {
            recoverConfirmedDownloadFinalization(appContext, song, operationId, prepared, admissionTicket)
            return null
        }
        val artifactClaim = prepared.artifactClaim
        val preserveArtifactForRepair =
            artifactClaim is ManagedDownloadArtifactClaim.RepairRequired ||
                (artifactClaim as? ManagedDownloadArtifactClaim.Acquired)
                    ?.preservesExistingReference == true
        val forceFreshTransfer = requiresFreshTransfer(prepared)
        if (cleanupBeforeStart && !preserveArtifactForRepair) {
            commitArtifacts.cleanupDownloadArtifactsBeforeFreshStart(
                context = appContext,
                song = song,
                forceStorageRefresh = shouldForceFreshStartStorageScan(
                    isBatchOperation = prepared.isBatchOperation
                ),
                preserveExistingAudio = forceFreshTransfer
            )
        }
        if (
            cleanupBeforeStart &&
                operationId != null &&
                !DownloadExecutionRoomStore.markStagingPrepared(
                    context = appContext,
                    operationId = operationId,
                    stableKey = songKey
                )
        ) {
            error("failed to persist prepared download staging")
        }
        if (shouldSkipDownload(appContext, song)) {
            settleSkippedLocalDownload(appContext, song, songKey, operationId, requestGeneration, acquiredLeaseId, attemptId)
            return null
        }
        val fastCachedSong = if (forceFreshTransfer) {
            null
        } else {
            downloadExistingAudio.findFastCachedDownloadedSong(appContext, song)
        }
        if (fastCachedSong != null) {
            settleCachedConfirmedDownload(
                appContext, song, songKey, operationId, requestGeneration, acquiredLeaseId, attemptId, fastCachedSong
            )
            return null
        }
        if (settleExistingConfirmedDownloadIfPresent(
                appContext, song, songKey, operationId, requestGeneration, acquiredLeaseId, attemptId,
                admissionTicket, forceFreshTransfer
            )
        ) return null
        return forceFreshTransfer
    }

    private suspend fun awaitPreviousDownloadCancellation(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        attemptId: Long,
        lock: ReleasableSongExecutionLockScope
    ): Boolean {
        val cancellationSettled = lock.withoutSongExecutionLock {
            downloadRuntime.awaitSongCancellationSettled(
                songKey = songKey,
                timeoutMs = DOWNLOAD_CANCEL_FAST_SETTLE_TIMEOUT_MS
            )
        }
        if (!shouldClearNetworkPolicyPauseAfterCancellationSettled(cancellationSettled)) {
            NPLogger.w(
                TAG,
                "前一下载取消未在预算内收敛，保留网络暂停标记: " +
                    "song=${song.name}, songKey=$songKey"
            )
            if (audioOperations.isNetworkPolicyPaused(songKey)) {
                downloadTaskPresentationUpdates.updateTaskStatusImpl(
                    songKey = songKey,
                    status = DownloadStatus.WAITING_NETWORK,
                    expectedAttemptId = attemptId
                )
                operationId?.let { id ->
                    runCatching {
                        DownloadExecutionRoomStore.updateState(
                            context = appContext,
                            operationId = id,
                            state = "RETRYABLE",
                            errorCode = "CANCELLATION_SETTLEMENT_PENDING"
                        )
                        WifiBoundDownloadWakeWorker.rearmAfterNetworkPolicyWait(
                            context = appContext,
                            operationId = id
                        )
                    }.onFailure { error ->
                        NPLogger.w(
                            TAG,
                            "登记取消收敛后的 WIFI 唤醒失败: " +
                                "operationId=$id, error=${error.message}",
                            error
                        )
                    }
                }
            }
            return false
        }
        return true
    }

    private suspend fun recoverConfirmedDownloadFinalization(
        appContext: Context,
        song: SongItem,
        operationId: String?,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?
    ) {
        val artifactClaim = prepared.artifactClaim
        val claimedArtifact = when (artifactClaim) {
            is ManagedDownloadArtifactClaim.AlreadyDownloaded -> artifactClaim.artifact
            is ManagedDownloadArtifactClaim.RepairRequired -> artifactClaim.artifact
            else -> null
        }
        val storedAudio = downloadBatchFinalizationLookup.findPendingAudioForFinalization(
            context = appContext,
            song = song,
            operationId = operationId,
            preferredAudioName = claimedArtifact?.audioName,
            preferredAudioReference = claimedArtifact?.audioReference
        )
        if (storedAudio == null) {
            NPLogger.w(
                TAG,
                "未找到可确认的已下载音频，保留 operation 等待恢复: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "userInitiated=${prepared.userInitiated}, " +
                    "artifactState=${claimedArtifact?.state}, " +
                    "claim=${artifactClaim?.javaClass?.simpleName}"
            )
            return
        }
        finalization.finalizeCompletedDownload(
            context = appContext,
            song = song,
            expectedAttemptId = prepared.attemptId,
            operationId = operationId,
            expectedArtifactLeaseId = prepared.acquiredLeaseId,
            storedAudioHint = storedAudio,
            allowMissingTask = true,
            admissionTicket = admissionTicket
        )
    }

    private suspend fun settleSkippedLocalDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        acquiredLeaseId: String?,
        attemptId: Long
    ) {
        acquiredLeaseId?.let { leaseId ->
            catalogArtifacts.releaseDownloadArtifactClaim(appContext, song, leaseId)
        }
        val durableSettled = settleAlreadyDownloadedOperation(
            context = appContext,
            song = song,
            operationId = operationId,
            expectedAttemptId = attemptId,
            reason = "LOCAL_SONG_SKIPPED"
        )
        if (operationId != null && !durableSettled) {
            NPLogger.w(
                TAG,
                "本地歌曲跳过但 operation 尚未完成 CAS，保留任务等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
        batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
            appContext,
            setOf(songKey),
            requestGeneration
        )
    }

    private suspend fun settleCachedConfirmedDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        acquiredLeaseId: String?,
        attemptId: Long,
        fastCachedSong: DownloadedSong
    ) {
        // 快索引可能先于 SAF 全量快照恢复；远端 SongItem 没有本地路径时，
        // 必须回退到 catalog 已验证的正式引用，否则缓存命中会被误判为 Retry
        val storedAudio = downloadRuntime.resolveStoredAudio(appContext, song)
            ?: resolveStoredAudio(appContext, fastCachedSong.filePath)
            ?: resolveStoredAudio(appContext, fastCachedSong.mediaUri)
            ?: run {
                NPLogger.w(
                    TAG,
                    "缓存命中但无法定位正式音频，保留 operation 等待重试: " +
                        "song=${song.name}, operationId=$operationId"
                )
                return
            }
        if (!catalogArtifacts.markDownloadArtifactFinalized(
                context = appContext,
                song = song,
                storedAudio = storedAudio,
                leaseId = acquiredLeaseId
            )
        ) {
            NPLogger.w(
                TAG,
                "缓存命中但 artifact 未完成收尾，保留 operation 等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        acquiredLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        val repairedSong = downloadExistingAudio.repairDownloadedCoverIfMissing(
            context = appContext,
            song = song,
            downloadedSong = fastCachedSong
        )
        if (repairedSong != fastCachedSong) {
            downloadRuntime.publishOptimisticDownloadedSongs(appContext, listOf(repairedSong))
        }
        NPLogger.d(TAG, "单曲下载命中下载目录缓存并直接完成: song=${song.name}, songKey=$songKey")
        val durableSettled = settleAlreadyDownloadedOperation(
            context = appContext,
            song = song,
            operationId = operationId,
            expectedAttemptId = attemptId,
            reason = "DOWNLOAD_CACHE_HIT"
        )
        if (operationId != null && !durableSettled) {
            NPLogger.w(
                TAG,
                "缓存命中但 operation 尚未完成 CAS，保留任务等待重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
        batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
            appContext,
            setOf(songKey),
            requestGeneration
        )
    }

    private suspend fun settleExistingConfirmedDownloadIfPresent(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        acquiredLeaseId: String?,
        attemptId: Long,
        admissionTicket: Long?,
        forceFreshTransfer: Boolean
    ): Boolean {
        val existingAudio = if (forceFreshTransfer) {
            null
        } else {
            downloadExistingAudio.findExistingDownloadedAudio(
                context = appContext,
                song = song,
                snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(appContext),
                allowStorageLookup = false
            )
        }
        val needsFinalization = existingAudio?.let { audio ->
            isUnfinalizedDownloadedMetadata(
                downloadedAudioMetadataStore.read(appContext, audio)
            )
        } == true
        val existingAudioAction = resolvePreExistingDownloadedAudioAction(
            hasExistingAudio = existingAudio != null,
            needsFinalization = needsFinalization
        )
        if (existingAudio != null) {
            if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
                NPLogger.d(TAG, "单曲下载命中已存在文件时已过期: song=${song.name}, generation=$requestGeneration")
                taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
                return true
            }
            if (existingAudioAction == PreExistingDownloadedAudioAction.FINALIZE_EXISTING) {
                finalization.finalizeCompletedDownload(
                    context = appContext,
                    song = song,
                    expectedAttemptId = attemptId,
                    storedAudioHint = existingAudio,
                    operationId = operationId,
                    expectedArtifactLeaseId = acquiredLeaseId,
                    admissionTicket = admissionTicket
                )
                return true
            }
            if (existingAudioAction == PreExistingDownloadedAudioAction.DIRECT_SETTLE) {
                val optimisticSong = downloadExistingAudio.repairDownloadedCoverIfMissing(
                    context = appContext,
                    song = song,
                    downloadedSong = downloadOptimisticCatalogEntry.buildOptimisticDownloadedSongImpl(
                        song = song,
                        storedAudio = existingAudio
                    )
                )
                if (!catalogArtifacts.markDownloadArtifactFinalized(
                        context = appContext,
                        song = song,
                        storedAudio = existingAudio,
                        leaseId = acquiredLeaseId
                    )
                ) {
                    NPLogger.w(
                        TAG,
                        "已有音频命中但 artifact 未完成收尾，保留 operation 等待重试: " +
                            "song=${song.name}, operationId=$operationId"
                    )
                    return true
                }
                downloadRuntime.publishOptimisticDownloadedSongs(
                    appContext,
                    listOf(optimisticSong)
                )
                acquiredLeaseId?.let { leaseId ->
                    executionState.releaseArtifactLease(songKey, leaseId)
                }
                val durableSettled = settleAlreadyDownloadedOperation(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedAttemptId = attemptId,
                    reason = "EXISTING_AUDIO_DIRECT_SETTLE"
                )
                if (operationId != null && !durableSettled) {
                    NPLogger.w(
                        TAG,
                            "已有音频命中但 operation 尚未完成 CAS，保留任务等待重试: " +
                                "song=${song.name}, operationId=$operationId"
                    )
                    return true
                }
                taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
                batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
                    appContext,
                    setOf(songKey),
                    requestGeneration
                )
                catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = false)
                NPLogger.d(
                    TAG,
                    "单曲下载命中已存在音频并直接完成: song=${song.name}, songKey=$songKey, file=${existingAudio.name}"
                )
                return true
            }
        }
        return false
    }

    internal suspend fun admitConfirmedTransfer(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?,
        deferForNetworkPolicy: Boolean
    ): Boolean {
        val acquiredLeaseId = prepared.acquiredLeaseId
        val attemptId = prepared.attemptId
        if (
            downloadNetworkPolicy.deferQueuedDownloadStartForNetworkPolicyIfNeeded(
                context = appContext,
                songs = listOf(song),
                attemptIdsBySongKey = mapOf(songKey to attemptId),
                requestGeneration = requestGeneration,
                reason = "single_start",
                deferForNetworkPolicy = deferForNetworkPolicy
            ).isNotEmpty()
        ) {
            return false
        }

        if (
            operationId != null &&
                !DownloadExecutionRoomStore.isExecutionOwned(
                    context = appContext,
                    operationId = operationId,
                    stableKey = songKey
                )
        ) {
            acquiredLeaseId?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedLeaseId = leaseId
                )
            }
            taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
            return false
        }

        if (downloadCancellation.isCancelled(songKey)) {
            throw CancellationException("Download cancelled before start")
        }
        if (audioOperations.isNetworkPolicyPaused(songKey)) {
            downloadTaskPresentationUpdates.updateTaskStatusImpl(
                songKey,
                DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = attemptId
            )
            return false
        }

        val transferAdmitted = downloadTransferAdmission.admitDownloadTransferStart(
            context = appContext,
            song = song,
            attemptId = attemptId,
            requestGeneration = requestGeneration,
            operationId = operationId,
            admissionTicket = admissionTicket
        )
        if (!transferAdmitted) {
            acquiredLeaseId?.let { leaseId ->
                if (operationId != null) {
                    catalogArtifacts.releaseDownloadArtifactAfterExecutionOwnershipLoss(
                        context = appContext,
                        song = song,
                        operationId = operationId,
                        expectedLeaseId = leaseId
                    )
                } else {
                    catalogArtifacts.releaseDownloadArtifactClaim(
                        context = appContext,
                        song = song,
                        expectedLeaseId = leaseId
                    )
                }
            }
            taskStore.removeDownloadTask(songKey, expectedAttemptId = attemptId)
            NPLogger.d(
                TAG,
                "清空或新请求已使音频传输启动过期: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "admissionTicket=$admissionTicket, " +
                    "currentTicket=${downloadAdmissionGate.openTicketOrNull()}, " +
                    "generation=$requestGeneration"
            )
            return false
        }
        return true
    }
}
