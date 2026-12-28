package moe.ouom.neriplayer.core.download.manager.commit

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadInvalidCoreRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.taggedByMods
import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.MetadataPostProcessingResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioTagWriter
import moe.ouom.neriplayer.core.download.metadata.findAlbumPlacement
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.download.policy.TagPostProcessingAction
import moe.ouom.neriplayer.core.download.policy.shouldFinalizeDownloadedSidecars
import moe.ouom.neriplayer.core.download.policy.shouldSchedulePostCoreEnrichmentRetry
import moe.ouom.neriplayer.core.download.policy.tagPostProcessingAction
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarStage
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.autoSettingFlow

internal const val METADATA_POST_PROCESSING_MAX_ATTEMPTS = 3

internal const val METADATA_POST_PROCESSING_RETRY_DELAY_MS = 350L

internal suspend fun isDownloadMetadataPostProcessingEnabled(context: Context): Boolean {
    val setting = AutoSettingsSchema.download.downloadMetadataPostProcessingEnabled
    return runCatching {
        context.applicationContext.autoSettingFlow(setting).first()
    }.getOrElse { error ->
        NPLogger.w(TAG, "读取元信息后处理设置失败，按默认值处理: ${error.message}", error)
        setting.defaultValue
    }
}

internal suspend fun isStandardizedLyricEmbeddingEnabled(context: Context): Boolean {
    val setting = AutoSettingsSchema.download.standardizedLyricEmbeddingEnabled
    return runCatching {
        context.applicationContext.autoSettingFlow(setting).first()
    }.getOrElse { error ->
        NPLogger.w(TAG, "读取标准化歌词嵌入设置失败，按默认值处理: ${error.message}", error)
        setting.defaultValue
    }
}

internal class DownloadEnrichment(
    private val admission: DownloadAdmission,
    private val audioSidecars: AudioDownloadSidecars,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val corePublicationCoordinator: DownloadCorePublicationCoordinator,
    private val corePublicationRecovery: DownloadCorePublicationRecovery,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val executionState: DownloadExecutionState,
    private val finalizedPublication: DownloadFinalizedPublication,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val invalidCoreRecovery: DownloadInvalidCoreRecovery
) {
    internal suspend fun enrichCoreCommittedDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        existingMetadataHint: DownloadedAudioMetadata?,
        operationId: String,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        traceToken: DownloadOperationTraceToken?,
        allowMissingTask: Boolean,
        directoryMutationLeaseOwned: Boolean,
        admissionTicket: Long?
    ) {
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(context, operationId)) return
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            NPLogger.d(
                TAG,
                "资产增强票据已失效，保留 core 凭据等待恢复: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        val directoryCommitLease = if (directoryMutationLeaseOwned) {
            null
        } else {
            ManagedDownloadDirectoryMutationFence.acquireCommitLeaseOrNull(
                context = context,
                operationId = operationId
            ) ?: throw DownloadStorageMutationDeferredException(operationId)
        }
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            directoryCommitLease?.close()
            NPLogger.d(
                TAG,
                "资产增强取目录租约后清空代次已失效，保留 core 凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        val enrichmentAudio = promoteEnrichmentAudio(
            context, song, storedAudio, operationId, admissionTicket,
            artifactLeaseId, directoryCommitLease
        ) ?: return
        var sidecarReferences = DownloadedSidecarReferences()
        try {
            recordEnrichmentStarted(context, song, operationId, artifactLeaseId)
            if (
                admissionTicket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(
                        context = context,
                        admissionTicket = admissionTicket,
                        stableKey = song.stableKey(),
                        operationId = operationId
                    )
            ) {
                return
            }
            sidecarReferences = downloadEnrichmentSidecars(context, song, enrichmentAudio, operationId, traceToken)
            if (
                admissionTicket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(
                        context = context,
                        admissionTicket = admissionTicket,
                        stableKey = song.stableKey(),
                        operationId = operationId
                    )
            ) {
                return
            }
            if (!writeFinalEnrichmentMetadata(
                    context, song, enrichmentAudio, existingMetadataHint, sidecarReferences,
                    operationId, admissionTicket, traceToken
                )) return
            publishEnrichedAudio(
                context, song, enrichmentAudio, sidecarReferences, operationId, artifactLeaseId,
                expectedAttemptId, admissionTicket, allowMissingTask
            )
        } catch (error: CancellationException) {
            recoverCancelledEnrichment(
                context, song, operationId, artifactLeaseId, expectedAttemptId, admissionTicket, error
            )
        } catch (error: Throwable) {
            recoverFailedEnrichment(
                context, song, enrichmentAudio, sidecarReferences, operationId,
                artifactLeaseId, expectedAttemptId, admissionTicket, error
            )
        } finally {
            runCatching {
                commitArtifacts.recordCreatedSidecarsForFullDelete(
                    context, song, operationId, sidecarReferences
                )
            }.onFailure { recordError ->
                NPLogger.w(TAG, "全选删除侧载引用记录失败: ${recordError.message}", recordError)
            }
            directoryCommitLease?.close()
        }
    }

    private suspend fun promoteEnrichmentAudio(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        operationId: String,
        admissionTicket: Long?,
        artifactLeaseId: String?,
        directoryCommitLease: AutoCloseable?
    ): StoredEntry? {
        // 仅收敛已经完成的发布，未完成 core 保持 pending 并继续增强
        val enrichmentAudio = try {
            val invalidReason = invalidCoreRecovery.invalidCoreAudioReason(context, song, storedAudio, operationId)
            if (invalidReason != null) {
                check(invalidCoreRecovery.requeueInvalidCoreAudio(
                    context, song, operationId, storedAudio.reference, artifactLeaseId,
                    invalidReason, directoryLeaseOwned = true
                )) { invalidReason }
                directoryCommitLease?.close()
                return null
            }
            corePublicationCoordinator.promoteBeforePublication(
                context = context,
                song = song,
                audio = storedAudio
            )
        } catch (error: Throwable) {
            // 提升本身发生在 try 主体之前，异常路径也必须释放目录租约
            directoryCommitLease?.close()
            throw error
        }
        if (
            isDownloadClearFenceActive(
                context = context,
                stableKey = song.stableKey(),
                operationId = operationId
            ) ||
                admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            // Provider 提升期间可能刚好进入清空代次，不能再对 artifact 或 sidecar 写入
            directoryCommitLease?.close()
            NPLogger.d(
                TAG,
                "资产增强提升后准入已失效，保留 core 凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }
        return enrichmentAudio
    }

    private suspend fun publishEnrichedAudio(
        context: Context,
        song: SongItem,
        enrichmentAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences,
        operationId: String,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        allowMissingTask: Boolean
    ) {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            return
        }
        when (
            finalizedPublication.publishFinalizedDownload(
                context = context,
                song = song,
                storedAudio = enrichmentAudio,
                sidecarReferences = sidecarReferences,
                expectedAttemptId = expectedAttemptId,
                operationId = operationId,
                expectedArtifactLeaseId = artifactLeaseId,
                allowMissingTask = allowMissingTask,
                admissionTicket = admissionTicket
            )
        ) {
            FinalizedDownloadPublicationResult.PUBLISHED -> Unit
            FinalizedDownloadPublicationResult.STALE -> {
                NPLogger.d(
                    TAG,
                    "最终发布已由新代次接管，跳过旧收尾重试: " +
                        "song=${song.name}, operationId=$operationId"
                )
                return
            }

            FinalizedDownloadPublicationResult.RECOVERY_REQUIRED -> {
                error("final publication requires recovery; see integrity and artifact diagnostics")
            }
        }
        NPLogger.d(
            TAG,
            "下载资产补齐完成: song=${song.name}, operationId=$operationId"
        )
    }

    private suspend fun recordEnrichmentStarted(
        context: Context,
        song: SongItem,
        operationId: String,
        artifactLeaseId: String?
    ) {
        managedDownloadArtifactCoordinator.markAssetsEnriching(
            context = context,
            song = song,
            expectedLeaseId = artifactLeaseId
        )
        DownloadExecutionRoomStore.updateState(
            context = context,
            operationId = operationId,
            state = "ASSETS_ENRICHING"
        )
    }

    private suspend fun downloadEnrichmentSidecars(
        context: Context,
        song: SongItem,
        enrichmentAudio: StoredEntry,
        operationId: String,
        traceToken: DownloadOperationTraceToken?
    ): DownloadedSidecarReferences {
        return audioSidecars.downloadSidecarsForCompletedAudio(
            context = context,
            song = song,
            storedAudio = enrichmentAudio,
            operationId = operationId,
            stageObserver = { stage, started ->
                val phase = when (stage) {
                    DownloadedSidecarStage.COVER -> if (started) {
                        DownloadOperationTracePhase.ENRICHMENT_COVER_STARTED
                    } else {
                        DownloadOperationTracePhase.ENRICHMENT_COVER_FINISHED
                    }

                    DownloadedSidecarStage.LYRICS -> if (started) {
                        DownloadOperationTracePhase.ENRICHMENT_LYRICS_STARTED
                    } else {
                        DownloadOperationTracePhase.ENRICHMENT_LYRICS_FINISHED
                    }
                }
                DownloadOperationTrace.mark(traceToken, phase)
            }
        )
    }

    private suspend fun writeFinalEnrichmentMetadata(
        context: Context,
        song: SongItem,
        enrichmentAudio: StoredEntry,
        existingMetadataHint: DownloadedAudioMetadata?,
        sidecarReferences: DownloadedSidecarReferences,
        operationId: String,
        admissionTicket: Long?,
        traceToken: DownloadOperationTraceToken?
    ): Boolean {
        val metadataPostProcessingEnabled =
            isDownloadMetadataPostProcessingEnabled(context)
        val coverReference = sidecarReferences.coverReference
        val coverAccessible = coverReference?.let { reference ->
            ManagedDownloadReferenceLookup.inspect(context, reference) is
                ManagedDownloadReferenceLookup.Result.Present
        } == true
        check(
            shouldFinalizeDownloadedSidecars(
                hasNetworkCoverCandidate = sidecarReferences.expectedCover,
                coverReference = coverReference,
                coverAccessible = coverAccessible
            )
        ) { "COVER_SIDECAR_MISSING" }
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            return false
        }
        NPLogger.d(
            TAG,
            "开始下载元信息后处理: song=${song.name}, operationId=$operationId, " +
                "enabled=$metadataPostProcessingEnabled, " +
                "expectedCover=${sidecarReferences.expectedCover}, " +
                "expectedLyric=${sidecarReferences.expectedLyric}, " +
                "expectedTranslatedLyric=${sidecarReferences.expectedTranslatedLyric}, " +
                "expectedRomanizedLyric=${sidecarReferences.expectedRomanizedLyric}"
        )
        val metadataEmbeddingState: DownloadedAudioEmbeddingState
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.ENRICHMENT_METADATA_STARTED
        )
        try {
            metadataEmbeddingState = if (metadataPostProcessingEnabled) {
                when (
                    runDownloadedAudioMetadataPostProcessing(
                        context = context,
                        audio = enrichmentAudio,
                        song = song,
                        sidecarReferences = sidecarReferences,
                        traceToken = traceToken
                    )
                ) {
                    MetadataPostProcessingResult.EMBEDDED_VERIFIED ->
                        DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED

                    MetadataPostProcessingResult.UNSUPPORTED_CONTAINER ->
                        DownloadedAudioEmbeddingState.UNSUPPORTED_CONTAINER

                    MetadataPostProcessingResult.RETRYABLE_FAILURE ->
                        error("embedded metadata post-processing failed")
                }
            } else {
                DownloadedAudioEmbeddingState.USER_DISABLED
            }
            if (
                admissionTicket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(
                        context = context,
                        admissionTicket = admissionTicket,
                        stableKey = song.stableKey(),
                        operationId = operationId
                    )
            ) {
                return false
            }
            check(
                downloadedAudioMetadataStore.persist(
                    context = context,
                    audio = enrichmentAudio,
                    song = song,
                    existingMetadataHint = existingMetadataHint,
                    sidecarReferences = sidecarReferences,
                    downloadFinalized = true,
                    metadataEmbeddingState = metadataEmbeddingState,
                    resolveExistingSidecars = false,
                    operationId = operationId
                )
            ) { "final metadata persist failed" }
        } finally {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.ENRICHMENT_METADATA_FINISHED
            )
        }
        return true
    }

    private suspend fun recoverCancelledEnrichment(
        context: Context,
        song: SongItem,
        operationId: String,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        error: CancellationException
    ) {
        val retryScheduled = withContext(NonCancellable) {
            runCatching {
                val currentState = DownloadExecutionRoomStore.state(context, operationId)
                val userStopped = DownloadExecutionRoomStore.isStopped(context, operationId)
                val clearBlocked = isDownloadClearFenceActive(
                    context = context,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
                val canRetry = !clearBlocked &&
                    shouldSchedulePostCoreEnrichmentRetry(
                        coreAudioCommitted = true,
                        operationState = currentState,
                        metadataActionRequired = false,
                        userStopped = userStopped,
                        allowInFlightState = true,
                        songCancelled = downloadCancellation.isCancelled(song.stableKey())
                    )
                if (canRetry) {
                    if (!artifactLeaseId.isNullOrBlank()) {
                        runCatching {
                            managedDownloadArtifactCoordinator.markDegradedComplete(
                                context = context,
                                song = song,
                                expectedLeaseId = artifactLeaseId,
                                errorCode = "ASSET_ENRICHMENT_CANCELLED",
                                retainLease = true
                            )
                        }.onFailure { leaseError ->
                            NPLogger.w(
                                TAG,
                                "资产增强取消后的 artifact 租约保留失败: " +
                                    "song=${song.name}, operationId=$operationId, " +
                                    "error=${leaseError.message}",
                                leaseError
                            )
                        }
                    }
                    val statePersisted = if (currentState == "COMPLETED") {
                        // 普通状态机禁止 COMPLETED 回退，旧宿主取消仍需打开可恢复入口
                        DownloadExecutionRoomStore.reopenCorePublicationRecovery(
                            context = context,
                            operationId = operationId,
                            stableKey = song.stableKey(),
                            errorCode = "ASSET_ENRICHMENT_CANCELLED"
                        )
                    } else {
                        DownloadExecutionRoomStore.updateState(
                            context = context,
                            operationId = operationId,
                            state = "DEGRADED_COMPLETE",
                            errorCode = "ASSET_ENRICHMENT_CANCELLED"
                        )
                    }
                    if (!statePersisted) {
                        NPLogger.w(
                            TAG,
                            "资产增强取消后的降级状态未确认，保留启动恢复: " +
                                "song=${song.name}, operationId=$operationId, " +
                                "state=$currentState"
                        )
                    }
                    // ASSETS_ENRICHING 不是共享泵的可调度状态。直接触发 artifact
                    // 恢复扫描，既能提升 pending 音频，也能重新建立增强任务
                    admission.scheduleStartupArtifactRecovery(context)
                    corePublicationRecovery.schedulePostCoreEnrichmentRetry(
                        context = context,
                        song = song,
                        operationId = operationId,
                        expectedAttemptId = expectedAttemptId,
                        reason = "ASSET_ENRICHMENT_CANCELLED",
                        admissionTicket = admissionTicket,
                        allowInFlightState = true
                    )
                } else if (!artifactLeaseId.isNullOrBlank()) {
                    runCatching {
                        managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                            context = context,
                            song = song,
                            expectedLeaseId = artifactLeaseId,
                            requestedState = ManagedDownloadArtifactState.DEGRADED_COMPLETE,
                            errorCode = "ASSET_ENRICHMENT_CANCELLED"
                        )
                    }.onFailure { leaseError ->
                        NPLogger.w(
                            TAG,
                            "资产增强取消后的 artifact 租约收尾失败: " +
                                "song=${song.name}, operationId=$operationId, " +
                                "error=${leaseError.message}",
                            leaseError
                        )
                    }
                }
                canRetry
            }.getOrElse { retryError ->
                NPLogger.w(
                    TAG,
                    "资产增强取消后的恢复调度失败，保留 core 凭据: " +
                        "song=${song.name}, operationId=$operationId, " +
                        "error=${retryError.message}",
                    retryError
                )
                false
            }
        }
        if (retryScheduled) {
            NPLogger.d(
                TAG,
                "资产增强被宿主取消，已保留持久重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
        }
        throw error
    }

    private suspend fun recoverFailedEnrichment(
        context: Context,
        song: SongItem,
        enrichmentAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences,
        operationId: String,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        error: Throwable
    ) {
        NPLogger.w(
            TAG,
            "下载资产补齐失败，保留 core audio: song=${song.name}, " +
                "operationId=$operationId, error=${error.javaClass.simpleName}: " +
                error.message,
            error
        )
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            NPLogger.d(
                TAG,
                "资产增强失败时清空代次已失效，跳过降级状态写回: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        runCatching {
            downloadedAudioMetadataStore.persist(
                context = context,
                audio = enrichmentAudio,
                song = song,
                // 已成功写入的可复用侧载引用也必须留在可恢复 metadata 中。
                // 只保留本次新建项会让下一轮重启错误地再次下载或丢失既有封面/歌词
                sidecarReferences = sidecarReferences,
                downloadFinalized = false,
                resolveExistingSidecars = false,
                operationId = operationId
            )
        }.logFallback(TAG) { "资产补齐失败后写入元数据失败: file=${enrichmentAudio.name}" }
        runCatching {
            managedDownloadArtifactCoordinator.markDegradedComplete(
                context = context,
                song = song,
                expectedLeaseId = artifactLeaseId,
                errorCode = "ASSET_ENRICHMENT_FAILED",
                retainLease = true
            )
        }.logFallback(TAG) { "资产补齐失败后写入成品状态失败: song=${song.name}" }
        val degradedStatePersisted = runCatching {
            DownloadExecutionRoomStore.updateState(
                context = context,
                operationId = operationId,
                state = "DEGRADED_COMPLETE",
                errorCode = "ASSET_ENRICHMENT_FAILED"
            )
        }.getOrElse { stateError ->
            NPLogger.w(
                TAG,
                "收尾异常后的 operation 降级状态写入失败: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${stateError.message}",
                stateError
            )
            false
        }
        if (!degradedStatePersisted) {
            NPLogger.w(
                TAG,
                "收尾异常后的 operation 未确认 DEGRADED_COMPLETE: " +
                    "song=${song.name}, operationId=$operationId"
            )
        }
        corePublicationRecovery.settlePostCoreEnrichmentFailure(
            context = context,
            song = song,
            operationId = operationId,
            expectedAttemptId = expectedAttemptId,
            errorCode = "ASSET_ENRICHMENT_FAILED",
            error = error,
            admissionTicket = admissionTicket
        )
    }

    internal suspend fun runDownloadedAudioMetadataPostProcessing(
        context: Context,
        audio: StoredEntry,
        song: SongItem,
        sidecarReferences: DownloadedSidecarReferences?,
        traceToken: DownloadOperationTraceToken? = null
    ): MetadataPostProcessingResult {
        val songKey = song.stableKey()
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.ENRICHMENT_TAG_STARTED
        )
        try {
            val taggedSong = taggedByMods(song)
            val placement = if (DownloadedAudioTagWriter.supportsEmbeddedTags(audio.logicalName)) findAlbumPlacement(song) else null
            repeat(METADATA_POST_PROCESSING_MAX_ATTEMPTS) { attempt ->
                if (downloadCancellation.isCancelled(songKey)) {
                    return MetadataPostProcessingResult.RETRYABLE_FAILURE
                }
                val writeResult = runCatching {
                    executionState.metadataPostProcessingSemaphore.withPermit {
                        val standardizedLyricEmbeddingEnabled =
                            isStandardizedLyricEmbeddingEnabled(context)
                        DownloadedAudioTagWriter.write(
                            context = context,
                            audio = audio,
                            song = taggedSong,
                            sidecarReferences = sidecarReferences,
                            standardizedLyricEmbeddingEnabled = standardizedLyricEmbeddingEnabled,
                            placement = placement
                        )
                    }
                }
                writeResult.exceptionOrNull()?.let { error ->
                    if (error is CancellationException) throw error
                }
                val hasRemainingAttempts =
                    attempt < METADATA_POST_PROCESSING_MAX_ATTEMPTS - 1 && !downloadCancellation.isCancelled(songKey)
                when (tagPostProcessingAction(writeResult.getOrNull(), hasRemainingAttempts)) {
                    TagPostProcessingAction.FINALIZE_TAGGED -> {
                        return MetadataPostProcessingResult.EMBEDDED_VERIFIED
                    }
                    TagPostProcessingAction.FINALIZE_UNTAGGED -> {
                        return MetadataPostProcessingResult.UNSUPPORTED_CONTAINER
                    }
                    TagPostProcessingAction.RETRY -> {
                        val lastError = writeResult.exceptionOrNull()
                            ?: IllegalStateException(
                                "TagLib 未确认标签写入成功: outcome=${writeResult.getOrNull()}"
                            )
                        NPLogger.w(
                            TAG,
                            "元信息后处理失败，准备重试(第${attempt + 1}次): " +
                                "${audio.name}, stage=tag_post_process, " +
                                "outcome=${writeResult.getOrNull()}, " +
                                "error=${lastError.javaClass.simpleName}: ${lastError.message}",
                            lastError
                        )
                        delay((METADATA_POST_PROCESSING_RETRY_DELAY_MS * (attempt + 1)).milliseconds)
                    }
                    TagPostProcessingAction.PRESERVE_UNFINALIZED -> {
                        val reason = writeResult.exceptionOrNull()?.message
                            ?: writeResult.getOrNull()?.name
                        NPLogger.w(
                            TAG,
                            "标签写入持续失败，保留音频等待收尾重试: " +
                                "${audio.name}, stage=tag_post_process, reason=$reason",
                            writeResult.exceptionOrNull()
                        )
                        return MetadataPostProcessingResult.RETRYABLE_FAILURE
                    }
                }
            }
            return MetadataPostProcessingResult.RETRYABLE_FAILURE
        } finally {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.ENRICHMENT_TAG_FINISHED
            )
        }
    }
}
