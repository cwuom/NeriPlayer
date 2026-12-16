package moe.ouom.neriplayer.core.download.manager.batch.prepare

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.*
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.PreparedBatchArtifact
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadPostCoreOperationRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import moe.ouom.neriplayer.core.download.manager.runtime.shouldSkipDownload
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.policy.PreExistingDownloadedAudioAction
import moe.ouom.neriplayer.core.download.policy.commit.isDownloadFinalizationDurablySettled
import moe.ouom.neriplayer.core.download.policy.publication.isUnfinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.resolvePreExistingDownloadedAudioAction
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal class DownloadBatchArtifactPreparation(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val finalization: DownloadFinalization,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val downloadBatchRecovery: DownloadBatchRecovery,
    private val downloadExistingAudio: DownloadExistingAudio,
    private val downloadBatchFinalizationLookup: DownloadBatchFinalizationLookup,
    private val downloadPostCoreOperationRecovery: DownloadPostCoreOperationRecovery
) {
    internal suspend fun prepareBatchDownloadSongAdmitted(
        session: BatchDownloadSession,
        song: SongItem,
        downloadLibrarySnapshot: DownloadLibrarySnapshot?
    ) {
        val songKey = song.stableKey()
        try {
            if (!admission.isDownloadAdmissionTicketCurrent(
                    context = session.context,
                    admissionTicket = session.admissionTicket,
                    stableKey = songKey,
                    operationId = session.operationIdsBySongKey[songKey]
                )
            ) {
                return
            }
            if (!requestGenerationTracker.isCurrent(songKey, session.requestGeneration)) {
                session.settledSongKeys += songKey
                session.preparedAttemptIds[songKey]?.let { attemptId ->
                    session.settledAttemptIds[songKey] = attemptId
                    batchPresentation.markBatchDownloadPresentationTerminal(
                        songKey = songKey,
                        attemptId = attemptId,
                        terminalState = BatchDownloadTerminalState.CANCELLED,
                        operationId = session.operationIdsBySongKey[songKey]
                    )
                }
                return
            }
            val preparedArtifact = downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)
            if (settleClaimedBatchArtifactIfPossible(session, song, songKey, preparedArtifact)) {
                return
            }
            val attemptId = preparedArtifact.attemptId
            if (attemptId == null) {
                preparedArtifact.acquiredLeaseId?.let { leaseId ->
                    catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
                }
                return
            }
            if (preparedArtifact.requiresFinalizationRecovery) {
                session.enqueue(song, attemptId, preparedArtifact.operationId)
                return
            }
            if (settlePreparedBatchAudioIfPresent(
                    session, song, songKey, preparedArtifact, attemptId, downloadLibrarySnapshot
                )
            ) {
                return
            }
            val operationId = session.operationIdsBySongKey[songKey]
            if (operationId == null) {
                preparedArtifact.acquiredLeaseId?.let { leaseId ->
                    catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
                }
                session.settledSongKeys += songKey
                session.settledAttemptIds[songKey] = attemptId
                batchPresentation.markBatchDownloadPresentationTerminal(
                    songKey = songKey,
                    attemptId = attemptId,
                    terminalState = BatchDownloadTerminalState.FAILED,
                    operationId = operationId
                )
                NPLogger.w(TAG, "批量下载缺少持久化 operation: song=${song.name}")
                return
            }
            session.enqueue(song, attemptId, operationId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            downloadBatchRecovery.handleBatchDownloadPreparationFailure(session, song)
            NPLogger.e(
                TAG,
                "批量下载单项准备失败: song=${song.name}, error=${error.message}",
                error
            )
        }
    }

    private suspend fun settleClaimedBatchArtifactIfPossible(
        session: BatchDownloadSession,
        song: SongItem,
        songKey: String,
        preparedArtifact: PreparedBatchArtifact
    ): Boolean {
        when (val artifactClaim = preparedArtifact.artifactClaim) {
            is ManagedDownloadArtifactClaim.AlreadyDownloaded,
            is ManagedDownloadArtifactClaim.RepairRequired -> {
                val artifact = when (artifactClaim) {
                    is ManagedDownloadArtifactClaim.AlreadyDownloaded -> artifactClaim.artifact
                    is ManagedDownloadArtifactClaim.RepairRequired -> artifactClaim.artifact
                }
                if (
                    !preparedArtifact.requiresFinalizationRecovery &&
                        artifactClaim is ManagedDownloadArtifactClaim.AlreadyDownloaded
                ) {
                    val durableSettled = settleAlreadyDownloadedOperation(
                        context = session.context,
                        song = song,
                        operationId = preparedArtifact.operationId,
                        expectedAttemptId = preparedArtifact.attemptId,
                        reason = "BATCH_ALREADY_PRESENT"
                    )
                    if (!durableSettled) {
                        val attemptId = preparedArtifact.attemptId
                        if (attemptId != null) {
                            session.enqueue(
                                song = song,
                                attemptId = attemptId,
                                operationId = preparedArtifact.operationId
                            )
                        }
                        NPLogger.w(
                            TAG,
                            "批量已下载 operation 尚未完成 CAS，保留共享泵重试: " +
                                "song=${song.name}, operationId=${preparedArtifact.operationId}"
                        )
                        return true
                    }
                    session.settledSongKeys += songKey
                    preparedArtifact.attemptId?.let { attemptId ->
                        session.settledAttemptIds[songKey] = attemptId
                        batchPresentation.markBatchDownloadPresentationTerminal(
                            songKey = songKey,
                            attemptId = attemptId,
                            terminalState = BatchDownloadTerminalState.COMPLETED,
                            operationId = preparedArtifact.operationId
                        )
                    }
                    NPLogger.d(TAG, "批量下载跳过已完成 artifact: song=${song.name}")
                    return true
                }
                if (preparedArtifact.requiresFinalizationRecovery) {
                    NPLogger.d(
                        TAG,
                        "批量下载恢复未完成资产收尾: song=${song.name}, " +
                            "artifactState=${artifact.state}, " +
                            "claim=${artifactClaim.javaClass.simpleName}"
                    )
                    if (tryFinalizePreparedBatchArtifact(session, song, preparedArtifact)) {
                        return true
                    }
                }
            }

            is ManagedDownloadArtifactClaim.InFlight -> {
                val attemptId = requireNotNull(preparedArtifact.attemptId) {
                    "in-flight artifact is missing a durable retry request"
                }
                session.enqueue(
                    song = song,
                    attemptId = attemptId,
                    operationId = preparedArtifact.operationId
                )
                NPLogger.d(
                    TAG,
                    "批量下载 artifact 已由其他 operation 持有，保留宿主重试: " +
                        "song=${song.name}, operationId=${preparedArtifact.operationId}"
                )
                return true
            }

            is ManagedDownloadArtifactClaim.Acquired,
            null -> Unit
        }
        return false
    }

    private suspend fun settlePreparedBatchAudioIfPresent(
        session: BatchDownloadSession,
        song: SongItem,
        songKey: String,
        preparedArtifact: PreparedBatchArtifact,
        attemptId: Long,
        downloadLibrarySnapshot: DownloadLibrarySnapshot?
    ): Boolean {
        if (shouldSkipDownload(session.context, song)) {
            session.skippedLocalSongs++
            preparedArtifact.acquiredLeaseId?.let { leaseId ->
                catalogArtifacts.releaseDownloadArtifactClaim(session.context, song, leaseId)
            }
            val durableSettled = settleAlreadyDownloadedOperation(
                context = session.context,
                song = song,
                operationId = preparedArtifact.operationId,
                expectedAttemptId = attemptId,
                reason = "BATCH_LOCAL_SONG_SKIPPED"
            )
            if (!durableSettled) {
                session.enqueue(song, attemptId, preparedArtifact.operationId)
                NPLogger.w(
                    TAG,
                    "批量本地歌曲 operation 尚未完成 CAS，保留共享泵重试: " +
                        "song=${song.name}, operationId=${preparedArtifact.operationId}"
                )
                return true
            }
            session.settledSongKeys += songKey
            session.settledAttemptIds[songKey] = attemptId
            batchPresentation.markBatchDownloadPresentationTerminal(
                songKey = songKey,
                attemptId = attemptId,
                terminalState = BatchDownloadTerminalState.COMPLETED,
                operationId = session.operationIdsBySongKey[songKey]
            )
            NPLogger.d(TAG, "批量下载跳过本地歌曲: song=${song.name}, songKey=$songKey")
            return true
        }
        val forceFreshTransfer = (
            preparedArtifact.artifactClaim as? ManagedDownloadArtifactClaim.Acquired
            )?.preservesExistingReference == true
        val fastCachedSong = if (forceFreshTransfer) {
            null
        } else {
            downloadExistingAudio.findFastCachedDownloadedSong(session.context, song)
        }
        if (fastCachedSong != null) {
            downloadBatchRecovery.settleFastCachedBatchDownload(
                session = session,
                song = song,
                attemptId = attemptId,
                acquiredLeaseId = preparedArtifact.acquiredLeaseId,
                downloadedSong = fastCachedSong
            )
            return true
        }
        val existingAudio = if (forceFreshTransfer) {
            null
        } else {
            downloadExistingAudio.findExistingDownloadedAudio(
                context = session.context,
                song = song,
                snapshot = downloadLibrarySnapshot,
                allowStorageLookup = false
            )
        }
        val needsFinalization = existingAudio?.let { audio ->
            isUnfinalizedDownloadedMetadata(downloadedAudioMetadataStore.read(session.context, audio))
        } == true
        when (
            resolvePreExistingDownloadedAudioAction(
                hasExistingAudio = existingAudio != null,
                needsFinalization = needsFinalization
            )
        ) {
            PreExistingDownloadedAudioAction.FINALIZE_EXISTING -> {
                session.enqueue(song, attemptId, preparedArtifact.operationId)
                return true
            }

            PreExistingDownloadedAudioAction.DIRECT_SETTLE -> {
                val audio = requireNotNull(existingAudio)
                downloadBatchRecovery.settleExistingBatchDownload(
                    session = session,
                    song = song,
                    attemptId = attemptId,
                    acquiredLeaseId = preparedArtifact.acquiredLeaseId,
                    storedAudio = audio
                )
                return true
            }

            PreExistingDownloadedAudioAction.CONTINUE_DOWNLOAD -> Unit
        }
        return false
    }

    internal suspend fun tryFinalizePreparedBatchArtifact(
        session: BatchDownloadSession,
        song: SongItem,
        preparedArtifact: PreparedBatchArtifact
    ): Boolean {
        if (!preparedArtifact.requiresFinalizationRecovery) return false
        val artifact = when (val claim = preparedArtifact.artifactClaim) {
            is ManagedDownloadArtifactClaim.AlreadyDownloaded -> claim.artifact
            is ManagedDownloadArtifactClaim.RepairRequired -> claim.artifact
            else -> return false
        }
        val attemptId = preparedArtifact.attemptId
        val storedAudio = downloadBatchFinalizationLookup.findPendingAudioForFinalization(
            context = session.context,
            song = song,
            operationId = preparedArtifact.operationId,
            preferredAudioName = artifact.audioName,
            preferredAudioReference = artifact.audioReference
        ) ?: run {
            NPLogger.w(
                TAG,
                "批量下载暂未找到 artifact 对应音频，保留 recovery operation: " +
                    "song=${song.name}, operationId=${preparedArtifact.operationId}"
            )
            return false
        }
        val expectedLeaseId = preparedArtifact.acquiredLeaseId ?: artifact.leaseId
        try {
            finalization.finalizeCompletedDownload(
                context = session.context,
                song = song,
                expectedAttemptId = attemptId,
                operationId = preparedArtifact.operationId,
                expectedArtifactLeaseId = expectedLeaseId,
                storedAudioHint = storedAudio,
                allowMissingTask = true,
                admissionTicket = session.admissionTicket
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: DownloadStorageMutationDeferredException) {
            NPLogger.d(
                TAG,
                "批量下载 artifact 收尾遇到目录迁移，保留 recovery operation: " +
                    "song=${song.name}, operationId=${preparedArtifact.operationId}"
            )
            return false
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "批量下载 artifact 收尾失败，保留 recovery operation: " +
                    "song=${song.name}, error=${error.message}",
                error
            )
            return false
        }
        return settleFinalizedBatchArtifact(session, song, preparedArtifact, attemptId, expectedLeaseId)
    }

    private suspend fun settleFinalizedBatchArtifact(
        session: BatchDownloadSession,
        song: SongItem,
        preparedArtifact: PreparedBatchArtifact,
        attemptId: Long?,
        expectedLeaseId: String?
    ): Boolean {
        val task = taskStore.findTask(song.stableKey())
        val matchingCompletedTask = task?.takeIf { currentTask ->
            currentTask.status == DownloadStatus.COMPLETED &&
                (attemptId == null || currentTask.attemptId == attemptId)
        }
        val operationState = runCatching {
            DownloadExecutionRoomStore.state(
                context = session.context,
                operationId = preparedArtifact.operationId
            )
        }.logFallback(TAG) { "批量收尾读取下载状态失败: operationId=${preparedArtifact.operationId}" }.getOrNull()
        val artifactState = runCatching {
            managedDownloadArtifactCoordinator.currentStateAnyRoot(
                context = session.context,
                song = song,
                expectedLeaseId = expectedLeaseId
            )
        }.logFallback(TAG) { "批量收尾读取成品状态失败: song=${song.name}" }.getOrNull()
        val artifactFinalized = isDownloadFinalizationDurablySettled(
            operationState = operationState,
            artifactState = artifactState?.name
        )
        if (artifactState == null && operationState == null) {
            NPLogger.w(
                TAG,
                "批量下载 artifact 收尾后读取状态失败: " +
                    "song=${song.name}, operationId=${preparedArtifact.operationId}"
            )
        }
        if (!artifactFinalized) {
            NPLogger.w(
                TAG,
                "批量下载 artifact 收尾未确认完成，保留 recovery operation: " +
                    "song=${song.name}, operationId=${preparedArtifact.operationId}, " +
                    "attemptId=$attemptId, taskStatus=${task?.status}, " +
                    "taskAttemptId=${task?.attemptId}"
            )
            return false
        }
        val songKey = song.stableKey()
        val settledTaskAttemptId = downloadPostCoreOperationRecovery.settleAndRemoveRecoveredTask(
            songKey = songKey,
            expectedAttemptId = attemptId,
            promoteStatus = true
        )
        session.settledSongKeys += songKey
        (
            settledTaskAttemptId ?:
                matchingCompletedTask?.attemptId ?:
                attemptId
            )?.let { settledAttemptId ->
            session.settledAttemptIds[songKey] = settledAttemptId
            batchPresentation.markBatchDownloadPresentationTerminal(
                songKey = songKey,
                attemptId = settledAttemptId,
                terminalState = BatchDownloadTerminalState.COMPLETED,
                operationId = preparedArtifact.operationId
            )
        }
        NPLogger.d(
            TAG,
            "批量下载 artifact 收尾完成，跳过重复宿主调度: " +
                "song=${song.name}, operationId=${preparedArtifact.operationId}"
        )
        return true
    }
}
