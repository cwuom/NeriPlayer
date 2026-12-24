package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.clearSongCancelled
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.host.DownloadTransferAdmissionDeferredException
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.commit.shouldRollbackCancelledAudio
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceDeferredException
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
import moe.ouom.neriplayer.core.download.resource.classifyDownloadStorageSpaceFailure
import moe.ouom.neriplayer.core.download.resource.isDefinitive
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.DownloadAttemptFailureAction
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.network.AudioDownloadHttpClient
import moe.ouom.neriplayer.core.player.download.network.DownloadRetrySignal
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.playback.shouldPreserveWorkingArtifactsAfterCancellation
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.source.AudioDownloadSourceResolver
import moe.ouom.neriplayer.core.player.download.source.RetryableDownloadFailureException
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException

internal const val TRANSIENT_DOWNLOAD_MAX_ATTEMPTS = 6

internal const val STORAGE_SPACE_CONTENTION_RETRY_DELAY_MS = 750L

internal class AudioDownloadAttemptFailure(
    private val cancellation: AudioDownloadCancellation,
    private val progressPublisher: AudioDownloadProgressPublisher,
    private val retrySignal: DownloadRetrySignal,
    private val references: AudioDownloadReferences,
    private val httpClient: AudioDownloadHttpClient,
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val progressStore: AudioDownloadProgressStore,
    private val hlsResumeStore: AudioHlsResumeStore
) {
    /** 统一处理取消、空间等待和普通失败，避免下载入口生成过大的协程状态机 */
    internal suspend fun handleDownloadSongFailure(
        context: Context,
        song: SongItem,
        songKey: String,
        effectiveOperationId: String,
        attemptId: Long?,
        state: DownloadExecutionAttemptState,
        error: Exception
    ): Nothing {
        if (
            error is DownloadStorageMutationDeferredException ||
                error is DownloadStorageSpaceDeferredException ||
                error is DownloadTransferAdmissionDeferredException
        ) {
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
            references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
            throw error
        }
        if (error is RetryableDownloadFailureException) {
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "下载暂不能完成，保留工作文件交给持久队列恢复: " +
                    "song=${song.name}, offline=${error.networkUnavailable}, " +
                    "operationId=$effectiveOperationId, errorCode=${error.errorCode}, " +
                    "error=${error.cause?.javaClass?.simpleName ?: error.javaClass.simpleName}",
                error
            )
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
            references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
            throw error
        }
        if (
            error is java.util.concurrent.CancellationException ||
                cancellation.isAllDownloadsCancelled() ||
                operationRegistry.isNetworkPolicyPaused(songKey) ||
                GlobalDownloadManager.isSongCancelled(songKey)
        ) {
            handleDownloadSongCancellation(
                context = context,
                song = song,
                songKey = songKey,
                effectiveOperationId = effectiveOperationId,
                attemptId = attemptId,
                state = state,
                error = error
            )
        }
        NPLogger.e(
            AUDIO_DOWNLOAD_TAG,
            "下载失败: ${song.name}, songKey=$songKey, operationId=$effectiveOperationId, " +
                "错误: ${error.javaClass.simpleName} - ${error.message}",
            error
        )
        cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)
        progressStore.clearVisibleProgressForSong(
            songKey = songKey,
            expectedAttemptId = attemptId,
            expectedOperationId = effectiveOperationId
        )
        references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
        throw error
    }

    internal suspend fun handleDownloadSongCancellation(
        context: Context,
        song: SongItem,
        songKey: String,
        effectiveOperationId: String,
        attemptId: Long?,
        state: DownloadExecutionAttemptState,
        error: Exception
    ): Nothing {
        val partialSidecarReferences = references.consumePartialSidecarReferences(
            songKey,
            operationId = effectiveOperationId
        )
            ?.retainCreatedOnly()
        NPLogger.d(AUDIO_DOWNLOAD_TAG, "下载已取消: ${song.name}")
        val preserveArtifacts = operationRegistry.isNetworkPolicyPaused(songKey)
        val preserveCancellationArtifacts =
            shouldPreserveWorkingArtifactsAfterCancellation(
                cancellation = error is java.util.concurrent.CancellationException,
                allDownloadsCancelled = cancellation.isAllDownloadsCancelled(),
                songCancelled = GlobalDownloadManager.isSongCancelled(songKey),
                networkPolicyPaused = preserveArtifacts
            )
        val clearFenceOwnsCancellationCleanup = isCancellationCleanupOwnedByClearFence(
            songKey = songKey,
            operationId = effectiveOperationId,
            preserveCancellationArtifacts = preserveCancellationArtifacts
        )
        if (
            !preserveCancellationArtifacts &&
            !clearFenceOwnsCancellationCleanup &&
            shouldRollbackCancelledAudio(state.coreCommitTracker.phase)
        ) {
            if (!state.cancellationCleanupAttempted) {
                state.cancellationCleanupAttempted = true
                val cleanupResult = cleanupCancelledPendingArtifactsWithLease(
                    context = context,
                    songKey = songKey,
                    operationId = effectiveOperationId
                )
                if (cleanupResult.failedCount > 0) {
                    NPLogger.w(
                        AUDIO_DOWNLOAD_TAG,
                        "取消下载 pending 半成品暂未完全清理，保留恢复凭据: " +
                            "song=${song.name}, failed=${cleanupResult.failedCount}"
                    )
                }
            }
            if (state.storedAudio != null || partialSidecarReferences?.isEmpty == false) {
                runCatching {
                    NPLogger.d(
                        AUDIO_DOWNLOAD_TAG,
                        "下载取消后回滚半成品: song=${song.name}, " +
                            "audio=${state.storedAudio?.reference}, " +
                            "sidecars=$partialSidecarReferences"
                    )
                    GlobalDownloadManager.rollbackCancelledDownload(
                        context = context,
                        song = song,
                        storedAudio = state.storedAudio,
                        sidecarReferences = partialSidecarReferences,
                        operationId = effectiveOperationId
                    )
                    state.storedAudio = null
                }.onFailure { rollbackError ->
                    NPLogger.e(
                        AUDIO_DOWNLOAD_TAG,
                        "回滚已取消下载失败: ${song.name}, ${rollbackError.message}",
                        rollbackError
                    )
                }
            }
        }
        if (!preserveCancellationArtifacts) {
            cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)
        }
        progressStore.clearVisibleProgressForSong(
            songKey = songKey,
            expectedAttemptId = attemptId,
            expectedOperationId = effectiveOperationId
        )
        if (!preserveCancellationArtifacts && !clearFenceOwnsCancellationCleanup) {
            clearSongCancelled(songKey)
        }
        references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
        throw java.util.concurrent.CancellationException(
            if (preserveCancellationArtifacts) {
                "Download cancellation deferred for recovery"
            } else {
                "Download cancelled"
            }
        )
    }

    internal suspend fun handleDownloadAttemptFailure(
        context: Context,
        song: SongItem,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        isYouTubeMusic: Boolean,
        state: DownloadExecutionAttemptState,
        error: Exception
    ): DownloadAttemptFailureAction {
        val songKey = song.stableKey()
        if (
            error is DownloadStorageMutationDeferredException ||
                error is DownloadTransferAdmissionDeferredException
        ) {
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
            references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
            throw error
        }
        if (error is RetryableDownloadFailureException) {
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
            references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
            throw error
        }
        val storageFailureKind = classifyDownloadStorageSpaceFailure(error)
        if (storageFailureKind != null) {
            return handleStorageContention(
                context, song, songKey, batchSessionId, attemptId, effectiveOperationId,
                state, error, storageFailureKind
            )
        }
        val preserveArtifacts = operationRegistry.isNetworkPolicyPaused(songKey)
        val preserveCancellationArtifacts =
            shouldPreserveWorkingArtifactsAfterCancellation(
                cancellation = error is java.util.concurrent.CancellationException,
                allDownloadsCancelled = cancellation.isAllDownloadsCancelled(),
                songCancelled = GlobalDownloadManager.isSongCancelled(songKey),
                networkPolicyPaused = preserveArtifacts
            )
        val clearFenceOwnsCancellationCleanup = isCancellationCleanupOwnedByClearFence(
            songKey = songKey,
            operationId = effectiveOperationId,
            preserveCancellationArtifacts = preserveCancellationArtifacts
        )
        if (
            error is java.util.concurrent.CancellationException ||
                cancellation.isAllDownloadsCancelled() ||
                preserveArtifacts ||
                GlobalDownloadManager.isSongCancelled(songKey)
        ) {
            cancelFailedAttempt(
                context, song, songKey, attemptId, effectiveOperationId, state,
                preserveCancellationArtifacts, clearFenceOwnsCancellationCleanup
            )
        }
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
        val retryableFailure = state.storedAudio == null &&
            AudioDownloadTransferPolicy.shouldRetryDownloadFailureForSource(error, isYouTubeMusic)
        if (state.storedAudio == null && state.moveOn(error, fromMod = !retryableFailure && song.isModSong())) {
            // 续传会核对文件指纹，换了地址也不会把两份文件接在一起；内容校验失败的那份则不能留
            val onlyTheUrlIsBad = retryableFailure || error is ChunkRequestIOException
            if (!onlyTheUrlIsBad && cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)) {
                state.tempFile = null
            }
            NPLogger.w(AUDIO_DOWNLOAD_TAG, "当前地址下载失败，换用备用地址: song=${song.name}, operationId=$effectiveOperationId", error)
            return DownloadAttemptFailureAction.RETRY
        }
        val retryAfterMs = SubsonicException.find(error)?.takeIf { it.retryable }
            ?.retryAfterMs?.takeIf { it > 0L }
        if (retryableFailure && retryAfterMs == null && state.attemptNumber < TRANSIENT_DOWNLOAD_MAX_ATTEMPTS) {
            return retryAfterTransientFailure(
                context, song, songKey, batchSessionId, attemptId, effectiveOperationId,
                isYouTubeMusic, state, error
            )
        }
        if (retryableFailure) {
            val partialBytes = resolveWorkingFileBytes(state.tempFile)
            val preservePartial = AudioDownloadTransferPolicy.shouldPreservePartialDownloadForRetry(
                transportKind = state.activeTransportKind,
                existingBytes = partialBytes,
                hasHlsResumeState = hlsResumeStore.has(state.tempFile)
            ) && state.resumeMetadataAvailable
            if (
                !preservePartial &&
                    cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)
            ) {
                state.tempFile = null
            }
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "本次执行内的重试用尽，交给持久队列: song=${song.name}, attempt=${state.attemptNumber}, " +
                    "partialBytes=$partialBytes, preservePartial=$preservePartial, retryAfterMs=$retryAfterMs"
            )
            throw RetryableDownloadFailureException(
                message = "download retry budget exhausted: ${song.name}",
                networkUnavailable = !context.hasConfirmedInternetAccess(),
                cause = error,
                retryAfterMs = retryAfterMs
            )
        }
        if (cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)) {
            state.tempFile = null
        }
        throw error
    }

    private suspend fun handleStorageContention(
        context: Context,
        song: SongItem,
        songKey: String,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        state: DownloadExecutionAttemptState,
        error: Exception,
        storageFailureKind: DownloadStorageSpaceFailureKind
    ): DownloadAttemptFailureAction {
        progressPublisher.publishRetryWaitingProgress(
            songId = song.id,
            songKey = songKey,
            fileName = state.activeWorkingFileName
                ?: ManagedDownloadStorage.buildDisplayBaseName(song),
            bytesRead = resolveWorkingFileBytes(state.tempFile),
            totalBytes = progressStore.currentProgress()
                ?.takeIf { it.songKey == songKey }
                ?.totalBytes
                ?: 0L,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        if (storageFailureKind.isDefinitive) {
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "存储空间不足，将停止全部下载: song=${song.name}, operationId=$effectiveOperationId, kind=$storageFailureKind",
                error
            )
            // 只有已知真实容量耗尽或 Provider 返回 ENOSPC 才进入全局取消，
            // 进程内预留竞争和空间探测失败继续保留工作文件重试
            throw DownloadStorageSpaceDeferredException(
                operationId = effectiveOperationId,
                failureKind = storageFailureKind,
                cancelAllDownloads = true
            )
        }
        if (state.attemptNumber >= TRANSIENT_DOWNLOAD_MAX_ATTEMPTS) {
            // 探测失败和空间预留竞争也必须让出宿主，不能无限占用同一执行槽位
            throw RetryableDownloadFailureException(
                message = "download storage temporarily unavailable: $storageFailureKind",
                networkUnavailable = false,
                cause = error,
                errorCode = "DOWNLOAD_STORAGE_UNAVAILABLE"
            )
        }
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "下载空间检查暂不可用，保留工作文件短暂重试: " +
                "song=${song.name}, operationId=$effectiveOperationId, " +
                "kind=$storageFailureKind, attempt=${state.attemptNumber}",
            error
        )
        retrySignal.waitForRetryOrCancellation(
            context = context,
            songKey = songKey,
            delayMs = STORAGE_SPACE_CONTENTION_RETRY_DELAY_MS,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        state.attemptNumber++
        return DownloadAttemptFailureAction.RETRY
    }

    private suspend fun cancelFailedAttempt(
        context: Context,
        song: SongItem,
        songKey: String,
        attemptId: Long?,
        effectiveOperationId: String,
        state: DownloadExecutionAttemptState,
        preserveCancellationArtifacts: Boolean,
        clearFenceOwnsCancellationCleanup: Boolean
    ): Nothing {
        val partialSidecarReferences = references.consumePartialSidecarReferences(
            songKey,
            operationId = effectiveOperationId
        )
            ?.retainCreatedOnly()
        NPLogger.d(AUDIO_DOWNLOAD_TAG, "下载已取消: ${song.name}")
        if (
            !preserveCancellationArtifacts &&
                !clearFenceOwnsCancellationCleanup &&
                shouldRollbackCancelledAudio(state.coreCommitTracker.phase)
        ) {
            state.cancellationCleanupAttempted = true
            val cleanupResult = cleanupCancelledPendingArtifactsWithLease(
                context = context,
                songKey = songKey,
                operationId = effectiveOperationId
            )
            if (cleanupResult.failedCount > 0) {
                NPLogger.w(
                    AUDIO_DOWNLOAD_TAG,
                    "取消下载 pending 半成品暂未完全清理，保留恢复凭据: " +
                        "song=${song.name}, failed=${cleanupResult.failedCount}"
                )
            }
            if (state.storedAudio != null || partialSidecarReferences?.isEmpty == false) {
                runCatching {
                    NPLogger.d(
                        AUDIO_DOWNLOAD_TAG,
                        "下载取消后回滚半成品: song=${song.name}, " +
                            "audio=${state.storedAudio?.reference}, " +
                            "sidecars=$partialSidecarReferences"
                    )
                    GlobalDownloadManager.rollbackCancelledDownload(
                        context = context,
                        song = song,
                        storedAudio = state.storedAudio,
                        sidecarReferences = partialSidecarReferences,
                        operationId = effectiveOperationId
                    )
                    state.storedAudio = null
                }.onFailure { rollbackError ->
                    NPLogger.e(
                        AUDIO_DOWNLOAD_TAG,
                        "回滚已取消下载失败: ${song.name}, ${rollbackError.message}",
                        rollbackError
                    )
                }
            }
        }
        if (
            !preserveCancellationArtifacts &&
                cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)
        ) {
            state.tempFile = null
        }
        progressStore.clearVisibleProgressForSong(
            songKey = songKey,
            expectedAttemptId = attemptId,
            expectedOperationId = effectiveOperationId
        )
        if (!preserveCancellationArtifacts && !clearFenceOwnsCancellationCleanup) {
            clearSongCancelled(songKey)
        }
        references.clearCompletedAudioReference(songKey, operationId = effectiveOperationId)
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
        throw java.util.concurrent.CancellationException(
            if (preserveCancellationArtifacts) {
                "Download cancellation deferred for recovery"
            } else {
                "Download cancelled"
            }
        )
    }

    private suspend fun retryAfterTransientFailure(
        context: Context,
        song: SongItem,
        songKey: String,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        isYouTubeMusic: Boolean,
        state: DownloadExecutionAttemptState,
        error: Exception
    ): DownloadAttemptFailureAction {
        val partialBytes = resolveWorkingFileBytes(state.tempFile)
        val preservePartial = AudioDownloadTransferPolicy.shouldPreservePartialDownloadForRetry(
            transportKind = state.activeTransportKind,
            existingBytes = partialBytes,
            hasHlsResumeState = hlsResumeStore.has(state.tempFile)
        ) && state.resumeMetadataAvailable
        if (
            !preservePartial &&
                cancellation.deleteWorkingFileUnlessNetworkPolicyPaused(songKey, state.tempFile)
        ) {
            state.tempFile = null
        }
        val retryDelayMs = AudioDownloadTransferPolicy.resolveTransientDownloadRetryDelayMs(state.attemptNumber)
        progressPublisher.publishRetryWaitingProgress(
            songId = song.id,
            songKey = songKey,
            fileName = state.activeWorkingFileName
                ?: ManagedDownloadStorage.buildDisplayBaseName(song),
            bytesRead = if (preservePartial) partialBytes else 0L,
            totalBytes = progressStore.currentProgress()
                ?.takeIf { it.songKey == songKey }
                ?.totalBytes
                ?: 0L,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        if (isYouTubeMusic && AudioDownloadTransferPolicy.shouldRefreshYouTubeDownloadSourceOnFailure(error)) {
            state.forceRefreshYouTubeSource = true
            if (AudioDownloadTransferPolicy.isForbiddenYouTubeDownloadFailure(error)) {
                handleForbiddenYouTubeSource(song, state)
            }
        }
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "下载遇到网络波动，准备重试(${state.attemptNumber}/$TRANSIENT_DOWNLOAD_MAX_ATTEMPTS): " +
                "${song.name}, refreshYouTubeSource=${state.forceRefreshYouTubeSource}, " +
                "transport=${state.activeTransportKind}, partialBytes=$partialBytes, " +
                "preservePartial=$preservePartial, delayMs=$retryDelayMs, " +
                "${error.javaClass.simpleName} - ${error.message}",
            error
        )
        httpClient.evictDownloadConnections()
        retrySignal.waitForRetryOrCancellation(
            context = context,
            songKey = songKey,
            delayMs = retryDelayMs,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        state.attemptNumber++
        return DownloadAttemptFailureAction.RETRY
    }

    private fun handleForbiddenYouTubeSource(song: SongItem, state: DownloadExecutionAttemptState) {
        val rejectedUrl = state.activeYouTubeSourceUrl
        val reported = rejectedUrl != null && runCatching {
            AudioDownloadSourceResolver.reportRejectedYouTubeMusicSource(song, rejectedUrl)
        }.onFailure {
            NPLogger.w(AUDIO_DOWNLOAD_TAG, "上报被拒的 YouTube 来源失败: ${song.name}", it)
        }.getOrDefault(false)
        if (
            AudioDownloadTransferPolicy.shouldAvoidYouTubeDirectAfterForbidden(
                rejectionReported = reported,
                rejectedBefore = state.youTubeSourceRejectedBefore
            )
        ) {
            state.avoidYouTubeDirectSource = true
        }
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "YouTube 直链被拒绝: song=${song.name}, reported=$reported, " +
                "rejectedBefore=${state.youTubeSourceRejectedBefore}, avoidDirect=${state.avoidYouTubeDirectSource}"
        )
        state.youTubeSourceRejectedBefore = true
    }
}
