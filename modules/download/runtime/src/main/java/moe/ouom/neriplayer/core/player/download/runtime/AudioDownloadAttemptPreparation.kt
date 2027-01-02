package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.io.File
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.naming.boundManagedDownloadFileName
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.DownloadTransportKind
import moe.ouom.neriplayer.core.player.download.PreparedDownloadAttempt
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.source.AudioDownloadSourceResolver
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.core.player.download.transfer.withContentId
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeStreamRequestHeaders
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong
import okhttp3.Request
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.findWorkingFileForResume
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.saveWorkingResumeMetadata

internal class AudioDownloadAttemptPreparation(
    private val cancellation: AudioDownloadCancellation,
    private val progressPublisher: AudioDownloadProgressPublisher,
    private val hlsResumeStore: AudioHlsResumeStore,
    private val sourceResolveSemaphore: Semaphore
) {
    internal suspend fun resolveDownloadSourceForAttempt(
        song: SongItem,
        downloadAudioQuality: DownloadAudioQualitySelection,
        isYouTubeMusic: Boolean,
        isBili: Boolean,
        state: DownloadExecutionAttemptState,
        followsPlayback: Boolean = false
    ): ResolvedDownloadSource? {
        state.takeSpareSource()?.let { return it }
        return sourceResolveSemaphore.withPermit {
            when {
                song.isServerSong() -> AudioDownloadSourceResolver.resolveServer(song)
                song.isModSong() -> resolveModSong(
                    song, downloadAudioQuality.neteaseQuality,
                    use = if (followsPlayback) ModQualityUse.Stream else ModQualityUse.Download, rejected = state.rejectedUrl,
                    chosen = downloadAudioQuality.modQualities[ModSongRef.from(song)?.modId]
                )
                isYouTubeMusic -> AudioDownloadSourceResolver.resolveYouTubeMusic(
                    song = song,
                    preferredQuality = downloadAudioQuality.youtubeQuality,
                    forceRefresh = state.forceRefreshYouTubeSource,
                    avoidDirect = state.avoidYouTubeDirectSource
                )
                isBili -> AudioDownloadSourceResolver.resolveBili(
                    song = song,
                    preferredQuality = downloadAudioQuality.biliQuality
                )
                else -> resolvePlatformSongWithMods(
                    song, downloadAudioQuality.neteaseQuality,
                    alternate = { resolveNeteaseReplacement(song, downloadAudioQuality.biliQuality) }
                ) {
                    AudioDownloadSourceResolver.resolveNetease(
                        songId = song.id,
                        preferredQuality = downloadAudioQuality.neteaseQuality
                    )
                }
            }
        }
    }

    internal suspend fun prepareDownloadAttempt(
        context: Context,
        song: SongItem,
        resolved: ResolvedDownloadSource,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        state: DownloadExecutionAttemptState
    ): PreparedDownloadAttempt {
        val songKey = song.stableKey()
        val workingSong = if (
            song.durationMs == 0L &&
                resolved.durationMs != null &&
                resolved.durationMs > 0L
        ) {
            song.copy(durationMs = resolved.durationMs)
        } else {
            song
        }
        val url = resolved.url
        val mime = resolved.mimeType
        val extGuess = resolved.fileExtensionHint
        val ext = when {
            song.isServerSong() && !extGuess.isNullOrBlank() -> extGuess
            resolved.streamType == YouTubePlayableStreamType.HLS ->
                resolved.fileExtensionHint ?: "aac"
            !mime.isNullOrBlank() -> AudioDownloadSourceResolver.mimeToExt(mime)
            else -> AudioDownloadSourceResolver.extFromUrl(url) ?: extGuess
        }
        val baseName = ManagedDownloadStorage.buildDisplayBaseName(song)
        val fileName = boundManagedDownloadFileName(
            if (ext.isNullOrBlank()) baseName else "$baseName.$ext"
        )
        resolved.contentLength?.let { sourceExpectedBytes ->
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "下载来源长度提示: file=$fileName, sourceExpected=$sourceExpectedBytes"
            )
        }
        val request = buildDownloadRequest(song, resolved).withContentId(resolved.contentId)
        val transportKind = AudioDownloadTransferPolicy.resolveDownloadTransportKind(
            streamType = resolved.streamType,
            request = request
        )
        progressPublisher.publishStageProgress(
            songId = workingSong.id,
            songKey = songKey,
            fileName = fileName,
            stage = DownloadStage.PREPARING_STORAGE,
            attemptId = attemptId,
            operationId = effectiveOperationId,
            bytesRead = resolveWorkingFileBytes(state.tempFile),
            totalBytes = resolved.contentLength ?: 0L
        )
        if (state.tempFile == null) {
            state.tempFile = findWorkingFileForResume(
                context = context,
                songKey = songKey
            )
            state.tempFile?.let { file ->
                NPLogger.d(
                    AUDIO_DOWNLOAD_TAG,
                    "复用 operation staging 断点: song=${workingSong.name}, file=${file.name}"
                )
            }
        }
        val workingFile = prepareWorkingFile(
            context, songKey, workingSong, fileName, transportKind,
            batchSessionId, attemptId, effectiveOperationId, state
        )
        reconcileWorkingFileWithDurableCheckpoint(
            context = context,
            songKey = songKey,
            workingFile = workingFile,
            transportKind = transportKind,
            operationId = effectiveOperationId,
            attemptId = attemptId,
            batchSessionId = batchSessionId
        )
        NPLogger.d(
            AUDIO_DOWNLOAD_TAG,
            "下载来源已确定: song=${song.name}, songKey=$songKey, operationId=$effectiveOperationId, " +
                "attempt=${state.attemptNumber}, transport=$transportKind, mime=$mime, file=$fileName, " +
                "resumeBytes=${resolveWorkingFileBytes(workingFile)}, source=${playbackLogReference(url)}"
        )
        return PreparedDownloadAttempt(
            resolved = resolved,
            workingSong = workingSong,
            request = request,
            transportKind = transportKind,
            fileName = fileName,
            mimeType = mime,
            workingFile = workingFile
        )
    }

    internal suspend fun reconcileWorkingFileWithDurableCheckpoint(
        context: Context,
        songKey: String,
        workingFile: File,
        transportKind: DownloadTransportKind,
        operationId: String,
        attemptId: Long?,
        batchSessionId: Long?
    ) {
        // HLS 已经有带摘要的分段检查点，不能让普通字节检查点覆盖它
        if (transportKind == DownloadTransportKind.HLS || attemptId == null) {
            return
        }
        val checkpoint = DownloadExecutionRoomStore.readProgressCheckpoint(
            context = context.applicationContext,
            operationId = operationId,
            stableKey = songKey,
            attemptId = attemptId
        ) ?: return
        val safeBytes = checkpoint.bytesWritten.coerceAtLeast(0L)
        val fileBytes = resolveWorkingFileBytes(workingFile)
        if (fileBytes <= safeBytes) {
            return
        }
        cancellation.withNetworkPolicyMutationPermit(
            songKey = songKey,
            stage = "truncate_to_durable_checkpoint",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = operationId
        ) {
            hlsResumeStore.truncate(workingFile, safeBytes)
        }
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "工作文件尾部超过安全检查点，已截断后续传: " +
                "file=${workingFile.name}, disk=$fileBytes, safe=$safeBytes, " +
                "operationId=$operationId"
        )
    }

    private fun prepareWorkingFile(
        context: Context,
        songKey: String,
        workingSong: SongItem,
        fileName: String,
        transportKind: DownloadTransportKind,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        state: DownloadExecutionAttemptState
    ): File {
        return cancellation.withNetworkPolicyMutationPermit(
            songKey = songKey,
            stage = "prepare_working_file",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = effectiveOperationId
        ) {
            if (
                state.tempFile == null ||
                    (state.activeWorkingFileName != null &&
                        state.activeWorkingFileName != fileName) ||
                    (state.activeTransportKind != null &&
                        state.activeTransportKind != transportKind)
            ) {
                cancellation.deleteWorkingFile(state.tempFile)
                state.tempFile = ManagedDownloadStorage.createWorkingFile(
                    context = context,
                    songKey = songKey,
                    fileName = fileName,
                    operationId = effectiveOperationId
                )
            }
            state.activeWorkingFileName = fileName
            state.activeTransportKind = transportKind
            val currentWorkingFile = requireNotNull(state.tempFile)
            state.resumeMetadataAvailable = saveWorkingResumeMetadata(
                workingFile = currentWorkingFile,
                song = workingSong,
                operationId = effectiveOperationId
            )
            if (!state.resumeMetadataAvailable) {
                NPLogger.w(
                    AUDIO_DOWNLOAD_TAG,
                    "续传元数据不可用，当前下载继续但不宣称可无损恢复: " +
                        "file=${currentWorkingFile.name}, operationId=$effectiveOperationId"
                )
            }
            currentWorkingFile
        }
    }
}

/** 换成 B 站音源的网易云歌曲也要带 B 站的请求头，否则服务器会拒绝 */
internal fun buildDownloadRequest(
    song: SongItem,
    source: ResolvedDownloadSource,
    credentials: () -> DownloadCredentials = { DownloadHosts.credentials }
): Request {
    val url = source.url
    return when {
        source.fromBili || AudioDownloadSourceResolver.isBiliSource(song) -> {
            buildBiliAudioDownloadRequest(url, credentials().biliCookies())
        }
        isYouTubeMusicSong(song) -> {
            val auth = credentials().youtubeAuth().normalized()
            Request.Builder().url(url).apply {
                auth.buildYouTubeStreamRequestHeaders(
                    refererOrigin = auth.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
                    streamUrl = url
                ).forEach { (name, value) -> header(name, value) }
            }.build()
        }
        else -> Request.Builder().url(url).build()
    }
}
