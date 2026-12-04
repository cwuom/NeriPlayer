package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.source.AudioDownloadSourceResolver
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.settings.download.normalized
import moe.ouom.neriplayer.data.settings.download.resolveDownloadAudioQualitySelection
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong

internal class AudioDownloadSongExecution(
    private val cancellation: AudioDownloadCancellation,
    private val references: AudioDownloadReferences,
    private val failure: AudioDownloadAttemptFailure,
    private val attempts: AudioDownloadAttempts,
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val progressStore: AudioDownloadProgressStore,
    private val playbackCoordinator: Lazy<AudioDownloadPlaybackCoordinator>
) {
    internal suspend fun downloadSongOnIo(
        context: Context,
        song: SongItem,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null,
        downloadAudioQuality: DownloadAudioQualitySelection? = null,
        forceFreshTransfer: Boolean = false
    ): ManagedDownloadStorage.StoredEntry? {
        return withContext(Dispatchers.IO) {
            executeDownloadSong(
                context = context,
                song = song,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = operationId,
                downloadAudioQuality = downloadAudioQuality,
                forceFreshTransfer = forceFreshTransfer
            )
        }
    }

    internal suspend fun executeDownloadSong(
        context: Context,
        song: SongItem,
        batchSessionId: Long?,
        attemptId: Long?,
        operationId: String?,
        downloadAudioQuality: DownloadAudioQualitySelection?,
        forceFreshTransfer: Boolean
    ): ManagedDownloadStorage.StoredEntry? {
        val songKey = song.stableKey()
        val effectiveOperationId = operationId?.trim()
            ?.takeIf(String::isNotBlank)
            ?: UUID.randomUUID().toString()
        val traceToken = DownloadOperationTrace.begin(
            operationId = effectiveOperationId,
            attemptId = attemptId
        )
        DownloadOperationTrace.mark(
            traceToken,
            DownloadOperationTracePhase.ENQUEUED
        )
        val state = DownloadExecutionAttemptState()
        // 进入新的真实传输前清掉旧代次的 core 标记，避免取消后复用 operation
        // 时把新下载误当成后台增强任务
        operationRegistry.clearCoreCommitted(effectiveOperationId)
        operationRegistry.beginSongDownloadOperation(songKey, effectiveOperationId, attemptId)
        references.clearPartialSidecarReferences(songKey, operationId = effectiveOperationId)
        try {
            cancellation.ensureSongDownloadNotCancelled(
                songKey = songKey,
                stage = "prepare",
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = effectiveOperationId
            )
            if (LocalSongSupport.isLocalSong(song, context)) {
                NPLogger.d(AUDIO_DOWNLOAD_TAG, "Skip local song download: ${song.name}")
                progressStore.clearVisibleProgressForSong(
                    songKey = songKey,
                    expectedAttemptId = attemptId,
                    expectedOperationId = effectiveOperationId
                )
                return null
            }

            if (!forceFreshTransfer) {
                val cachedAudio = playbackCoordinator.value.findFastCachedManagedDownloadForStart(context, song)
                if (cachedAudio != null) {
                    NPLogger.d(
                        AUDIO_DOWNLOAD_TAG,
                        "${context.getString(CoreCommonR.string.download_file_exists, song.name)}, songKey=$songKey"
                    )
                    progressStore.clearVisibleProgressForSong(
                        songKey = songKey,
                        expectedAttemptId = attemptId,
                        expectedOperationId = effectiveOperationId
                    )
                    // pending 音频尚不在正式索引中，收尾必须接收本次已验证的引用
                    return cachedAudio
                }
            }

            val resolvedDownloadAudioQuality = downloadAudioQuality
                ?.let { quality ->
                    DownloadAudioQualitySelection.normalized(
                        neteaseQuality = quality.neteaseQuality,
                        youtubeQuality = quality.youtubeQuality,
                        biliQuality = quality.biliQuality
                    )
                }
                ?: resolveDownloadAudioQualitySelection(context)
            val isYouTubeMusic = isYouTubeMusicSong(song)
            val isBili = AudioDownloadSourceResolver.isBiliSource(song)
            // 阶段契约由尝试层按 stage = "source_resolved" 和
            // stage = "prepare_working_file" 顺序推进
            // 真实传输前才会调用 clearCompletedAudioReference(songKey)，再进入
            // downloadPayloadForTransport(...) 和 finalizeDownloadedAudio(...)
            // 取消收敛共享 cleanupCancelledPendingArtifactsWithLease(...) 的恢复凭据
            attempts.runDownloadAttempts(
                context = context,
                song = song,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                effectiveOperationId = effectiveOperationId,
                downloadAudioQuality = resolvedDownloadAudioQuality,
                isYouTubeMusic = isYouTubeMusic,
                isBili = isBili,
                state = state
            )
        } catch (error: Exception) {
            failure.handleDownloadSongFailure(
                context = context,
                song = song,
                songKey = songKey,
                effectiveOperationId = effectiveOperationId,
                attemptId = attemptId,
                state = state,
                error = error
            )
        } finally {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.TERMINAL
            )
            progressStore.clearPublished(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = effectiveOperationId
            )
            operationRegistry.endSongDownloadOperation(songKey, effectiveOperationId)
        }
        return state.storedAudio
    }

    suspend fun downloadSong(
        context: Context,
        song: SongItem,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null,
        downloadAudioQuality: DownloadAudioQualitySelection? = null,
        forceFreshTransfer: Boolean = false
    ) {
        downloadSongOnIo(
            context = context,
            song = song,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = operationId,
            downloadAudioQuality = downloadAudioQuality,
            forceFreshTransfer = forceFreshTransfer
        )
    }
}
