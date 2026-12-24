package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.download.resource.watchdog.DownloadTransferWatchdog
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.CoreCommittedAudio
import moe.ouom.neriplayer.core.player.download.DownloadAttemptFailureAction
import moe.ouom.neriplayer.core.player.download.DownloadCoreCommitTracker
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.PreparedDownloadAttempt
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.source.RetryableDownloadFailureException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.settings.download.readDownloadFollowPlaybackAudioQualityStartupValue
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess

internal class AudioDownloadAttempts(
    private val cancellation: AudioDownloadCancellation,
    private val progressPublisher: AudioDownloadProgressPublisher,
    private val references: AudioDownloadReferences,
    private val preparation: AudioDownloadAttemptPreparation,
    private val failure: AudioDownloadAttemptFailure,
    private val transferCycle: AudioDownloadTransferCycle,
    private val payloadTransfer: AudioDownloadPayloadTransfer,
    private val coreCommit: AudioDownloadCoreCommit,
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val progressStore: AudioDownloadProgressStore,
    private val transferWatchdog: DownloadTransferWatchdog,
    private val coreCommitSemaphore: Semaphore
) {
    internal suspend fun runDownloadAttempts(
        context: Context,
        song: SongItem,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        downloadAudioQuality: DownloadAudioQualitySelection,
        isYouTubeMusic: Boolean,
        isBili: Boolean,
        state: DownloadExecutionAttemptState
    ) {
        val songKey = song.stableKey()
        while (true) {
            cancellation.ensureSongDownloadNotCancelled(
                songKey = songKey,
                stage = "prepare",
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = effectiveOperationId
            )
            progressPublisher.publishStageProgress(
                songId = song.id,
                songKey = songKey,
                fileName = state.activeWorkingFileName
                    ?: ManagedDownloadStorage.buildDisplayBaseName(song),
                stage = DownloadStage.RESOLVING_SOURCE,
                attemptId = attemptId,
                operationId = effectiveOperationId,
                bytesRead = resolveWorkingFileBytes(state.tempFile),
                totalBytes = progressStore.currentProgress()
                    ?.takeIf { it.songKey == songKey }
                    ?.totalBytes
                    ?: 0L
            )
            try {
                executeDownloadAttempt(
                    context = context,
                    song = song,
                    batchSessionId = batchSessionId,
                    attemptId = attemptId,
                    effectiveOperationId = effectiveOperationId,
                    downloadAudioQuality = downloadAudioQuality,
                    isYouTubeMusic = isYouTubeMusic,
                    isBili = isBili,
                    state = state
                )
                return
            } catch (error: Exception) {
                when (
                    failure.handleDownloadAttemptFailure(
                        context = context,
                        song = song,
                        batchSessionId = batchSessionId,
                        attemptId = attemptId,
                        effectiveOperationId = effectiveOperationId,
                        isYouTubeMusic = isYouTubeMusic,
                        state = state,
                        error = error
                    )
                ) {
                    DownloadAttemptFailureAction.RETRY -> Unit
                }
            }
        }
    }

    internal suspend fun executeDownloadAttempt(
        context: Context,
        song: SongItem,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        downloadAudioQuality: DownloadAudioQualitySelection,
        isYouTubeMusic: Boolean,
        isBili: Boolean,
        state: DownloadExecutionAttemptState
    ) {
        val songKey = song.stableKey()
        val traceToken = DownloadOperationTrace.begin(
            operationId = effectiveOperationId,
            attemptId = attemptId
        )
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.SOURCE_RESOLVE_STARTED
        )
        val resolved = try {
            preparation.resolveDownloadSourceForAttempt(
                song = song,
                downloadAudioQuality = downloadAudioQuality,
                isYouTubeMusic = isYouTubeMusic,
                isBili = isBili,
                state = state,
                followsPlayback = song.isModSong() && readDownloadFollowPlaybackAudioQualityStartupValue(context)
            )
        } finally {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.SOURCE_RESOLVE_FINISHED
            )
        }
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "source_resolved",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        if (resolved == null) {
            val hasConfirmedInternetAccess = context.hasConfirmedInternetAccess()
            // 来源解析已经执行平台自身的刷新与回退，空结果只交给持久队列重试
            // 避免短重试和跨进程重试相乘，也避免离线时一直占着执行槽位
            throw RetryableDownloadFailureException(
                message = context.getString(CoreCommonR.string.download_no_url, song.name),
                networkUnavailable = !hasConfirmedInternetAccess,
                errorCode = "DOWNLOAD_SOURCE_MISSING"
            )
        }
        state.activeSource = resolved
        state.forceRefreshYouTubeSource = false
        if (isYouTubeMusic) {
            state.activeYouTubeSourceUrl = resolved.url
        }
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.PREPARE_STARTED
        )
        val prepared = try {
            preparation.prepareDownloadAttempt(
                context = context,
                song = song,
                resolved = resolved,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                effectiveOperationId = effectiveOperationId,
                state = state
            )
        } finally {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.PREPARE_FINISHED
            )
        }
        transferAndCommitDownloadAttempt(
            context = context,
            songKey = songKey,
            prepared = prepared,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            effectiveOperationId = effectiveOperationId,
            state = state
        )
    }

    internal suspend fun transferAndCommitDownloadAttempt(
        context: Context,
        songKey: String,
        prepared: PreparedDownloadAttempt,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        state: DownloadExecutionAttemptState
    ) {
        val traceToken = DownloadOperationTrace.begin(
            operationId = effectiveOperationId,
            attemptId = attemptId
        )
        // 只有确认即将开始新的网络传输后才清理旧桥接
        references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
        progressPublisher.publishStageProgress(
            songId = prepared.workingSong.id,
            songKey = songKey,
            fileName = prepared.fileName,
            stage = DownloadStage.TRANSFERRING,
            attemptId = attemptId,
            operationId = effectiveOperationId,
            bytesRead = resolveWorkingFileBytes(prepared.workingFile),
            totalBytes = prepared.resolved.contentLength ?: 0L
        )
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.NETWORK_PERMIT_REQUESTED
        )
        val ownerKey = DownloadTransferPermitRegistry.ownerKey(
            operationId = effectiveOperationId,
            attemptId = attemptId,
            stableKey = prepared.workingSong.stableKey()
        )
        var coreTransferReleaseDispatched = false
        val committedAudio = transferCycle.withTransferCyclePermit(
            context = context,
            ownerKey = ownerKey,
            traceToken = traceToken,
            operationId = effectiveOperationId,
            attemptId = attemptId
        ) { permit, markNetworkFinished, transferOwnerToken ->
            val downloadedPayload = transferWatchdog.run(
                permit,
                onStalled = { operationRegistry.snapshotActiveCalls(songKey).forEach { call -> call.cancel() } }
            ) {
                payloadTransfer.downloadPayloadForTransport(
                    transportKind = prepared.transportKind,
                    resolved = prepared.resolved,
                    request = prepared.request,
                    workingFile = prepared.workingFile,
                    fileName = prepared.fileName,
                    workingSong = prepared.workingSong,
                    batchSessionId = batchSessionId,
                    attemptId = attemptId,
                    effectiveOperationId = effectiveOperationId,
                    transferGeneration = permit.generation
                )
            }
            markNetworkFinished()
            state.resumeMetadataAvailable = state.resumeMetadataAvailable &&
                downloadedPayload.resumeMetadataAvailable
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.CORE_COMMIT_REQUESTED
            )
            val committedAudio = commitUnderSongLock(
                context, songKey, prepared, downloadedPayload, batchSessionId,
                attemptId, effectiveOperationId, state.coreCommitTracker, traceToken
            )
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.CORE_COMMITTED
            )
            val committedWithOwner = committedAudio.copy(transferOwnerToken = transferOwnerToken)
            if (committedWithOwner.operationCoreCommitted) {
                // permit 仍在本次传输的 finally 之前，先释放 host owner 并唤醒补位，
                // 避免下一个 operation 抢到网络 permit 后又被旧 owner 拒绝
                coreTransferReleaseDispatched = GlobalDownloadManager.wakeDownloadExecutionPumpAfterCoreCommit(
                    context = context,
                    operationId = effectiveOperationId,
                    attemptId = attemptId,
                    transferOwnerToken = transferOwnerToken
                )
            }
            committedWithOwner
        }
        // 只有 operation journal 的 CAS 成功后才释放宿主传输槽位；pending
        // 音频已经落盘但 journal 失败时必须留给恢复路径收敛
        if (!committedAudio.operationCoreCommitted) {
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "Core Commit journal 未确认，暂不释放传输槽位: " +
                    "operationId=$effectiveOperationId, attemptId=$attemptId"
            )
        } else if (!coreTransferReleaseDispatched) {
            GlobalDownloadManager.wakeDownloadExecutionPumpAfterCoreCommit(
                context = context,
                operationId = effectiveOperationId,
                attemptId = attemptId,
                transferOwnerToken = committedAudio.transferOwnerToken
            )
        }
        state.storedAudio = committedAudio.audio
        publishCompletedAttempt(songKey, prepared, attemptId, effectiveOperationId, committedAudio)
    }

    private fun publishCompletedAttempt(
        songKey: String,
        prepared: PreparedDownloadAttempt,
        attemptId: Long?,
        effectiveOperationId: String,
        committedAudio: CoreCommittedAudio
    ) {
        progressPublisher.publishStageProgress(
            songId = prepared.workingSong.id,
            songKey = songKey,
            fileName = committedAudio.audio.name,
            stage = DownloadStage.ASSETS_ENRICHING,
            bytesRead = committedAudio.transferredBytes,
            totalBytes = committedAudio.transferredBytes,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        NPLogger.d(
            AUDIO_DOWNLOAD_TAG,
            "音频落盘完成，sidecar 转入后台整理: " +
                "song=${prepared.workingSong.name}, audioFile=${committedAudio.audio.name}"
        )
        references.rememberCompletedAudioReference(
            song = prepared.workingSong,
            storedAudio = committedAudio.audio,
            operationId = effectiveOperationId
        )
        progressStore.clearVisibleProgressForSong(
            songKey = songKey,
            expectedAttemptId = attemptId,
            expectedOperationId = effectiveOperationId
        )
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
    }

    private suspend fun commitUnderSongLock(
        context: Context,
        songKey: String,
        prepared: PreparedDownloadAttempt,
        downloadedPayload: DownloadedPayloadSummary,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        coreCommitTracker: DownloadCoreCommitTracker,
        traceToken: DownloadOperationTraceToken?
    ): CoreCommittedAudio {
        return coreCommitSemaphore.withPermit {
            // 网络阶段可以并行，最终文件提交必须和同曲目的新代次串行
            GlobalDownloadManager.withSongExecutionLock(songKey) {
                // 把 semaphore 和同曲目提交锁的等待合并为一个 Core admission 段
                DownloadOperationTrace.mark(
                    traceToken,
                    DownloadOperationTracePhase.CORE_COMMIT_GRANTED
                )
                DownloadOperationTrace.mark(
                    traceToken,
                    DownloadOperationTracePhase.CORE_COMMIT_STARTED
                )
                try {
                    cancellation.ensureSongDownloadNotCancelled(
                        songKey = songKey,
                        stage = "core_commit_lock",
                        batchSessionId = batchSessionId,
                        attemptId = attemptId,
                        operationId = effectiveOperationId
                    )
                    coreCommit.finalizeDownloadedAudio(
                        context = context,
                        songKey = songKey,
                        workingSong = prepared.workingSong,
                        fileName = prepared.fileName,
                        mimeType = prepared.mimeType,
                        workingFile = prepared.workingFile,
                        payloadSummary = downloadedPayload,
                        effectiveOperationId = effectiveOperationId,
                        batchSessionId = batchSessionId,
                        attemptId = attemptId,
                        coreCommitTracker = coreCommitTracker,
                        resolvedSource = prepared.resolved
                    )
                } finally {
                    DownloadOperationTrace.mark(
                        traceToken,
                        DownloadOperationTracePhase.CORE_COMMIT_FINISHED
                    )
                }
            }
        }
    }
}
