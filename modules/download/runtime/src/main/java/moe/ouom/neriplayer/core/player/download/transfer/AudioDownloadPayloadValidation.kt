package moe.ouom.neriplayer.core.player.download.transfer

import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import com.kyant.taglib.AudioProperties
import com.kyant.taglib.TagLib
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.commit.readMp4AudioDuration
import moe.ouom.neriplayer.core.download.policy.hasDownloadedAudioDurationMismatch
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType

internal suspend fun verifyDownloadedAudioPayload(
    song: SongItem,
    tempFile: File,
    displayFileName: String,
    payloadSummary: DownloadedPayloadSummary,
    resolvedSource: ResolvedDownloadSource? = null
): Long? {
    currentCoroutineContext().ensureActive()
    // 文件长度是提交前唯一可信的本地事实，传输计数只用于诊断
    val actualBytes = tempFile.length().coerceAtLeast(0L)
    if (actualBytes <= 0L) {
        throw DownloadIntegrityException("DOWNLOAD_INTEGRITY_EMPTY", "下载文件为空: $displayFileName")
    }
    if (payloadSummary.actualBytes > 0L && payloadSummary.actualBytes != actualBytes) {
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "下载计数与工作文件长度不同，以文件长度为准: file=$displayFileName, " +
                "reported=${payloadSummary.actualBytes}, fileBytes=$actualBytes"
        )
    }
    if (!AudioDownloadTransferPolicy.isTransferSizeComplete(payloadSummary.expectedBytes, actualBytes)) {
        throw DownloadIntegrityException(
            "DOWNLOAD_INTEGRITY_SIZE_MISMATCH",
            "下载文件不完整: $displayFileName, $actualBytes/${payloadSummary.expectedBytes}"
        )
    }
    // HLS 已解封装，来源响应长度不能当作最终音频长度
    val sourceContentLength = resolvedSource
        ?.takeIf { it.streamType == YouTubePlayableStreamType.DIRECT }?.contentLength
    if (!AudioDownloadTransferPolicy.isTransferSizeComplete(sourceContentLength, actualBytes)) {
        throw DownloadIntegrityException(
            "DOWNLOAD_INTEGRITY_SIZE_MISMATCH",
            "下载文件长度与来源不符: $displayFileName, $actualBytes/$sourceContentLength"
        )
    }
    NPLogger.d(
        AUDIO_DOWNLOAD_TAG,
        "下载传输校验通过: file=$displayFileName, " +
            "reported=${payloadSummary.actualBytes}, file=$actualBytes, " +
            "expected=${payloadSummary.expectedBytes}"
    )

    val sizeBeforeProbe = tempFile.length().coerceAtLeast(0L)
    val expectedMd5 = resolvedSource?.contentMd5
        ?.takeIf { it.matches(Regex("[a-fA-F0-9]{32}")) }
    if (expectedMd5 != null) {
        val digest = MessageDigest.getInstance("MD5")
        tempFile.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actualMd5 = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualMd5.equals(expectedMd5, ignoreCase = true)) {
            throw DownloadIntegrityException(
                "DOWNLOAD_INTEGRITY_CHECKSUM_MISMATCH",
                "下载音频摘要与来源不符: $displayFileName"
            )
        }
    }
    try {
        val durationMs = probeDownloadedAudioDurationMs(tempFile, displayFileName)
        val expectedDurationMs = resolvedSource?.durationMs?.takeIf { it > 0L } ?: song.durationMs
        if ((expectedDurationMs > 0L || expectedMd5 != null) && (durationMs == null || durationMs <= 0L)) {
            throw DownloadIntegrityException("DOWNLOAD_INTEGRITY_DURATION_UNAVAILABLE", "无法确认下载音频时长")
        }
        // 来源摘要证明完整字节属于本次音源，歌单时长可能属于其它编码或旧版本
        if (expectedMd5 == null && hasDownloadedAudioDurationMismatch(expectedDurationMs, durationMs)) {
            throw DownloadIntegrityException(
                "DOWNLOAD_INTEGRITY_DURATION_MISMATCH",
                "下载音频时长不匹配: expectedMs=$expectedDurationMs, actualMs=$durationMs"
            )
        }
        val sizeAfterProbe = tempFile.length().coerceAtLeast(0L)
        if (sizeAfterProbe != sizeBeforeProbe) {
            throw IOException(
                "下载文件在完整性校验期间发生变化: " +
                    "$sizeBeforeProbe/$sizeAfterProbe"
            )
        }
        currentCoroutineContext().ensureActive()
        NPLogger.d(AUDIO_DOWNLOAD_TAG, "下载音频校验通过: catalogMs=${song.durationMs}, " +
            "sourceMs=${resolvedSource?.durationMs}, actualMs=$durationMs, sourceChecksumVerified=${expectedMd5 != null}")
        return durationMs?.takeIf { it > 0L }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (error is DownloadIntegrityException) throw error
        throw DownloadIntegrityException("DOWNLOAD_INTEGRITY_AUDIO_UNREADABLE", "下载文件校验失败: ${song.name}", error)
    }
}

private suspend fun probeDownloadedAudioDurationMs(tempFile: File, displayFileName: String): Long? {
    val retriever = MediaMetadataRetriever()
    try {
        val platformFailure = openWithPlatformParser(retriever, tempFile)
        if (platformFailure == null &&
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "no"
        ) {
            throw IOException("下载文件不包含音轨: $displayFileName")
        }
        val properties = readContainerAudioProperties(tempFile, displayFileName)
        val containerDurationMs = properties?.length?.toLong()?.takeIf { it > 0L }
        if (platformFailure == null) {
            return containerDurationMs
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
        // 平台无法解析时，容器时长不能证明存在音轨，还需要有效的采样率和声道数
        val hasAudioProperties = properties != null && properties.sampleRate > 0 && properties.channels > 0
        val fallbackDurationMs = containerDurationMs?.takeIf { hasAudioProperties }
            ?: readMp4DurationAfterPlatformFailure(tempFile, platformFailure)
            ?: throw platformFailure
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "平台无法解析下载音频，已由备用解析确认: file=$displayFileName, actualMs=$fallbackDurationMs",
            platformFailure
        )
        return fallbackDurationMs
    } finally {
        runCatching { retriever.release() }
    }
}

private fun openWithPlatformParser(retriever: MediaMetadataRetriever, tempFile: File): Exception? = try {
    retriever.setDataSource(tempFile.absolutePath)
    null
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    error
}

private fun readContainerAudioProperties(tempFile: File, displayFileName: String): AudioProperties? = runCatching {
    ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        TagLib.getAudioProperties(descriptor.dup().detachFd())
    }
}.logFallback(AUDIO_DOWNLOAD_TAG) { "TagLib 读取下载音频时长失败，改用平台解析: $displayFileName" }.getOrNull()

private suspend fun readMp4DurationAfterPlatformFailure(tempFile: File, platformFailure: Exception): Long? = try {
    readMp4AudioDuration(tempFile)
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    platformFailure.addSuppressed(error)
    null
}
