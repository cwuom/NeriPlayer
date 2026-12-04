package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactMutationResult
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.commit.isDurableCoreArtifactState
import moe.ouom.neriplayer.core.download.policy.commit.shouldPublishCoreCommit
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

private data class PreparedCoreAudio(
    val audio: StoredEntry,
    val sourceRootKey: String?,
    val leaseId: String?,
    val leaseLookupFailed: Boolean
)

internal class DownloadCoreCommit(
    private val admission: DownloadAdmission,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val audioReferences: AudioDownloadReferences,
    private val catalogArtifacts: DownloadCatalogArtifacts,
    private val catalogPublication: DownloadCatalogPublication,
    private val corePublicationCoordinator: DownloadCorePublicationCoordinator,
    private val corePublicationRecovery: DownloadCorePublicationRecovery,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val enrichment: DownloadEnrichment,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val port: DownloadCoreCommitPort
) {
    internal suspend fun completeCoreDownloadAndEnqueueEnrichment(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        operationId: String?,
        allowMissingTask: Boolean,
        directoryMutationLeaseOwned: Boolean,
        directoryUri: String?,
        admissionTicket: Long?,
        expeditedAssetEnrichment: Boolean = false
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
            NPLogger.d(
                TAG,
                "core 提交票据已失效，保留音频凭据等待新代次恢复: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        val songKey = song.stableKey()
        if (!ManagedDownloadStorage.hasReadableContent(context, storedAudio)) {
            port.updateTaskStatus(songKey, DownloadStatus.FAILED, expectedAttemptId = expectedAttemptId)
            catalogArtifacts.markDownloadArtifactRetryable(
                context = context,
                song = song,
                leaseId = artifactLeaseId,
                errorCode = "AUDIO_CORE_NOT_READABLE"
            )
            return
        }

        val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
        val traceToken = normalizedOperationId?.let { id ->
            DownloadOperationTrace.begin(
                operationId = id,
                attemptId = expectedAttemptId
            )
        }
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.CORE_COMMIT_REQUESTED
        )
        val operationState = normalizedOperationId?.let { id ->
            DownloadExecutionRoomStore.state(context, id)
        }
        if (operationState == "CANCEL_REQUESTED" || operationState == "CANCELLED") {
            NPLogger.d(
                TAG,
                "忽略已请求取消的 core commit，并只清理 operation 所有的半成品: " +
                    "song=${song.name}, operationId=$operationId"
            )
            port.rollbackCancelledDownload(
                context = context,
                song = song,
                storedAudio = storedAudio,
                operationId = operationId
            )
            return
        }
        if (!grantCoreCommit(context, song, songKey, normalizedOperationId, operationState, expectedAttemptId)) return

        if (!persistCoreCommit(
                context, song, songKey, storedAudio, existingMetadata, artifactLeaseId,
                expectedAttemptId, operationId, normalizedOperationId, allowMissingTask, traceToken
            )) return
        val prepared = prepareCoreAudio(
            context, song, storedAudio, existingMetadata, artifactLeaseId, expectedAttemptId,
            operationId, directoryMutationLeaseOwned, directoryUri, admissionTicket
        ) ?: return
        val publishedAudio = publishCoreArtifact(
            context, song, songKey, prepared, existingMetadata, operationId,
            expectedAttemptId, directoryMutationLeaseOwned, admissionTicket
        ) ?: return

        registerCoreEnrichment(
            context, song, songKey, publishedAudio, existingMetadata, artifactLeaseId,
            expectedAttemptId, operationId, normalizedOperationId, directoryMutationLeaseOwned,
            admissionTicket, traceToken, allowMissingTask, expeditedAssetEnrichment
        )
    }

    private suspend fun persistCoreCommit(
        context: Context,
        song: SongItem,
        songKey: String,
        storedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        operationId: String?,
        normalizedOperationId: String?,
        allowMissingTask: Boolean,
        traceToken: DownloadOperationTraceToken?
    ): Boolean {
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.CORE_COMMIT_GRANTED
        )
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.CORE_COMMIT_STARTED
        )
        val coreCommitResult = withContext(NonCancellable) {
            val coreMetadataReady = existingMetadata?.downloadFinalized == true ||
                isDurableCoreArtifactState(
                    existingMetadata?.artifactState
                        ?.trim()
                        ?.uppercase()
                )
            val coreMetadataWritten = if (!coreMetadataReady) {
                downloadedAudioMetadataStore.persist(
                    context = context,
                    audio = storedAudio,
                    song = song,
                    sidecarReferences = null,
                    downloadFinalized = false,
                    resolveExistingSidecars = false,
                    artifactStateOverride = ManagedDownloadArtifactState.CORE_COMMITTED.name,
                    operationId = operationId,
                    existingMetadataHint = existingMetadata
                ).also { written ->
                    if (!written) {
                        NPLogger.w(
                            TAG,
                            "core metadata 写入失败，保留音频等待恢复: ${song.name}"
                        )
                    }
                }
            } else {
                true
            }
            if (!shouldPublishCoreCommit(coreMetadataReady, coreMetadataWritten)) {
                return@withContext false
            }
            val journalCommitted = commitCoreJournal(
                context = context,
                song = song,
                songKey = songKey,
                normalizedOperationId = normalizedOperationId,
                expectedAttemptId = expectedAttemptId,
                allowMissingTask = allowMissingTask,
                coreMetadataDurable = coreMetadataReady || coreMetadataWritten
            )
            if (!journalCommitted) {
                NPLogger.w(
                    TAG,
                    "core metadata 已写入但 operation journal 未确认 CORE_COMMITTED: " +
                        "song=${song.name}, operationId=$operationId"
                )
                return@withContext false
            }
            true
        }
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.CORE_COMMIT_FINISHED
        )
        if (!coreCommitResult) {
            port.updateTaskStatus(songKey, DownloadStatus.FAILED, expectedAttemptId = expectedAttemptId)
            catalogArtifacts.markDownloadArtifactRepairRequired(
                context = context,
                song = song,
                leaseId = artifactLeaseId,
                errorCode = "CORE_METADATA_WRITE_FAILED"
            )
            return false
        }
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.CORE_COMMITTED
        )
        return true
    }

    private suspend fun prepareCoreAudio(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        operationId: String?,
        directoryMutationLeaseOwned: Boolean,
        directoryUri: String?,
        admissionTicket: Long?
    ): PreparedCoreAudio? {
        var sourceArtifactLeaseLookupFailed = false
        val sourceArtifactRootKey = if (directoryMutationLeaseOwned) {
            try {
                ManagedDownloadStorage.snapshotRootKeyForOperation(
                    context = context,
                    directoryUri = directoryUri,
                    useDefaultRootWhenDirectoryUriMissing = true
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(
                    TAG,
                    "迁移源 artifact 根身份读取失败，保留 core 凭据等待恢复: " +
                        "song=${song.name}, directoryUri=$directoryUri, " +
                        "error=${error.message}",
                    error
                )
                null
            }
        } else {
            null
        }
        val artifactLeaseForCommit = if (
            directoryMutationLeaseOwned &&
                artifactLeaseId == null &&
                sourceArtifactRootKey != null
        ) {
            try {
                managedDownloadArtifactCoordinator.currentLeaseId(
                    context = context,
                    song = song,
                    rootKeyOverride = sourceArtifactRootKey
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                sourceArtifactLeaseLookupFailed = true
                NPLogger.w(
                    TAG,
                    "迁移源 artifact lease 读取失败，保留 core 凭据等待恢复: " +
                        "song=${song.name}, error=${error.message}",
                    error
                )
                null
            }
        } else {
            artifactLeaseId
        }

        // 迁移持有目录栅栏时先把 core 音频移出 .tmp，避免释放栅栏后才发现源文件
        // 仍然属于旧目录，导致迁移完成但播放引用指向失效的临时 URI
        val committedAudio = if (directoryMutationLeaseOwned && storedAudio.isPendingAudioWrite) {
            val promoted = runCatching {
                ManagedDownloadStorage.promoteCoreCommittedPendingAudio(
                    context = context,
                    audio = storedAudio,
                    directoryUri = directoryUri,
                    promotePendingMetadata = directoryMutationLeaseOwned,
                    useDefaultRootWhenDirectoryUriMissing = directoryMutationLeaseOwned
                )
            }.getOrElse { error ->
                NPLogger.w(
                    TAG,
                    "迁移持有栅栏时提升 core pending 音频失败，保留凭据等待重试: " +
                        "song=${song.name}, file=${storedAudio.name}, " +
                        "error=${error.message}",
                    error
                )
                null
            }
            promoted ?: run {
                NPLogger.w(
                    TAG,
                    "core pending 音频未确认提升，暂停本次迁移收尾: " +
                        "song=${song.name}, file=${storedAudio.name}"
                )
                // 迁移持有目录栅栏时同样要留下可调度的恢复入口，不能只记录日志后
                // 返回。否则 Provider 短暂失败会把完整 core 长期困在 pending 目录
                corePublicationRecovery.deferPendingCorePublication(
                    context = context,
                    song = song,
                    audio = storedAudio,
                    existingMetadata = existingMetadata,
                    artifactLeaseId = artifactLeaseForCommit,
                    expectedAttemptId = expectedAttemptId,
                    operationId = operationId,
                    admissionTicket = admissionTicket,
                    reason = "CORE_PUBLICATION_PENDING_DURING_DIRECTORY_MUTATION"
                )
                return null
            }
        } else {
            storedAudio
        }
        return PreparedCoreAudio(committedAudio, sourceArtifactRootKey, artifactLeaseForCommit, sourceArtifactLeaseLookupFailed)
    }

    private suspend fun settleUnconfirmedCoreArtifact(
        context: Context,
        song: SongItem,
        songKey: String,
        existingMetadata: DownloadedAudioMetadata?,
        operationId: String?,
        artifactLeaseForCommit: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        artifactCommitResult: ManagedDownloadArtifactMutationResult?
    ) {
        val recoveryOperationId = try {
            ensureCoreRecoveryOperation(
                context = context,
                song = song,
                operationId = operationId ?: existingMetadata?.operationId,
                artifactLeaseId = artifactLeaseForCommit,
                expectedAttemptId = expectedAttemptId
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "补写 core artifact 恢复 operation 失败，保留 metadata 等待下次扫描: " +
                    "song=${song.name}, error=${error.message}",
                error
            )
            operationId ?: existingMetadata?.operationId ?: "unknown"
        }
        NPLogger.w(
            TAG,
            "core committed artifact 未确认，保留 core 音频，跳过播放桥和目录发布，" +
                "保持待收尾并安排恢复: " +
                "song=${song.name}, operationId=$recoveryOperationId, " +
                "result=$artifactCommitResult"
        )
        corePublicationRecovery.settlePostCoreEnrichmentFailure(
            context = context,
            song = song,
            operationId = recoveryOperationId,
            expectedAttemptId = expectedAttemptId,
            errorCode = "CORE_ARTIFACT_COMMIT_FAILED",
            scheduleRetry = false,
            admissionTicket = admissionTicket,
            // core metadata、音频内容和 Room journal 已经提交；
            // artifact ledger 只是后续收尾，不能把已完成歌曲降级成失败
            coreAudioCommitted = true
        )
        artifactLeaseForCommit?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        admission.scheduleStartupArtifactRecovery(context)

    }

    private suspend fun publishCoreArtifact(
        context: Context,
        song: SongItem,
        songKey: String,
        prepared: PreparedCoreAudio,
        existingMetadata: DownloadedAudioMetadata?,
        operationId: String?,
        expectedAttemptId: Long?,
        directoryMutationLeaseOwned: Boolean,
        admissionTicket: Long?
    ): StoredEntry? {
        val (committedAudio, sourceArtifactRootKey, artifactLeaseForCommit, sourceArtifactLeaseLookupFailed) = prepared
        // core 只确认音频完整，正式文件等待元信息读回后发布
        if (isDownloadClearFenceActive(context, stableKey = songKey, operationId = operationId)) {
            // 清空栅栏拥有删除优先级，不能在删除事务期间把 pending 重新发布到正式目录
            NPLogger.d(
                TAG,
                "core 提交后发现清空栅栏，跳过正式发布并保留恢复凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }
        val publishedAudio = corePublicationCoordinator.promoteBeforePublication(
            context = context,
            song = song,
            audio = committedAudio
        )
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = songKey,
                    operationId = operationId
                )
        ) {
            // 旧代次只保留已写入的 core 凭据，不能再发布 artifact、UI 或增强任务
            NPLogger.d(
                TAG,
                "core 提交后清空代次已失效，跳过旧代次发布和资产增强: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }

        val artifactCommitResult = if (
            directoryMutationLeaseOwned &&
                (sourceArtifactRootKey == null || sourceArtifactLeaseLookupFailed)
        ) {
            null
        } else {
            runCatching {
                managedDownloadArtifactCoordinator.markCoreCommitted(
                    context = context,
                    song = song,
                    storedAudio = publishedAudio,
                    expectedLeaseId = artifactLeaseForCommit,
                    rootKeyOverride = sourceArtifactRootKey
                )
            }.onFailure { error ->
                if (error is CancellationException) {
                    throw error
                }
                NPLogger.w(
                    TAG,
                    "写入 core committed artifact 状态失败，保留 core 凭据等待恢复: " +
                        "song=${song.name}, error=${error.message}",
                    error
                )
            }.getOrNull()
        }
        val artifactCommitted = artifactCommitResult?.isApplied == true
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = songKey,
                    operationId = operationId
                )
        ) {
            NPLogger.d(
                TAG,
                "core artifact 提交后清空代次已失效，跳过目录和任务发布: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return null
        }
        if (!artifactCommitted) {
            settleUnconfirmedCoreArtifact(
                context, song, songKey, existingMetadata, operationId, artifactLeaseForCommit,
                expectedAttemptId, admissionTicket, artifactCommitResult
            )
            return null
        }
        return publishedAudio
    }

    private suspend fun onCoreEnrichmentTimeout(
        context: Context,
        song: SongItem,
        songKey: String,
        enrichmentOperationId: String,
        publishedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        error: Throwable
    ) {
        val admitted = admissionTicket?.let { ticket ->
            admission.admitDownloadMutation(
                context = context,
                admissionTicket = ticket,
                stableKey = songKey,
                operationId = enrichmentOperationId
            ) {
                val timeoutCommitLease =
                    ManagedDownloadDirectoryMutationFence.acquireCommitLeaseOrNull(
                        context = context,
                        operationId = enrichmentOperationId
                    ) ?: throw DownloadStorageMutationDeferredException(
                        enrichmentOperationId
                    )
                try {
                    withContext(NonCancellable) {
                        NPLogger.w(
                            TAG,
                            "下载资产补齐超时，保留 core audio: song=${song.name}, " +
                                "operationId=$enrichmentOperationId, " +
                                "timeout=${error.javaClass.simpleName}"
                        )
                        runCatching {
                            downloadedAudioMetadataStore.persist(
                                context = context,
                                audio = publishedAudio,
                                song = song,
                                existingMetadataHint = existingMetadata,
                                sidecarReferences =
                                    DownloadedSidecarReferences(),
                                downloadFinalized = false,
                                resolveExistingSidecars = false,
                                operationId = enrichmentOperationId
                            )
                        }
                        runCatching {
                            managedDownloadArtifactCoordinator.markDegradedComplete(
                                context = context,
                                song = song,
                                expectedLeaseId = artifactLeaseId,
                                errorCode = "ASSET_ENRICHMENT_TIMEOUT",
                                retainLease = true
                            )
                        }
                        val degradedStatePersisted = runCatching {
                            DownloadExecutionRoomStore.updateState(
                                context = context,
                                operationId = enrichmentOperationId,
                                state = "DEGRADED_COMPLETE",
                                errorCode = "ASSET_ENRICHMENT_TIMEOUT"
                            )
                        }.getOrElse { stateError ->
                            NPLogger.w(
                                TAG,
                                "超时后的 operation 降级状态写入失败: " +
                                    "song=${song.name}, " +
                                    "operationId=$enrichmentOperationId, " +
                                    "error=${stateError.message}",
                                stateError
                            )
                            false
                        }
                        if (!degradedStatePersisted) {
                            NPLogger.w(
                                TAG,
                                "超时后的 operation 未确认 DEGRADED_COMPLETE: " +
                                    "song=${song.name}, " +
                                    "operationId=$enrichmentOperationId"
                            )
                        }
                        corePublicationRecovery.settlePostCoreEnrichmentFailure(
                            context = context,
                            song = song,
                            operationId = enrichmentOperationId,
                            expectedAttemptId = expectedAttemptId,
                            errorCode = "ASSET_ENRICHMENT_TIMEOUT",
                            error = error,
                            admissionTicket = ticket
                        )
                        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                    }
                } finally {
                    timeoutCommitLease.close()
                }
            }
        } ?: false
        if (!admitted) {
            NPLogger.d(
                TAG,
                "下载清空代次已失效，跳过资产增强超时收尾: " +
                    "song=${song.name}, operationId=$enrichmentOperationId"
            )
        }
    }

    private suspend fun enqueueCoreEnrichment(
        context: Context,
        song: SongItem,
        songKey: String,
        enrichmentOperationId: String,
        publishedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        admissionTicket: Long?,
        traceToken: DownloadOperationTraceToken?,
        allowMissingTask: Boolean,
        expeditedAssetEnrichment: Boolean,
        releaseEnrichmentMemoryOwnership: () -> Unit
    ) {
        try {
            val enrichmentJob = assetEnrichmentCoordinator.tryEnqueue(
                operationId = enrichmentOperationId,
                attemptId = expectedAttemptId,
                allowSingleOverflow = expeditedAssetEnrichment,
                traceToken = traceToken,
                block = {
                    val admitted = admissionTicket?.let { ticket ->
                        admission.admitDownloadMutation(
                            context = context,
                            admissionTicket = ticket,
                            stableKey = songKey,
                            operationId = enrichmentOperationId
                        ) {
                            // 启动恢复和 core 回调可能同时为同一首歌排入增强；
                            // 串行化目录提升、metadata 和 artifact 收尾，避免后一条
                            // 协程用旧 pending 引用覆盖前一条已完成结果
                            executionState.songExecutionMutex(songKey).withLock {
                                enrichment.enrichCoreCommittedDownload(
                                    context = context,
                                    song = song,
                                    storedAudio = publishedAudio,
                                    existingMetadataHint = existingMetadata,
                                    operationId = enrichmentOperationId,
                                    artifactLeaseId = artifactLeaseId,
                                    expectedAttemptId = expectedAttemptId,
                                    traceToken = traceToken,
                                    allowMissingTask = allowMissingTask,
                                    directoryMutationLeaseOwned = false,
                                    admissionTicket = ticket
                                )
                            }
                        }
                    } ?: false
                    if (!admitted) {
                        NPLogger.d(
                            TAG,
                            "下载清空代次已失效，跳过资产增强: " +
                                "song=${song.name}, operationId=$enrichmentOperationId"
                        )
                    }
                },
                onTimeout = { error ->
                    onCoreEnrichmentTimeout(
                        context, song, songKey, enrichmentOperationId, publishedAudio, existingMetadata,
                        artifactLeaseId, expectedAttemptId, admissionTicket, error
                    )
                },
                onCompletion = {
                    artifactLeaseId?.let { leaseId ->
                        executionState.releaseArtifactLease(songKey, leaseId)
                    }
                    PostCoreDownloadRecoveryWorker.schedule(context)
                }
            )
            if (enrichmentJob == null) {
                releaseEnrichmentMemoryOwnership()
                artifactLeaseId?.let { leaseId ->
                    executionState.releaseArtifactLease(songKey, leaseId)
                }
                port.updateTaskStatus(
                    songKey = songKey,
                    status = DownloadStatus.QUEUED,
                    expectedAttemptId = expectedAttemptId,
                    settleBatchPresentation = false,
                    operationId = enrichmentOperationId
                )
                port.publishDownloadStage(
                    song = song,
                    stage = DownloadStage.WAITING_HOST,
                    operationId = enrichmentOperationId,
                    attemptId = expectedAttemptId,
                    bytesRead = publishedAudio.sizeBytes,
                    totalBytes = publishedAudio.sizeBytes
                )
                PostCoreDownloadRecoveryWorker.schedule(context)
                NPLogger.d(
                    TAG,
                    "资产增强活动位已满，保留持久凭据等待共享 Worker: " +
                        "song=${song.name}, operationId=$enrichmentOperationId"
                )
                return
            }
            PostCoreDownloadRecoveryWorker.schedule(context)
        } catch (error: Throwable) {
            artifactLeaseId?.let { leaseId ->
                executionState.releaseArtifactLease(songKey, leaseId)
            }
            throw error
        }
    }

    private suspend fun registerCoreEnrichment(
        context: Context,
        song: SongItem,
        songKey: String,
        publishedAudio: StoredEntry,
        existingMetadata: DownloadedAudioMetadata?,
        artifactLeaseId: String?,
        expectedAttemptId: Long?,
        operationId: String?,
        normalizedOperationId: String?,
        directoryMutationLeaseOwned: Boolean,
        admissionTicket: Long?,
        traceToken: DownloadOperationTraceToken?,
        allowMissingTask: Boolean,
        expeditedAssetEnrichment: Boolean
    ) {
        projectCoreEnrichment(song, songKey, publishedAudio, expectedAttemptId, normalizedOperationId)

        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = songKey,
                    operationId = operationId
                )
        ) {
            artifactLeaseId?.let { leaseId ->
                executionState.releaseArtifactLease(songKey, leaseId)
            }
            NPLogger.d(
                TAG,
                "core 发布后清空代次已失效，跳过资产增强 operation 登记: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }

        val enrichmentOperationId = ensureCoreRecoveryOperation(
            context = context,
            song = song,
            operationId = operationId ?: existingMetadata?.operationId,
            artifactLeaseId = artifactLeaseId,
            expectedAttemptId = expectedAttemptId
        )

        fun isEnrichmentAdmissionCurrent(): Boolean {
            return admissionTicket == null ||
                admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = songKey,
                    operationId = enrichmentOperationId
                )
        }

        fun releaseEnrichmentMemoryOwnership() {
            audioOperations.clearCoreCommitted(enrichmentOperationId)
            normalizedOperationId
                ?.takeUnless { it == enrichmentOperationId }
                ?.let(audioOperations::clearCoreCommitted)
        }

        if (!isEnrichmentAdmissionCurrent()) {
            abandonStaleEnrichmentRegistration(song, songKey, enrichmentOperationId, artifactLeaseId, stage = "operation_prepared")
            return
        }

        val enrichmentStatePersisted = if (directoryMutationLeaseOwned) {
            true
        } else {
            DownloadExecutionRoomStore.updateState(
                context = context,
                operationId = enrichmentOperationId,
                state = "ASSETS_ENRICHING"
            )
        }
        if (!enrichmentStatePersisted) {
            if (!isEnrichmentAdmissionCurrent()) {
                abandonStaleEnrichmentRegistration(song, songKey, enrichmentOperationId, artifactLeaseId, stage = "state_rejected_after_clear")
                return
            }
            NPLogger.w(
                TAG,
                "资产增强 operation 未确认 ASSETS_ENRICHING，保留 core 凭据等待恢复: " +
                    "song=${song.name}, operationId=$enrichmentOperationId"
            )
        }
        if (
            !isEnrichmentAdmissionCurrent()
        ) {
            abandonStaleEnrichmentRegistration(song, songKey, enrichmentOperationId, artifactLeaseId, stage = "state_persisted")
            return
        }

        // core 已提交后把引用所有权交给后台收尾。先确认持久状态和清空代次，
        // 避免清空已经回收 registry 后由旧回调重新登记僵尸 operation
        audioCancellation.markCoreCommittedOperation(enrichmentOperationId)
        normalizedOperationId
            ?.takeUnless { it == enrichmentOperationId }
            ?.let(audioCancellation::markCoreCommittedOperation)
        if (!isEnrichmentAdmissionCurrent()) {
            releaseEnrichmentMemoryOwnership()
            abandonStaleEnrichmentRegistration(song, songKey, enrichmentOperationId, artifactLeaseId, stage = "memory_owner_registered")
            return
        }
        if (directoryMutationLeaseOwned) {
            // 目录迁移期间不启动会等待同一栅栏的增强协程，释放栅栏后由统一恢复入口
            // 扫描 CORE_COMMITTED 音频并继续处理，避免迁移前置恢复自锁
            NPLogger.d(
                TAG,
                "core 音频已提交，延后资产增强到迁移栅栏释放后: " +
                    "song=${song.name}, operationId=$enrichmentOperationId"
            )
            PostCoreDownloadRecoveryWorker.schedule(context)
            return
        }
        enqueueCoreEnrichment(
            context, song, songKey, enrichmentOperationId, publishedAudio, existingMetadata,
            artifactLeaseId, expectedAttemptId, admissionTicket, traceToken, allowMissingTask,
            expeditedAssetEnrichment, ::releaseEnrichmentMemoryOwnership
        )
    }

    private fun abandonStaleEnrichmentRegistration(
        song: SongItem,
        songKey: String,
        enrichmentOperationId: String,
        artifactLeaseId: String?,
        stage: String
    ) {
        artifactLeaseId?.let { leaseId ->
            executionState.releaseArtifactLease(songKey, leaseId)
        }
        NPLogger.d(
            TAG,
            "core 发布后清空代次已失效，跳过资产增强: " +
                "song=${song.name}, operationId=$enrichmentOperationId, stage=$stage"
        )
    }

    private fun projectCoreEnrichment(
        song: SongItem,
        songKey: String,
        publishedAudio: StoredEntry,
        expectedAttemptId: Long?,
        normalizedOperationId: String?
    ) {
        // core 已通过传输校验，先保留内存播放桥；它不是可展示的已下载成品。
        // 目录、Room 预览和已完成任务只能在最终完整性校验通过后发布
        audioReferences.rememberCompletedAudioReference(
            song = song,
            storedAudio = publishedAudio
        )

        // 收尾中的 core 必须保持活动态。若进程退出，Room/ledger 会恢复这条任务，
        // 而不是把半成品留在“已下载”目录或批次完成计数中
        port.updateTaskStatus(
            songKey = songKey,
            status = DownloadStatus.DOWNLOADING,
            expectedAttemptId = expectedAttemptId,
            settleBatchPresentation = false,
            operationId = normalizedOperationId
        )
        port.publishDownloadStage(
            song = song,
            stage = DownloadStage.ASSETS_ENRICHING,
            operationId = normalizedOperationId,
            attemptId = expectedAttemptId,
            bytesRead = publishedAudio.sizeBytes,
            totalBytes = publishedAudio.sizeBytes
        )
    }
}

internal interface DownloadCoreCommitPort {
    fun updateTaskStatus(
        songKey: String,
        status: DownloadStatus,
        expectedAttemptId: Long? = null,
        settleBatchPresentation: Boolean = true,
        operationId: String? = null,
        failureReason: DownloadFailureReason? = null
    )

    suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences? = null,
        operationId: String? = null
    )

    fun publishDownloadStage(
        song: SongItem,
        stage: DownloadStage,
        operationId: String? = null,
        attemptId: Long? = null,
        bytesRead: Long = 0L,
        totalBytes: Long = 0L
    )
}
