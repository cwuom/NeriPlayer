package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.CoreCommittedAudio
import moe.ouom.neriplayer.core.player.download.DownloadCoreCommitTracker
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.playback.coreCommittedSeedMetadataJson
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.core.player.download.transfer.verifyDownloadedAudioPayload
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.execution.DownloadCoreCommitPhase
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.working.ManagedDownloadWorkingStore

internal suspend fun buildCorePendingMetadata(
    context: Context,
    song: SongItem,
    audioTargetName: String,
    operationId: String,
    verifiedAudioDurationMs: Long? = null
): String {
    val libraryId = ManagedDownloadStorage.ensureManagedLibraryManifest(context)
    val rootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
    val nowMs = System.currentTimeMillis()
    val identity = song.identity()
    val stableKey = song.stableKey()
    val metadata = DownloadedAudioMetadata(
        stableKey = stableKey,
        songId = song.id,
        identityAlbum = identity.album,
        album = song.album,
        name = song.name,
        subtitle = song.subtitle,
        artist = song.artist,
        coverUrl = song.coverUrl,
        matchedLyric = song.matchedLyric,
        matchedTranslatedLyric = song.matchedTranslatedLyric,
        matchedRomanizedLyric = song.matchedRomanizedLyric,
        matchedLyricSource = song.matchedLyricSource?.name,
        matchedSongId = song.matchedSongId,
        userLyricOffsetMs = song.userLyricOffsetMs,
        customCoverUrl = song.customCoverUrl,
        customName = song.customName,
        customArtist = song.customArtist,
        originalName = song.originalName,
        originalArtist = song.originalArtist,
        originalCoverUrl = song.originalCoverUrl,
        originalLyric = song.originalLyric,
        originalTranslatedLyric = song.originalTranslatedLyric,
        originalRomanizedLyric = song.originalRomanizedLyric,
        mediaUri = identity.mediaUri ?: song.mediaUri,
        channelId = song.channelId,
        audioId = song.audioId,
        subAudioId = song.subAudioId,
        youtubeContentLabel = song.youtubeContentLabel,
        playlistContextId = song.playlistContextId,
        durationMs = song.durationMs,
        verifiedAudioDurationMs = verifiedAudioDurationMs,
        downloadTimeMs = nowMs,
        downloadFinalized = false,
        createdAtMs = nowMs,
        createdAtSource = "CORE_COMMIT",
        artifactId = "managed:$libraryId:$stableKey",
        operationId = operationId,
        artifactState = "COMMITTING",
        audioFileName = audioTargetName,
        libraryId = libraryId,
        libraryAddedAtMs = nowMs
    )
    return ManagedDownloadStorageJsonCodec.downloadedAudioMetadataToJson(metadata).apply {
        put("rootKey", rootKey)
    }.toString()
}

internal class AudioDownloadCoreCommit(
    private val cancellation: AudioDownloadCancellation,
    private val progressPublisher: AudioDownloadProgressPublisher,
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val hlsResumeStore: AudioHlsResumeStore
) {
    internal suspend fun finalizeDownloadedAudio(
        context: Context,
        songKey: String,
        workingSong: SongItem,
        fileName: String,
        mimeType: String?,
        workingFile: File,
        payloadSummary: DownloadedPayloadSummary,
        effectiveOperationId: String,
        batchSessionId: Long?,
        attemptId: Long?,
        coreCommitTracker: DownloadCoreCommitTracker,
        resolvedSource: ResolvedDownloadSource? = null
    ): CoreCommittedAudio {
        progressPublisher.publishStageProgress(
            songId = workingSong.id,
            songKey = songKey,
            fileName = fileName,
            stage = DownloadStage.VERIFYING_AUDIO,
            attemptId = attemptId,
            operationId = effectiveOperationId,
            bytesRead = workingFile.length().coerceAtLeast(0L),
            totalBytes = payloadSummary.expectedBytes ?: workingFile.length().coerceAtLeast(0L)
        )
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "audio_finalize_prepare",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        val verifiedAudioDurationMs = verifyDownloadedAudioPayload(
            song = workingSong,
            tempFile = workingFile,
            displayFileName = fileName,
            payloadSummary = payloadSummary,
            resolvedSource = resolvedSource
        )
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "audio_verified",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        val directoryCommitLease =
            ManagedDownloadDirectoryMutationFence.acquireCommitLeaseOrNull(
                context = context,
                operationId = effectiveOperationId
            ) ?: throw DownloadStorageMutationDeferredException(effectiveOperationId)
        try {
            return commitVerifiedAudio(
                context, songKey, workingSong, fileName, mimeType, workingFile,
                payloadSummary, effectiveOperationId, batchSessionId, attemptId,
                coreCommitTracker, verifiedAudioDurationMs
            )
        } finally {
            directoryCommitLease.close()
        }
    }

    private suspend fun recordCoreCommit(
        context: Context,
        songKey: String,
        workingSong: SongItem,
        fileName: String,
        workingFile: File,
        effectiveOperationId: String,
        attemptId: Long?,
        coreCommitTracker: DownloadCoreCommitTracker,
        committedAudio: StoredEntry,
        transferredBytes: Long
    ): CoreCommittedAudio {
        coreCommitTracker.phase = DownloadCoreCommitPhase.CORE_COMMITTED
        val coreMarkerOwned = operationRegistry.markCoreCommittedIfOwned(
            songKey = songKey,
            operationId = effectiveOperationId,
            attemptId = attemptId
        )
        if (!coreMarkerOwned) {
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "core 提交后发现 operation 引用已被撤销，不重新打开宿主保护: " +
                    "song=${workingSong.name}, operationId=$effectiveOperationId"
            )
        }
        val coreOperationMarked = try {
            DownloadExecutionRoomStore.markCoreCommitted(
                context = context,
                operationId = effectiveOperationId
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "写入下载 operation core commit 阶段失败: ${error.message}",
                error
            )
            false
        }
        if (!coreOperationMarked) {
            NPLogger.w(
                AUDIO_DOWNLOAD_TAG,
                "pending metadata 已提交但 operation journal 未确认，" +
                    "保留音频等待收尾恢复: operationId=$effectiveOperationId"
            )
        } else {
            // 只有目标写入成功且 durable operation 已确认后才删除 HLS 断点
            hlsResumeStore.clear(workingFile)
        }
        if (committedAudio.isPendingAudioWrite) {
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "音频 core 已提交，交由发布阶段提升为正式文件: " +
                    "song=${workingSong.name}, file=${committedAudio.name}"
            )
        }
        if (coreOperationMarked) {
            ManagedDownloadWorkingStore.deleteCommittedWorkingMetadata(workingFile, effectiveOperationId)
        }
        progressPublisher.publishStageProgress(
            songId = workingSong.id,
            songKey = songKey,
            fileName = fileName,
            stage = DownloadStage.ASSETS_ENRICHING,
            attemptId = attemptId,
            operationId = effectiveOperationId,
            bytesRead = transferredBytes,
            totalBytes = transferredBytes
        )
        return CoreCommittedAudio(
            audio = committedAudio,
            transferredBytes = transferredBytes,
            operationCoreCommitted = coreOperationMarked
        )
    }

    private suspend fun commitVerifiedAudio(
        context: Context,
        songKey: String,
        workingSong: SongItem,
        fileName: String,
        mimeType: String?,
        workingFile: File,
        payloadSummary: DownloadedPayloadSummary,
        effectiveOperationId: String,
        batchSessionId: Long?,
        attemptId: Long?,
        coreCommitTracker: DownloadCoreCommitTracker,
        verifiedAudioDurationMs: Long?
    ): CoreCommittedAudio {
        val bytesBeforeMetadata = workingFile.length().coerceAtLeast(0L)
        val pendingMetadata = buildCorePendingMetadata(
            context = context,
            song = workingSong,
            audioTargetName = fileName,
            operationId = effectiveOperationId,
            verifiedAudioDurationMs = verifiedAudioDurationMs
        )
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "audio_pending_metadata",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        // 保存入口先预留实际名称再写 pending 凭据，避免同展示名的另一首歌覆盖身份

        val bytesAtCommit = workingFile.length().coerceAtLeast(0L)
        val commitExpectedBytes = AudioDownloadTransferPolicy.resolveAudioCommitExpectedSize(
            transferExpectedBytes = payloadSummary.expectedBytes,
            bytesBeforeMetadata = bytesBeforeMetadata,
            bytesAtCommit = bytesAtCommit
        )
        NPLogger.d(
            AUDIO_DOWNLOAD_TAG,
            "音频提交长度诊断: file=$fileName, " +
                "transferReported=${payloadSummary.actualBytes}, " +
                "transferFile=$bytesBeforeMetadata, " +
                "transferExpected=${payloadSummary.expectedBytes}, " +
                "taggedFile=$bytesAtCommit, " +
                "commitExpected=$commitExpectedBytes"
        )

        val transferredBytes = workingFile.length().coerceAtLeast(0L)
        progressPublisher.publishStageProgress(
            songId = workingSong.id,
            songKey = workingSong.stableKey(),
            fileName = fileName,
            stage = DownloadStage.COMMITTING_CORE,
            attemptId = attemptId,
            operationId = effectiveOperationId,
            bytesRead = transferredBytes,
            totalBytes = transferredBytes
        )
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "audio_commit",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        )
        coreCommitTracker.phase = DownloadCoreCommitPhase.COMMITTING
        val committingMarked = try {
            DownloadExecutionRoomStore.markCommitting(
                context = context,
                operationId = effectiveOperationId
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw IOException(
                "无法确认下载 operation 的提交所有权",
                error
            )
        }
        if (!committingMarked) {
            throw java.util.concurrent.CancellationException(
                "下载 operation 已失去提交所有权"
            )
        }
        // 待提交音频由可恢复写入器在完整校验后一次性显现。把核心状态
        // 作为种子元数据同步写入，进程在收尾回调前退出时仍能安全恢复首播
        val coreCommittedSeedMetadata = coreCommittedSeedMetadataJson(pendingMetadata)
        val committedAudio = withContext(NonCancellable) {
            ManagedDownloadStorage.saveAudioFromTemp(
                context = context,
                fileName = fileName,
                tempFile = workingFile,
                mimeType = mimeType,
                expectedSizeBytes = commitExpectedBytes,
                transferSizeVerified = true,
                seedMetadataJson = coreCommittedSeedMetadata,
                pendingMetadataJson = pendingMetadata
            )
        }
        return recordCoreCommit(
            context, songKey, workingSong, fileName, workingFile, effectiveOperationId,
            attemptId, coreCommitTracker, committedAudio, transferredBytes
        )
    }
}
