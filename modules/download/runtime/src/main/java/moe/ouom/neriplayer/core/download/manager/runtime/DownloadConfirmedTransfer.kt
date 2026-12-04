package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ActiveProgressCheckpointBinding
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.PreparedConfirmedDownload
import moe.ouom.neriplayer.core.download.ReleasableSongExecutionLockScope
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.host.DownloadTransferAdmissionDeferredException
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressController
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceDeferredException
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.core.player.download.source.RetryableDownloadFailureException
import moe.ouom.neriplayer.core.player.download.transfer.DownloadIntegrityException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.stableKey

private data class ConfirmedTransferAudio(val audio: StoredEntry?)

internal class DownloadConfirmedTransfer(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val finalization: DownloadFinalization,
    private val progressCheckpoints: DownloadProgressCheckpointState,
    private val progressController: DownloadProgressController,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val audioProgress: AudioDownloadProgressStore,
    private val audioSongExecution: AudioDownloadSongExecution,
    private val downloadOperationPreparation: DownloadOperationPreparation,
    private val downloadOperationSettlement: DownloadOperationSettlement,
    private val downloadTransferPreparation: DownloadTransferPreparation
) {
    internal suspend fun startDownloadConfirmed(
        context: Context,
        song: SongItem,
        cleanupBeforeStart: Boolean,
        requestGeneration: Long,
        deferForNetworkPolicy: Boolean,
        preparedAttemptId: Long? = null,
        operationId: String? = null,
        artifactLeaseOwnerId: String? = null,
        downloadAudioQuality: DownloadAudioQualitySelection? = null,
        admissionTicket: Long? = null
    ) {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        if (
            operationId != null &&
                !DownloadExecutionRoomStore.isExecutionOwned(appContext, operationId, songKey)
        ) {
            return
        }
        if (
            admissionTicket != null &&
                downloadAdmissionGate.openTicketOrNull() != admissionTicket
        ) {
            NPLogger.d(
                TAG,
                "忽略已被清空代次取代的单曲下载启动: " +
                    "song=${song.name}, admissionTicket=$admissionTicket"
            )
            return
        }
        if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
            NPLogger.d(TAG, "忽略过期单曲下载启动: song=${song.name}, generation=$requestGeneration")
            return
        }
        val effectiveAdmissionTicket = admissionTicket
            ?: admission.openDownloadAdmissionTicketOrNull(appContext)
            ?: return
        val prepared = downloadOperationPreparation.prepareConfirmedDownload(
            context = appContext,
            song = song,
            requestGeneration = requestGeneration,
            preparedAttemptId = preparedAttemptId,
            operationId = operationId,
            artifactLeaseOwnerId = artifactLeaseOwnerId,
            admissionTicket = effectiveAdmissionTicket
        ) ?: return
        executePreparedConfirmedDownload(
            appContext, song, songKey, operationId, requestGeneration, prepared,
            admissionTicket, cleanupBeforeStart, deferForNetworkPolicy, downloadAudioQuality
        )
    }

    private suspend fun executePreparedConfirmedDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?,
        cleanupBeforeStart: Boolean,
        deferForNetworkPolicy: Boolean,
        downloadAudioQuality: DownloadAudioQualitySelection?
    ) {
        val acquiredLeaseId = prepared.acquiredLeaseId
        val attemptId = prepared.attemptId
        try {
            downloadRuntime.withSongExecutionLock(songKey, releasable = true) {
                val forceFreshTransfer = downloadTransferPreparation.settleBeforeConfirmedTransfer(
                    appContext, song, songKey, operationId, requestGeneration,
                    prepared, admissionTicket, cleanupBeforeStart, this
                ) ?: return@withSongExecutionLock
                if (!downloadTransferPreparation.admitConfirmedTransfer(
                        appContext, song, songKey, operationId, requestGeneration,
                        prepared, admissionTicket, deferForNetworkPolicy
                    )
                ) return@withSongExecutionLock
                executeConfirmedTransfer(
                    appContext, song, songKey, operationId, requestGeneration,
                    prepared, admissionTicket, downloadAudioQuality, forceFreshTransfer, this
                )
            }
        } catch (error: DownloadStorageMutationDeferredException) {
            downloadOperationSettlement.settleDownloadWaitingForDirectoryMutation(appContext, song, songKey, operationId, acquiredLeaseId, attemptId)
        } catch (error: DownloadTransferAdmissionDeferredException) {
            downloadOperationSettlement.settleDownloadWaitingForHostAdmission(appContext, song, songKey, operationId, acquiredLeaseId, attemptId, error)
        } catch (error: DownloadStorageSpaceDeferredException) {
            return downloadOperationSettlement.settleDownloadWaitingForStorageSpace(appContext, song, songKey, acquiredLeaseId, attemptId, error)
        } catch (_: CancellationException) {
            return downloadOperationSettlement.settleCancelledConfirmedDownload(
                appContext, song, songKey, operationId, requestGeneration, admissionTicket, acquiredLeaseId, attemptId
            )
        } catch (error: RetryableDownloadFailureException) {
            if (downloadOperationSettlement.settleStaleConfirmedDownloadFailure(appContext, song, songKey, requestGeneration, acquiredLeaseId)) return
            withContext(NonCancellable) {
                downloadOperationSettlement.deferRetryableDownloadFailure(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedAttemptId = attemptId,
                    expectedLeaseId = acquiredLeaseId,
                    error = error,
                    requestGeneration = requestGeneration
                )
            }
        } catch (error: DownloadSourceUnavailableException) {
            if (downloadOperationSettlement.settleStaleConfirmedDownloadFailure(appContext, song, songKey, requestGeneration, acquiredLeaseId)) return
            downloadOperationSettlement.settleConfirmedDownloadSourceUnavailable(
                appContext, song, operationId, requestGeneration, acquiredLeaseId, attemptId, error
            )
        } catch (error: Exception) {
            if (downloadOperationSettlement.settleStaleConfirmedDownloadFailure(appContext, song, songKey, requestGeneration, acquiredLeaseId)) return
            withContext(NonCancellable) {
                downloadOperationSettlement.deferRetryableDownloadFailure(
                    context = appContext,
                    song = song,
                    operationId = operationId,
                    expectedAttemptId = attemptId,
                    expectedLeaseId = acquiredLeaseId,
                    error = RetryableDownloadFailureException(
                        message = error.message ?: "download failed",
                        networkUnavailable = false,
                        cause = error,
                        errorCode = (error as? DownloadIntegrityException)?.errorCode ?: "DOWNLOAD_FAILED"
                    ),
                    requestGeneration = requestGeneration
                )
            }
        } finally {
            downloadOperationSettlement.settleExitedConfirmedDownload(appContext, song, operationId, acquiredLeaseId)
        }
    }

    private suspend fun executeConfirmedTransfer(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?,
        downloadAudioQuality: DownloadAudioQualitySelection?,
        forceFreshTransfer: Boolean,
        lock: ReleasableSongExecutionLockScope
    ) {
        val acquiredLeaseId = prepared.acquiredLeaseId
        val attemptId = prepared.attemptId
        try {
            val progressCheckpointBinding = restoreConfirmedTransferProgress(
                appContext, song, songKey, operationId, attemptId, admissionTicket
            )
            val transferredAudio = try {
                transferConfirmedAudioIfCurrent(
                    appContext, song, songKey, operationId, requestGeneration, prepared,
                    admissionTicket, downloadAudioQuality, forceFreshTransfer, lock
                ) ?: return
            } finally {
                progressCheckpointBinding?.let { binding ->
                    withContext(NonCancellable) {
                        progressController.persistLatestProgressCheckpointNow(
                            context = appContext,
                            songKey = songKey,
                            binding = binding
                        )
                    }
                    progressCheckpoints.unbind(songKey, binding)
                    progressCheckpoints.latestProgressStore.remove(binding.operationId)
                }
            }
            if (!requestGenerationTracker.isCurrent(songKey, requestGeneration)) {
                NPLogger.d(TAG, "单曲下载完成后已过期，转入过期结果回滚: song=${song.name}, generation=$requestGeneration")
                finalization.finalizeCompletedDownload(
                    context = appContext,
                    song = song,
                    expectedAttemptId = attemptId,
                    operationId = operationId,
                    expectedArtifactLeaseId = acquiredLeaseId,
                    storedAudioHint = transferredAudio.audio,
                    admissionTicket = admissionTicket
                )
                return
            }
            finalization.finalizeCompletedDownload(
                context = appContext,
                song = song,
                expectedAttemptId = attemptId,
                operationId = operationId,
                expectedArtifactLeaseId = acquiredLeaseId,
                storedAudioHint = transferredAudio.audio,
                admissionTicket = admissionTicket
            )
        } finally {
            taskStore.endDownloadTransfer()
        }
    }

    private suspend fun restoreConfirmedTransferProgress(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        attemptId: Long,
        admissionTicket: Long?
    ): ActiveProgressCheckpointBinding? {
        batchPresentation.clearInitialBatchDownloadPresentationOnTransferStart(
            songKey = songKey,
            attemptId = attemptId,
            operationId = operationId
        )
        batchPresentation.resumeBatchDownloadPresentationOnRetry(
            songKey = songKey,
            attemptId = attemptId
        )
        val progressCheckpointBinding = operationId?.let { id ->
            ActiveProgressCheckpointBinding(
                operationId = id,
                attemptId = attemptId,
                admissionTicket = admissionTicket
            )
        }
        progressCheckpointBinding?.let { binding ->
            progressCheckpoints.bind(songKey, binding)
            audioProgress.latestProgressForSong(
                songKey = songKey,
                attemptId = binding.attemptId,
                operationId = binding.operationId
            )?.let { latestProgress ->
                progressController.updateDownloadProgress(latestProgress)
            }
            progressController.restoreTaskProgressCheckpoint(
                context = appContext,
                song = song,
                binding = binding
            )
        }
        return progressCheckpointBinding
    }

    private suspend fun transferConfirmedAudioIfCurrent(
        appContext: Context,
        song: SongItem,
        songKey: String,
        operationId: String?,
        requestGeneration: Long,
        prepared: PreparedConfirmedDownload,
        admissionTicket: Long?,
        downloadAudioQuality: DownloadAudioQualitySelection?,
        forceFreshTransfer: Boolean,
        lock: ReleasableSongExecutionLockScope
    ): ConfirmedTransferAudio? {
        val acquiredLeaseId = prepared.acquiredLeaseId
        val attemptId = prepared.attemptId
        val transferStartStillCurrent =
            !isDownloadClearFenceActive(
                appContext,
                stableKey = songKey,
                operationId = operationId
            ) &&
                (admissionTicket == null ||
                    downloadAdmissionGate.openTicketOrNull() == admissionTicket) &&
                requestGenerationTracker.isCurrent(
                    songKey,
                    requestGeneration
                ) &&
                !downloadCancellation.isCancelled(songKey) &&
                taskStore.isDownloadAttemptCurrent(songKey, attemptId) &&
                (operationId == null ||
                    DownloadExecutionRoomStore.isExecutionOwned(
                        context = appContext,
                        operationId = operationId,
                        stableKey = songKey
                    ))
        if (!transferStartStillCurrent) {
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
                "最终准入复核发现下载已过期，跳过音频传输: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "admissionTicket=$admissionTicket, " +
                    "currentTicket=${downloadAdmissionGate.openTicketOrNull()}, " +
                    "generation=$requestGeneration"
            )
            return null
        }
        return ConfirmedTransferAudio(lock.withoutSongExecutionLock {
            audioSongExecution.downloadSongOnIo(
                context = appContext,
                song = song,
                attemptId = attemptId,
                operationId = operationId,
                downloadAudioQuality = downloadAudioQuality,
                forceFreshTransfer = forceFreshTransfer
            )
        })
    }
}
