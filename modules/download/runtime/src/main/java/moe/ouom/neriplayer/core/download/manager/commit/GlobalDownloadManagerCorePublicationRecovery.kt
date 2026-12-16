package moe.ouom.neriplayer.core.download.manager.commit

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadCoreAudioLookup
import android.content.Context
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.CoreRecoveryAudioCandidate
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.state.isPostCoreDownloadOperationState
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.resolvePostCoreEnrichmentTaskStatus
import moe.ouom.neriplayer.core.download.policy.shouldSchedulePostCoreEnrichmentRetry
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException

internal fun isDurableCoreOperationState(state: String?): Boolean {
    return state == "CORE_COMMITTED" ||
        state == "ASSETS_ENRICHING" ||
        state == "FINALIZED" ||
        state == "DEGRADED_COMPLETE" ||
        state == METADATA_ACTION_REQUIRED_OPERATION_STATE ||
        state == "COMPLETED"
}

internal suspend fun ensureCoreRecoveryOperation(
    context: Context,
    song: SongItem,
    operationId: String?,
    artifactLeaseId: String?,
    expectedAttemptId: Long?
): String {
    val preferredOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
    if (
        preferredOperationId != null &&
            DownloadExecutionRoomStore.state(context, preferredOperationId) != null
    ) {
        return preferredOperationId
    }
    val stableKey = song.stableKey()
    val recoveryOperationId = preferredOperationId
        ?: ("core-recovery-" + UUID.nameUUIDFromBytes(
            stableKey.toByteArray(Charsets.UTF_8)
        ))
    val request = DownloadExecutionRequest(
        operationId = recoveryOperationId,
        song = song,
        preserveStaging = false,
        requiresWifiNetwork = false,
        attemptId = expectedAttemptId,
        artifactLeaseId = artifactLeaseId ?: UUID.randomUUID().toString(),
        userInitiated = false
    )
    runCatching {
        DownloadExecutionRoomStore.upsert(
            context = context,
            request = request,
            state = "CORE_COMMITTED"
        )
    }.onFailure { error ->
        NPLogger.w(
            TAG,
            "补写 core 恢复 operation 失败，仍保留稳定恢复 ID: " +
                "song=${song.name}, operationId=$recoveryOperationId, " +
                "error=${error.message}",
            error
        )
    }
    return recoveryOperationId
}

private data class CoreEnrichmentRetry(val coreCommitted: Boolean, val errorCode: String)

internal class DownloadCorePublicationRecovery(
    private val admission: DownloadAdmission,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val batchRequests: DownloadBatchRequests,
    private val corePublicationCoordinator: DownloadCorePublicationCoordinator,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val coreAudioLookup: DownloadCoreAudioLookup,
    private val taskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun recoverCorePublicationAfterExecutionCancellation(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedAttemptId: Long?,
        requestGeneration: Long,
        admissionTicket: Long?,
        artifactLeaseId: String?
    ): Boolean {
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: return false
        val appContext = context.applicationContext
        return withContext(NonCancellable) {
            val operationState = runCatching {
                DownloadExecutionRoomStore.state(appContext, normalizedOperationId)
            }.logFallback(TAG) { "读取下载状态失败，按未知处理: operationId=$normalizedOperationId" }.getOrNull()
            val normalizedOperationState = operationState
                ?.trim()
                ?.uppercase(Locale.ROOT)
            val knownCoreCommitted = audioOperations.isCoreCommitted(
                normalizedOperationId
            ) || isPostCoreDownloadOperationState(normalizedOperationState)
            if (!requestGenerationTracker.isCurrent(song.stableKey(), requestGeneration)) {
                return@withContext false
            }
            val userStopped = runCatching {
                DownloadExecutionRoomStore.isStopped(appContext, normalizedOperationId)
            }.logFallback(TAG) { "读取停止标记失败，按已停止处理: operationId=$normalizedOperationId" }.getOrDefault(true)
            val userCancelled = downloadCancellation.isCancelled(song.stableKey()) || runCatching {
                DownloadExecutionRoomStore.isUserCancellationRequested(
                    appContext,
                    normalizedOperationId
                )
            }.logFallback(TAG) { "读取取消标记失败，按已取消处理: operationId=$normalizedOperationId" }.getOrDefault(true)
            if (
                userStopped ||
                    userCancelled ||
                    isDownloadClearFenceActive(
                        context = appContext,
                        stableKey = song.stableKey(),
                        operationId = normalizedOperationId
                    ) ||
                    admissionTicket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(
                        context = appContext,
                        admissionTicket = admissionTicket,
                        stableKey = song.stableKey(),
                        operationId = normalizedOperationId
                    )
            ) {
                return@withContext false
            }
            val recoveryCandidate = coreAudioLookup.resolveCoreRecoveryAudioCandidate(
                context = appContext,
                song = song,
                operationId = normalizedOperationId,
                allowFormalAudio = knownCoreCommitted
            )
            val coreCommitted = knownCoreCommitted ||
                recoveryCandidate != null
            if (!coreCommitted) {
                return@withContext false
            }

            if (normalizedOperationState == "COMMITTING") {
                // 宿主停止可能抢在 markCoreCommitted 之前发生。持久化 seed
                // 已经证明 core 完整时，先修复 operation 状态再交给发布恢复
                runCatching {
                    DownloadExecutionRoomStore.markCoreCommitted(
                        context = appContext,
                        operationId = normalizedOperationId
                    )
                }.onFailure { error ->
                    NPLogger.w(
                        TAG,
                        "提交后取消修复 operation core 状态失败，保留恢复凭据: " +
                            "song=${song.name}, operationId=$normalizedOperationId, " +
                            "error=${error.message}",
                        error
                    )
                }
            }
            audioCancellation.markCoreCommittedOperation(normalizedOperationId)
            val storedAudio = recoveryCandidate?.audio
            val recoveryMetadata = recoverPendingCoreMetadata(appContext, song, storedAudio, normalizedOperationId, recoveryCandidate?.metadata)
            val publishedAudio = promoteRecoveredCoreAudio(appContext, song, storedAudio, normalizedOperationId)
            settleCancelledCorePublication(appContext, song, publishedAudio, recoveryMetadata, normalizedOperationId, expectedAttemptId, artifactLeaseId, admissionTicket, operationState)
            true
        }
    }

    private suspend fun recoverPendingCoreMetadata(
        appContext: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        normalizedOperationId: String,
        initialMetadata: DownloadedAudioMetadata?
    ): DownloadedAudioMetadata? {
        var recoveryMetadata = initialMetadata
        if (storedAudio?.isPendingAudioWrite == true && recoveryMetadata == null) {
            // 极旧版本可能只留下 pending 音频而没有 seed metadata。已知
            // operation 越过 core 边界时补写最小 core 凭据，避免永久孤儿
            val metadataWritten = try {
                downloadedAudioMetadataStore.persist(
                    context = appContext,
                    audio = storedAudio,
                    song = song,
                    downloadFinalized = false,
                    resolveExistingSidecars = false,
                    artifactStateOverride = ManagedDownloadArtifactState.CORE_COMMITTED.name,
                    operationId = normalizedOperationId
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "提交后取消补写 core metadata 失败，保留 pending 凭据: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "error=${error.message}",
                    error
                )
                false
            }
            if (metadataWritten) {
                recoveryMetadata = runCatching {
                    downloadedAudioMetadataStore.read(appContext, storedAudio)
                }.logFallback(TAG) { "读取 pending 音频元数据失败: file=${storedAudio.name}" }.getOrNull()
            }
        }
        return recoveryMetadata
    }

    private suspend fun promoteRecoveredCoreAudio(
        appContext: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        normalizedOperationId: String
    ): StoredEntry? {
        return if (storedAudio?.isPendingAudioWrite == true) {
            // 宿主取消只结束执行窗口，core 已经完整校验时要在同一窗口尽快离开
            // pending。目录租约失败才交给持久恢复，不能让 sidecar 成为唯一出口
            val publicationLease = runCatching {
                ManagedDownloadDirectoryMutationFence.acquireCommitLeaseOrNull(
                    context = appContext,
                    operationId = normalizedOperationId
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "宿主取消后的 core 提升暂时无法取得目录租约: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "error=${error.message}",
                    error
                )
            }.getOrNull()
            if (publicationLease == null) {
                storedAudio
            } else {
                try {
                    corePublicationCoordinator.promoteBeforePublication(
                        context = appContext,
                        song = song,
                        audio = storedAudio
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    NPLogger.w(
                        TAG,
                        "宿主取消后的 core 提升失败，转入持久恢复: " +
                            "song=${song.name}, operationId=$normalizedOperationId, " +
                            "error=${error.message}",
                        error
                    )
                    storedAudio
                } finally {
                    publicationLease.close()
                }
            }
        } else {
            storedAudio
        }
    }

    private suspend fun settleCancelledCorePublication(
        appContext: Context,
        song: SongItem,
        publishedAudio: StoredEntry?,
        recoveryMetadata: DownloadedAudioMetadata?,
        normalizedOperationId: String,
        expectedAttemptId: Long?,
        artifactLeaseId: String?,
        admissionTicket: Long?,
        operationState: String?
    ) {
        if (publishedAudio?.isPendingAudioWrite == true) {
            val existingMetadata = recoveryMetadata
                ?: runCatching {
                    downloadedAudioMetadataStore.read(appContext, publishedAudio)
                }.logFallback(TAG) { "读取已发布音频元数据失败: file=${publishedAudio.name}" }.getOrNull()
            runCatching {
                deferPendingCorePublication(
                    context = appContext,
                    song = song,
                    audio = publishedAudio,
                    existingMetadata = existingMetadata,
                    artifactLeaseId = artifactLeaseId,
                    expectedAttemptId = expectedAttemptId,
                    operationId = normalizedOperationId,
                    admissionTicket = admissionTicket,
                    reason = "CORE_PUBLICATION_HOST_CANCELLED"
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "提交后取消的 pending core 恢复入口写入失败，保留启动扫描: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "error=${error.message}",
                    error
                )
            }
        }
        // 即使当前 Provider 暂时无法读取，也要让统一扫描在本进程继续接管
        admission.scheduleStartupArtifactRecovery(appContext)
        val taskStatus = if (publishedAudio != null && !publishedAudio.isPendingAudioWrite) {
            DownloadStatus.DOWNLOADING
        } else {
            DownloadStatus.WAITING_NETWORK
        }
        taskPresentationUpdates.updateTaskStatusImpl(
            songKey = song.stableKey(),
            status = taskStatus,
            expectedAttemptId = expectedAttemptId,
            settleBatchPresentation = false
        )
        if (taskStatus == DownloadStatus.DOWNLOADING) {
            taskPresentationUpdates.publishDownloadStage(
                song = song,
                stage = DownloadStage.WAITING_RETRY,
                operationId = normalizedOperationId,
                attemptId = expectedAttemptId,
                bytesRead = publishedAudio?.sizeBytes ?: 0L,
                totalBytes = publishedAudio?.sizeBytes ?: 0L
            )
        }
        NPLogger.d(
            TAG,
            "宿主取消发生在 core 提交之后，已转入正式发布恢复: " +
                "song=${song.name}, operationId=$normalizedOperationId, " +
                "state=$operationState, pending=${publishedAudio?.isPendingAudioWrite}"
        )
    }

    internal suspend fun deferPendingCorePublication(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        operationId: String?,
        admissionTicket: Long?,
        reason: String
    ) {
        withContext(NonCancellable) {
            val appContext = context.applicationContext
            val songCancelled = downloadCancellation.isCancelled(song.stableKey())
            if (
                isDownloadClearFenceActive(
                    context = appContext,
                    stableKey = song.stableKey(),
                    operationId = operationId
                ) ||
                    songCancelled ||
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
                    "pending core 发布被清空代次阻止，保留原始凭据: " +
                        "song=${song.name}, file=${audio.name}, operationId=$operationId"
                )
                return@withContext
            }

            val recoveryOperationId = runCatching {
                ensureCoreRecoveryOperation(
                    context = appContext,
                    song = song,
                    operationId = operationId ?: existingMetadata?.operationId,
                    artifactLeaseId = artifactLeaseId,
                    expectedAttemptId = expectedAttemptId
                )
            }.getOrElse { error ->
                NPLogger.w(
                    TAG,
                    "pending core 发布无法建立恢复 operation，保留凭据: " +
                        "song=${song.name}, file=${audio.name}, " +
                        "error=${error.message}",
                    error
                )
                null
            }
            val currentState = recoveryOperationId?.let { id ->
                runCatching {
                    DownloadExecutionRoomStore.state(appContext, id)
                }.logFallback(TAG) { "读取下载状态失败，按未知处理: operationId=$id" }.getOrNull()
            }
            val cancellationState = currentState == "CANCEL_REQUESTED" ||
                currentState == "CANCELLED" ||
                currentState == "STOPPED"
            val statePersisted = if (
                recoveryOperationId != null && !cancellationState
            ) {
                runCatching {
                    if (currentState == "COMPLETED" || currentState == "FINALIZED") {
                        // 只为已确认的 pending 音频打开旧终态，普通状态转移仍保持单向
                        DownloadExecutionRoomStore.reopenCorePublicationRecovery(
                            context = appContext,
                            operationId = recoveryOperationId,
                            stableKey = song.stableKey(),
                            errorCode = reason
                        )
                    } else {
                        DownloadExecutionRoomStore.updateState(
                            context = appContext,
                            operationId = recoveryOperationId,
                            state = "DEGRADED_COMPLETE",
                            errorCode = reason
                        )
                    }
                }.getOrElse { error ->
                    NPLogger.w(
                        TAG,
                        "pending core 发布恢复状态写入失败，保留下次扫描: " +
                            "song=${song.name}, operationId=$recoveryOperationId, " +
                            "error=${error.message}",
                        error
                    )
                    false
                }
            } else {
                false
            }
            val canSchedulePersistentRetry = statePersisted ||
                currentState == "DEGRADED_COMPLETE"
            recordPendingCoreArtifact(appContext, song, audio, artifactLeaseId, recoveryOperationId, cancellationState, expectedAttemptId)
            if (canSchedulePersistentRetry) {
                schedulePostCoreEnrichmentRetry(
                    context = appContext,
                    song = song,
                    operationId = recoveryOperationId!!,
                    expectedAttemptId = expectedAttemptId,
                    reason = reason,
                    admissionTicket = admissionTicket,
                    allowInFlightState = true
                )
            }
            // 即使旧 operation 已经进入终态，也要让下一次有界扫描重新确认物理文件
            // 不能依赖一个可能已经被旧版本错误结算的 Room 状态
            admission.scheduleStartupArtifactRecovery(appContext)
            NPLogger.w(
                TAG,
                "pending core 发布未确认，跳过完成态和资产增强: " +
                    "song=${song.name}, file=${audio.name}, " +
                    "operationId=$recoveryOperationId, state=$currentState"
            )
        }
    }

    private suspend fun recordPendingCoreArtifact(
        appContext: Context,
        song: SongItem,
        audio: StoredEntry,
        artifactLeaseId: String?,
        recoveryOperationId: String?,
        cancellationState: Boolean,
        expectedAttemptId: Long?
    ) {
        if (recoveryOperationId != null && !cancellationState) {
            val pendingArtifactCommitResult = runCatching {
                // artifact 记录可以暂存 pending 引用，但不能把它误写成最终完成。
                // 这样下一次 claim 会走“已有 core，优先收尾”分支，不会清掉可恢复音频
                managedDownloadArtifactCoordinator.markCoreCommitted(
                    context = appContext,
                    song = song,
                    storedAudio = audio,
                    expectedLeaseId = artifactLeaseId
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "pending core artifact 凭据写入失败，仍保留 metadata 恢复入口: " +
                        "song=${song.name}, operationId=$recoveryOperationId, " +
                        "error=${error.message}",
                    error
                )
            }.getOrNull()
            val pendingArtifactCommitted = pendingArtifactCommitResult?.isApplied == true
            if (!pendingArtifactCommitted) {
                NPLogger.w(
                    TAG,
                    "pending core artifact 未确认，下一轮仍需优先保护 staging: " +
                        "song=${song.name}, operationId=$recoveryOperationId, " +
                        "result=$pendingArtifactCommitResult"
                )
            }
            runCatching {
                // 即使 artifact provider 暂时不可写，也要让重试请求保留 pending
                // staging，不能在下一次执行前被 fresh-start 清理掉
                DownloadExecutionRoomStore.markStagingPrepared(
                    context = appContext,
                    operationId = recoveryOperationId,
                    stableKey = song.stableKey()
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "pending core staging 保留标记写入失败: " +
                        "song=${song.name}, operationId=$recoveryOperationId, " +
                        "error=${error.message}",
                    error
                )
            }
            audioCancellation.markCoreCommittedOperation(recoveryOperationId)
            taskPresentationUpdates.updateTaskStatusImpl(
                songKey = song.stableKey(),
                status = DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = expectedAttemptId,
                settleBatchPresentation = false
            )
            taskPresentationUpdates.publishDownloadStage(
                song = song,
                stage = DownloadStage.WAITING_RETRY,
                operationId = recoveryOperationId,
                attemptId = expectedAttemptId,
                bytesRead = audio.sizeBytes,
                totalBytes = audio.sizeBytes
            )
        }
    }

    internal suspend fun settlePostCoreEnrichmentFailure(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedAttemptId: Long?,
        errorCode: String,
        error: Throwable? = null,
        scheduleRetry: Boolean = true,
        admissionTicket: Long? = null,
        coreAudioCommitted: Boolean = true
    ) {
        val appContext = context.applicationContext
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
                "增强失败收尾票据已失效，跳过状态写回: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val operationState = normalizedOperationId?.let { id ->
            runCatching {
                DownloadExecutionRoomStore.state(appContext, id)
            }.getOrElse { stateError ->
                NPLogger.w(
                    TAG,
                    "读取收尾失败 operation 状态失败，保留持久凭据: " +
                        "song=${song.name}, operationId=$id, " +
                        "error=${stateError.message}",
                    stateError
                )
                null
            }
        }
        val cancellationState = operationState == "CANCEL_REQUESTED" ||
            operationState == "CANCELLED" ||
            operationState == "STOPPED"
        if (cancellationState) {
            NPLogger.d(
                TAG,
                "收尾失败发生在取消或停止之后，跳过完成状态覆盖: " +
                    "song=${song.name}, operationId=$normalizedOperationId, " +
                    "state=$operationState"
            )
            return
        }
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = appContext,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = normalizedOperationId
                )
        ) {
            NPLogger.d(
                TAG,
                "增强失败收尾状态写回前票据已失效，跳过任务更新: " +
                    "song=${song.name}, operationId=$normalizedOperationId"
            )
            return
        }

        val (committedCore, retryErrorCode) = recordServerEnrichmentRetry(
            appContext, song, normalizedOperationId, expectedAttemptId, errorCode, error,
            coreAudioCommitted, operationState
        ) ?: return
        val taskStatus = resolvePostCoreEnrichmentTaskStatus(coreAudioCommitted = committedCore)
        taskPresentationUpdates.updateTaskStatusImpl(
            songKey = song.stableKey(),
            status = taskStatus,
            expectedAttemptId = expectedAttemptId,
            settleBatchPresentation = false,
            operationId = normalizedOperationId
        )
        if (taskStatus == DownloadStatus.QUEUED) {
            taskPresentationUpdates.publishDownloadStage(
                song = song,
                stage = DownloadStage.WAITING_RETRY,
                operationId = normalizedOperationId,
                attemptId = expectedAttemptId
            )
        } else if (taskStatus == DownloadStatus.COMPLETED) {
            batchRequests.scheduleCompletedTaskRemoval(
                context = appContext,
                songKey = song.stableKey(),
                expectedAttemptId = expectedAttemptId,
                admissionTicket = admissionTicket
            )
        }
        NPLogger.w(
            TAG,
            "core 音频未通过最终收尾，保留有界恢复任务: " +
                "song=${song.name}, operationId=$normalizedOperationId, " +
                "status=$taskStatus, errorCode=$retryErrorCode, " +
                "error=${error?.javaClass?.simpleName}: ${error?.message}",
            error
        )

        if (!scheduleRetry || normalizedOperationId == null) {
            return
        }
        schedulePostCoreEnrichmentRetry(
            context = appContext,
            song = song,
            operationId = normalizedOperationId,
            expectedAttemptId = expectedAttemptId,
            reason = retryErrorCode,
            admissionTicket = admissionTicket
        )
    }

    private suspend fun recordServerEnrichmentRetry(
        appContext: Context,
        song: SongItem,
        normalizedOperationId: String?,
        expectedAttemptId: Long?,
        errorCode: String,
        error: Throwable?,
        coreAudioCommitted: Boolean,
        operationState: String?
    ): CoreEnrichmentRetry? {
        // artifact 收尾可能被旧协程重复触发。只要 operation 已越过 core
        // 提交边界，就不能让迟到的“artifact 未确认”把可恢复任务改成失败。
        val coreCommitAlreadyRecorded = !coreAudioCommitted &&
            isDurableCoreOperationState(operationState)
        if (coreCommitAlreadyRecorded) {
            NPLogger.d(
                TAG,
                "忽略迟到的 core artifact 失败降级，保留已提交恢复态: " +
                    "song=${song.name}, operationId=$normalizedOperationId, " +
                    "state=$operationState, errorCode=$errorCode"
            )
        }
        val serverRetryAfterMs = error?.let { SubsonicException.find(it) }
            ?.takeIf { it.retryable }?.retryAfterMs?.takeIf { it > 0L }
            ?.takeIf { coreAudioCommitted || coreCommitAlreadyRecorded }
        val retryErrorCode = if (serverRetryAfterMs != null) "DOWNLOAD_SERVER_RETRY_AFTER" else errorCode
        if (serverRetryAfterMs != null && normalizedOperationId != null) {
            val nowMs = System.currentTimeMillis()
            val delayMs = serverRetryAfterMs.coerceAtMost(java.util.concurrent.TimeUnit.DAYS.toMillis(1L))
            val deadline = if (nowMs > Long.MAX_VALUE - delayMs) Long.MAX_VALUE else nowMs + delayMs
            val recorded = runCatching {
                DownloadExecutionRoomStore.recordPostCoreRetryFailure(
                    context = appContext,
                    operationId = normalizedOperationId,
                    stableKey = song.stableKey(),
                    expectedAttemptId = expectedAttemptId,
                    errorCode = retryErrorCode,
                    nowMs = nowMs,
                    retryNotBeforeMs = deadline
                )
            }.onFailure { persistError ->
                NPLogger.w(TAG, "服务器收尾重试期限写入失败，保留核心音频: operationId=$normalizedOperationId", persistError)
            }.getOrNull()
            if (recorded == null) return null
        }
        return CoreEnrichmentRetry(coreAudioCommitted || coreCommitAlreadyRecorded, retryErrorCode)
    }

    internal suspend fun schedulePostCoreEnrichmentRetry(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedAttemptId: Long?,
        reason: String,
        admissionTicket: Long? = null,
        allowInFlightState: Boolean = false
    ) {
        val appContext = context.applicationContext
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
                "增强重试票据已失效，跳过宿主调度: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        val request = runCatching {
            DownloadExecutionRoomStore.read(appContext, operationId)
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "读取收尾重试请求失败，保留 DEGRADED_COMPLETE 等待下次恢复: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
            return
        }?.takeIf { candidate -> candidate.song.stableKey() == song.stableKey() }
        if (request == null) {
            NPLogger.w(
                TAG,
                "收尾重试请求缺失或歌曲不匹配，保留持久音频: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        if (
            expectedAttemptId != null &&
                request.attemptId != null &&
                request.attemptId != expectedAttemptId
        ) {
            NPLogger.d(
                TAG,
                "跳过过期收尾重试请求: song=${song.name}, operationId=$operationId, " +
                    "expectedAttempt=$expectedAttemptId, persistedAttempt=${request.attemptId}"
            )
            return
        }
        val operationState = runCatching {
            DownloadExecutionRoomStore.state(appContext, operationId)
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "读取收尾重试状态失败，保留下次启动恢复: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
            return
        }
        val userStopped = runCatching {
            DownloadExecutionRoomStore.isStopped(appContext, operationId)
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "读取收尾重试停止标记失败，暂不自动重试: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
            true
        }
        // 不再为每次失败额外扫描 SAF，明确不支持的容器格式由调用方停止重试
        // 其余失败均可安全交给持久化收尾宿主复查
        val metadataActionRequired = false
        if (!shouldSchedulePostCoreEnrichmentRetry(
                coreAudioCommitted = true,
                operationState = operationState,
                metadataActionRequired = metadataActionRequired,
                userStopped = userStopped,
                allowInFlightState = allowInFlightState,
                songCancelled = downloadCancellation.isCancelled(song.stableKey())
            )
        ) {
            NPLogger.d(
                TAG,
                "收尾重试暂不调度，保留持久状态: song=${song.name}, " +
                    "operationId=$operationId, state=$operationState, " +
                    "metadataActionRequired=$metadataActionRequired, " +
                    "userStopped=$userStopped"
            )
            return
        }
        scheduleAdmittedCoreRetry(appContext, song, operationId, admissionTicket, reason)
    }

    private suspend fun scheduleAdmittedCoreRetry(
        appContext: Context,
        song: SongItem,
        operationId: String,
        admissionTicket: Long?,
        reason: String
    ) {
        val scheduled = PersistentDownloadClearFenceStore.withSchedulingPermit(
            context = appContext,
            onFenceActive = { false },
            stableKey = song.stableKey(),
            operationId = operationId
        ) {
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
                    "增强重试调度许可内票据已失效，跳过宿主调度: " +
                        "song=${song.name}, operationId=$operationId"
                )
                false
            } else {
                PostCoreDownloadRecoveryWorker.schedule(appContext)
            }
        }
        if (scheduled == true) {
            NPLogger.d(
                TAG,
                "已交给唯一持久 Worker 分批重试 core 音频增强资产: " +
                    "song=${song.name}, operationId=$operationId, reason=$reason"
            )
        } else {
            NPLogger.w(
                TAG,
                "core 音频增强资产共享 Worker 调度失败，保留下次恢复: " +
                    "song=${song.name}, operationId=$operationId, reason=$reason"
            )
        }
    }
}
