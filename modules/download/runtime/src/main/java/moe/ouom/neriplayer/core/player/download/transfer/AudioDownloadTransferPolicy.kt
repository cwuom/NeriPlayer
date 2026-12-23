package moe.ouom.neriplayer.core.player.download.transfer

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.policy.size.ManagedDownloadSizePolicy
import moe.ouom.neriplayer.core.download.resource.watchdog.DownloadTransferStalledException
import moe.ouom.neriplayer.core.player.download.DownloadTransportKind
import moe.ouom.neriplayer.core.player.download.YouTubeDownloadResolveAttempt
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.network.range.ChunkRequestIOException
import moe.ouom.neriplayer.network.range.ResumableHttpRangeSupport
import moe.ouom.neriplayer.platform.bilibili.api.stream.isBiliStreamHost
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.youtube.api.transport.isYouTubeGoogleVideoHost
import moe.ouom.neriplayer.platform.youtube.api.transport.range.YouTubeGoogleVideoRangeSupport
import okhttp3.Request
import moe.ouom.neriplayer.core.download.WorkingResumeFingerprint
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.updateWorkingResumeFingerprint

/** 来源给文件的编号跟着请求走，传输和续传都不用多传一个参数 */
@JvmInline
internal value class DownloadContentId(val value: String)

internal fun Request.withContentId(id: String?): Request =
    if (id == null) this else newBuilder().tag(DownloadContentId::class.java, DownloadContentId(id)).build()

internal val Request.contentId: String? get() = tag(DownloadContentId::class.java)?.value

internal class DownloadRangeRestartRequiredException(
    cause: Throwable? = null
) : IOException("HTTP 416 requires a clean transfer restart", cause)

/**
 * 音频下载的传输选择、续传校验和失败分类
 *
 * 这里不持有下载任务状态，只负责可复用的边界规则，便于测试和并行执行
 */
internal object AudioDownloadTransferPolicy {
    private const val TAG = "NERI-Downloader"
    private const val YOUTUBE_DOWNLOAD_SHARED_DIRECT_RESOLVE_TIMEOUT_MS = 3_500L
    private const val YOUTUBE_DOWNLOAD_FRESH_DIRECT_RESOLVE_TIMEOUT_MS = 18_000L
    private const val YOUTUBE_DOWNLOAD_SHARED_PLAYABLE_RESOLVE_TIMEOUT_MS = 6_000L
    private const val YOUTUBE_DOWNLOAD_FRESH_PLAYABLE_RESOLVE_TIMEOUT_MS = 18_000L

    internal fun buildCoverDownloadCandidateUrls(song: SongItem): List<String> {
        return listOf(
            song.displayCoverUrl(),
            song.coverUrl,
            song.originalCoverUrl,
            song.customCoverUrl
        ).mapNotNull { candidate ->
            candidate
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.takeIf(::isNetworkCoverUrl)
        }.distinct()
    }

    private fun isNetworkCoverUrl(url: String): Boolean {
        return url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
    }

    internal fun isTransferSizeComplete(expectedBytes: Long?, actualBytes: Long): Boolean {
        val expectedSize = expectedBytes?.takeIf { it > 0L }
        if (expectedSize != null && actualBytes < expectedSize) {
            return false
        }
        return ManagedDownloadSizePolicy.isTransferSizeComplete(
            expectedSizeBytes = expectedSize,
            actualSizeBytes = actualBytes
        )
    }

    /**
     * 原始传输长度只适用于 TagLib 修改前的文件
     */
    internal fun resolveAudioCommitExpectedSize(
        transferExpectedBytes: Long?,
        bytesBeforeMetadata: Long,
        bytesAtCommit: Long
    ): Long? {
        val expectedBytes = transferExpectedBytes?.takeIf { it > 0L } ?: return null
        return expectedBytes.takeIf { bytesBeforeMetadata == bytesAtCommit }
    }

    internal fun resolveDownloadTransportKind(
        streamType: YouTubePlayableStreamType,
        request: Request
    ): DownloadTransportKind {
        if (streamType == YouTubePlayableStreamType.HLS) {
            return DownloadTransportKind.HLS
        }
        val headers = request.headers.names().associateWith { headerName ->
            request.header(headerName).orEmpty()
        }
        return if (
            YouTubeGoogleVideoRangeSupport.shouldUseChunkedRangeForDownload(request) &&
            !ResumableHttpRangeSupport.hasExplicitRangeHeader(headers)
        ) {
            DownloadTransportKind.CHUNKED_RANGE
        } else {
            DownloadTransportKind.DIRECT
        }
    }

    internal fun buildResumeRangeHeader(completedBytes: Long): String? {
        return completedBytes
            .takeIf { it > 0L }
            ?.let { "bytes=$it-" }
    }

    internal fun resolveResumeValidatorHeader(
        fingerprint: WorkingResumeFingerprint?
    ): String? {
        return fingerprint?.etag?.trim()?.takeIf(::isStrongEtag)
    }

    internal fun hasStrongResponseEtag(headers: Map<String, List<String>>): Boolean {
        return responseHeaderValue(headers, "ETag")?.let(::isStrongEtag) == true
    }

    /**
     * googlevideo 的媒体响应从不带 ETag，但签名直链里的 lmt 和 clen 已经钉住了媒体版本和长度，
     * 带这两个参数的直链可以把多个 Range 响应拼成一个文件
     */
    internal fun signedGoogleVideoTotalBytes(requestUrl: String): Long? {
        if (!YouTubeGoogleVideoRangeSupport.shouldUseChunkedRangeForDownload(requestUrl)) {
            return null
        }
        queryParameter(requestUrl, "lmt")?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return queryParameter(requestUrl, "clen")?.toLongOrNull()?.takeIf { it > 0L }
    }

    /** 已有前缀能否续传：强 ETag，或同一媒体版本的 googlevideo 签名直链 */
    internal fun hasResumeValidator(
        requestUrl: String,
        fingerprint: WorkingResumeFingerprint?,
        contentId: String? = null
    ): Boolean {
        if (!resolveResumeValidatorHeader(fingerprint).isNullOrBlank() || isSameContent(fingerprint, contentId)) {
            return true
        }
        return fingerprint != null && isSameSignedGoogleVideoVersion(fingerprint, requestUrl)
    }

    private fun isSameSignedGoogleVideoVersion(
        fingerprint: WorkingResumeFingerprint,
        requestUrl: String
    ): Boolean {
        val recordedUrl = fingerprint.sourceUrl?.trim()?.takeIf(String::isNotBlank) ?: return false
        val total = signedGoogleVideoTotalBytes(requestUrl) ?: return false
        return signedGoogleVideoTotalBytes(recordedUrl) == total &&
            fingerprint.expectedContentLength == total &&
            GOOGLE_VIDEO_VERSION_KEYS.all { key ->
                queryParameter(recordedUrl, key) == queryParameter(requestUrl, key)
            }
    }

    private fun queryParameter(url: String, name: String): String? {
        val rawQuery = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return null
        return rawQuery.split('&').firstNotNullOfOrNull { part ->
            part.takeIf { it.substringBefore('=') == name }?.substringAfter('=', "")
        }?.takeIf(String::isNotBlank)
    }

    internal fun buildSingleResponseRequest(request: Request): Request {
        return request.newBuilder()
            .removeHeader("Range")
            .removeHeader("If-Range")
            .header("Accept-Encoding", "identity")
            .build()
    }

    private fun isStrongEtag(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.length >= 2 &&
            !trimmed.startsWith("W/", ignoreCase = true) &&
            trimmed.startsWith('"') &&
            trimmed.endsWith('"')
    }

    /** 来源说是同一个文件。总长度也记着，接上以后还要对得上 */
    private fun isSameContent(fingerprint: WorkingResumeFingerprint?, contentId: String?): Boolean =
        contentId != null && fingerprint?.contentId == contentId && fingerprint.expectedContentLength != null

    internal fun shouldDiscardWorkingFileForResume(
        requestUrl: String,
        fingerprint: WorkingResumeFingerprint?,
        contentId: String? = null
    ): Boolean {
        if (isSameContent(fingerprint, contentId)) return false
        val recordedUrl = fingerprint?.sourceUrl
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: return false
        val currentUrl = requestUrl.trim()
        if (recordedUrl == currentUrl) {
            return false
        }
        // ETag 只校验同一资源的表示，不能证明不同地址的内容相同
        val recordedKey = resumeResourceKey(recordedUrl) ?: return true
        val currentKey = resumeResourceKey(currentUrl) ?: return true
        return recordedKey != currentKey
    }

    private fun resumeResourceKey(url: String): String? {
        return runCatching {
            val uri = java.net.URI(url)
            val host = uri.host ?: return null
            val volatileQueryKeys = when {
                isYouTubeGoogleVideoHost(host) -> setOf(
                    "alr", "expire", "expires", "lsig", "n", "sig", "signature", "sp", "st", "token"
                )
                isBiliStreamHost(host) -> setOf("deadline", "upsig", "wstime", "wssecret", "token")
                else -> emptySet()
            }
            val query = uri.rawQuery
                ?.split('&')
                ?.mapNotNull { part ->
                    val key = part.substringBefore('=').lowercase()
                    part.takeIf { key.isNotBlank() && key !in volatileQueryKeys }
                }
                ?.sorted()
                ?.joinToString("&")
                ?.takeIf(String::isNotBlank)
            buildString {
                append(uri.scheme.orEmpty().lowercase())
                append("://")
                append(uri.rawAuthority.orEmpty().lowercase())
                append(uri.rawPath.orEmpty())
                if (query != null) {
                    append('?')
                    append(query)
                }
            }
        }.getOrNull()
    }

    internal fun buildResumeRequest(
        request: Request,
        completedBytes: Long,
        fingerprint: WorkingResumeFingerprint?
    ): Request {
        val resumeRangeHeader = buildResumeRangeHeader(completedBytes) ?: return request
        // 编号已经说明是同一个文件，换了服务器以后旧的 ETag 反而对不上
        val moved = isSameContent(fingerprint, request.contentId) && fingerprint?.sourceUrl != request.url.toString()
        val validator = resolveResumeValidatorHeader(fingerprint).takeUnless { moved }
        return request.newBuilder()
            .header("Range", resumeRangeHeader)
            .header("Accept-Encoding", "identity")
            .removeHeader("If-Range")
            .apply {
                if (!validator.isNullOrBlank()) {
                    header("If-Range", validator)
                }
            }
            .build()
    }

    internal fun buildChunkResumeRequest(
        request: Request,
        start: Long,
        length: Long,
        fingerprint: WorkingResumeFingerprint?
    ): Request {
        val validator = resolveResumeValidatorHeader(fingerprint)
        return YouTubeGoogleVideoRangeSupport.buildChunkedRequest(
            request = request,
            start = start,
            length = length
        ).newBuilder()
            .header("Accept-Encoding", "identity")
            .removeHeader("If-Range")
            .apply {
                if (start > 0L && !validator.isNullOrBlank()) {
                    header("If-Range", validator)
                }
            }
            .build()
    }

    internal fun resolveLatestResumeFingerprint(
        fallback: WorkingResumeFingerprint?,
        latest: WorkingResumeFingerprint?
    ): WorkingResumeFingerprint? {
        return latest ?: fallback
    }

    internal fun parseContentRange(headers: Map<String, List<String>>): ParsedContentRange? {
        val value = responseHeaderValue(headers, "Content-Range") ?: return null
        val match = Regex("""^bytes\s+(\d+)-(\d+)/(\d+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(value.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start < 0L || end < start || total <= end) {
            return null
        }
        return ParsedContentRange(start = start, end = end, total = total)
    }

    internal fun parseUnsatisfiedContentRangeTotal(headers: Map<String, List<String>>): Long? {
        val value = responseHeaderValue(headers, "Content-Range") ?: return null
        val match = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(value.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()?.takeIf { it >= 0L }
    }

    internal fun isExactRangeEnd(
        headers: Map<String, List<String>>,
        resumedBytes: Long
    ): Boolean {
        return resumedBytes >= 0L && parseUnsatisfiedContentRangeTotal(headers) == resumedBytes
    }

    internal fun validatePartialContentRange(
        headers: Map<String, List<String>>,
        expectedStart: Long,
        bodyLength: Long? = null
    ): ParsedContentRange {
        val range = parseContentRange(headers)
            ?: throw IOException("缺少或非法 Content-Range")
        if (range.start != expectedStart) {
            throw IOException(
                "续传偏移不匹配: expected=$expectedStart, actual=${range.start}"
            )
        }
        if (bodyLength != null && bodyLength >= 0L && bodyLength != range.length) {
            throw IOException(
                "Content-Range 长度不匹配: expected=${range.length}, actual=$bodyLength"
            )
        }
        return range
    }

    internal fun isResumeResponseCompatible(
        fingerprint: WorkingResumeFingerprint?,
        headers: Map<String, List<String>>,
        totalBytes: Long,
        contentId: String? = null
    ): Boolean {
        if (isSameContent(fingerprint, contentId)) return fingerprint?.expectedContentLength == totalBytes
        val expectedEtag = fingerprint?.etag?.trim()?.takeIf(::isStrongEtag) ?: return false
        val actualEtag = responseHeaderValue(headers, "ETag")
            ?.trim()
            ?.takeIf(::isStrongEtag)
            ?: return false
        if (expectedEtag != actualEtag) {
            return false
        }
        val expectedTotal = fingerprint.expectedContentLength?.takeIf { it > 0L }
        return expectedTotal == null || expectedTotal == totalBytes
    }

    internal fun responseHeaderValue(
        headers: Map<String, List<String>>,
        name: String
    ): String? {
        return headers.entries.firstOrNull { (key, _) ->
            key.equals(name, ignoreCase = true)
        }?.value?.firstOrNull()?.takeIf(String::isNotBlank)
    }

    /** 续传重置删除工作文件时会顺带删掉空的 operation 暂存目录，重新打开前要补回 */
    internal fun openWorkingFileOutput(destFile: File, append: Boolean): FileOutputStream {
        destFile.parentFile?.mkdirs()
        return FileOutputStream(destFile, append)
    }

    internal fun updateWorkingResumeFingerprint(
        destFile: File,
        requestUrl: String,
        headers: Map<String, List<String>>,
        expectedContentLength: Long?,
        contentId: String? = null
    ): Boolean {
        return runCatching {
            updateWorkingResumeFingerprint(
                workingFile = destFile,
                fingerprint = WorkingResumeFingerprint(
                    sourceUrl = requestUrl,
                    etag = responseHeaderValue(headers, "ETag"),
                    lastModified = responseHeaderValue(headers, "Last-Modified"),
                    expectedContentLength = expectedContentLength?.takeIf { it > 0L },
                    contentId = contentId
                )
            )
        }.onFailure { error ->
            NPLogger.e(TAG, "写入续传指纹失败，后续续传将退化为整文件重下: ${destFile.name}", error)
        }.getOrDefault(false)
    }

    internal fun resolveResponseExpectedBytes(
        requestUrl: String,
        headers: Map<String, List<String>>,
        bodyLength: Long,
        resumedBytes: Long,
        isPartialResponse: Boolean
    ): Long? {
        val contentRangeValue = responseHeaderValue(headers, "Content-Range")
        if (contentRangeValue != null) {
            return parseContentRange(headers)?.total
                ?: parseUnsatisfiedContentRangeTotal(headers)
        }
        if (bodyLength > 0L) {
            return if (isPartialResponse) {
                bodyLength + resumedBytes.coerceAtLeast(0L)
            } else {
                bodyLength
            }
        }

        if (YouTubeGoogleVideoRangeSupport.shouldUseChunkedRangeForDownload(requestUrl)) {
            return YouTubeGoogleVideoRangeSupport.resolveTotalContentLength(
                requestUrl,
                headers
            )?.takeIf { it > 0L }
        }
        return null
    }

    internal fun shouldPreservePartialDownloadForRetry(
        transportKind: DownloadTransportKind?,
        existingBytes: Long,
        hasHlsResumeState: Boolean
    ): Boolean {
        if (existingBytes <= 0L || transportKind == null) {
            return false
        }
        return when (transportKind) {
            DownloadTransportKind.DIRECT,
            DownloadTransportKind.CHUNKED_RANGE -> true
            DownloadTransportKind.HLS -> hasHlsResumeState
        }
    }

    internal fun advanceRetryWakeSignalVersion(currentVersion: Long): Long {
        return if (currentVersion == Long.MAX_VALUE) 0L else currentVersion + 1L
    }

    internal fun resolveYouTubeDownloadResolveAttempts(
        forceRefresh: Boolean
    ): List<YouTubeDownloadResolveAttempt> {
        val attempts = mutableListOf<YouTubeDownloadResolveAttempt>()
        if (!forceRefresh) {
            attempts += YouTubeDownloadResolveAttempt(
                forceRefresh = false,
                requireDirect = true,
                timeoutMs = YOUTUBE_DOWNLOAD_SHARED_DIRECT_RESOLVE_TIMEOUT_MS,
                shareInFlight = true
            )
        }
        attempts += YouTubeDownloadResolveAttempt(
            forceRefresh = true,
            requireDirect = true,
            timeoutMs = YOUTUBE_DOWNLOAD_FRESH_DIRECT_RESOLVE_TIMEOUT_MS,
            shareInFlight = false
        )
        if (!forceRefresh) {
            attempts += YouTubeDownloadResolveAttempt(
                forceRefresh = false,
                requireDirect = false,
                timeoutMs = YOUTUBE_DOWNLOAD_SHARED_PLAYABLE_RESOLVE_TIMEOUT_MS,
                shareInFlight = true
            )
        }
        attempts += YouTubeDownloadResolveAttempt(
            forceRefresh = true,
            requireDirect = false,
            timeoutMs = YOUTUBE_DOWNLOAD_FRESH_PLAYABLE_RESOLVE_TIMEOUT_MS,
            shareInFlight = false
        )
        return attempts
    }

    internal fun resolveTransientDownloadRetryDelayMs(attemptNumber: Int): Long {
        return when (attemptNumber.coerceAtLeast(1)) {
            1 -> 1_000L
            2 -> 2_000L
            3 -> 4_000L
            else -> 5_000L
        }
    }

    internal fun shouldRetryTransientDownloadFailure(error: Throwable): Boolean {
        if (error is java.util.concurrent.CancellationException) {
            return false
        }
        SubsonicException.find(error)?.let { return it.retryable }
        if (error is DownloadSourceUnavailableException || error is DownloadIntegrityException) {
            return false
        }
        if (error is DownloadTransferStalledException) {
            return true
        }
        if (error is DownloadRangeRestartRequiredException) {
            return true
        }
        if (error is ChunkRequestIOException) {
            return isTransientHttpStatusCode(error.responseCode)
        }
        parseHttpStatusCode(error)?.let(::isTransientHttpStatusCode)?.let { shouldRetry ->
            return shouldRetry
        }
        return generateSequence(error) { it.cause }.any { cause ->
            when (cause) {
                is UnknownHostException,
                is ConnectException,
                is SocketTimeoutException,
                is InterruptedIOException,
                is EOFException,
                is SSLException,
                is ModNetworkException -> true

                is SocketException -> true
                is IOException -> isTransientNetworkMessage(cause.message)
                else -> false
            }
        }
    }

    internal fun shouldRetryDownloadFailureForSource(
        error: Throwable,
        isYouTubeMusic: Boolean
    ): Boolean {
        if (shouldRetryTransientDownloadFailure(error)) {
            return true
        }
        return isYouTubeMusic && shouldRefreshYouTubeDownloadSourceOnFailure(error)
    }

    internal fun shouldRefreshYouTubeDownloadSourceOnFailure(error: Throwable): Boolean {
        val statusCode = extractYouTubeDownloadHttpStatus(error) ?: return false
        return isRefreshableYouTubeDownloadStatusCode(statusCode)
    }

    internal fun isForbiddenYouTubeDownloadFailure(error: Throwable): Boolean {
        return extractYouTubeDownloadHttpStatus(error) == 403
    }

    /**
     * 403 之后要不要放弃所有直链改走 HLS
     *
     * 被拒的流已经交回解析端时, 只是那个 client 往后排, 其余不需要 token 的直链还能用;
     * 交不回去 (不知道是哪条流) 或同一次下载已经被拒过一次, 才整体退到 HLS
     */
    internal fun shouldAvoidYouTubeDirectAfterForbidden(
        rejectionReported: Boolean,
        rejectedBefore: Boolean
    ): Boolean = !rejectionReported || rejectedBefore

    private fun extractYouTubeDownloadHttpStatus(error: Throwable): Int? {
        if (error is java.util.concurrent.CancellationException) {
            return null
        }
        return when (error) {
            is ChunkRequestIOException -> error.responseCode
            else -> parseHttpStatusCode(error)
        }
    }

    private fun isRefreshableYouTubeDownloadStatusCode(statusCode: Int): Boolean {
        return statusCode == 401 ||
            statusCode == 403 ||
            statusCode == 410 ||
            statusCode == 416 ||
            isTransientHttpStatusCode(statusCode)
    }

    private fun parseHttpStatusCode(error: Throwable): Int? {
        val message = error.message.orEmpty()
        return Regex("""HTTP\s+(\d{3})""")
            .find(message)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }

    private fun isTransientHttpStatusCode(statusCode: Int): Boolean {
        return statusCode == 408 ||
            statusCode == 409 ||
            statusCode == 425 ||
            statusCode == 429 ||
            statusCode in 500..599
    }

    private fun isTransientNetworkMessage(message: String?): Boolean {
        val normalized = message?.lowercase().orEmpty()
        if (normalized.isBlank()) {
            return false
        }
        return normalized.contains("unexpected end of stream") ||
            normalized.contains("connection shutdown") ||
            normalized.contains("connection reset") ||
            normalized.contains("connection abort") ||
            normalized.contains("broken pipe") ||
            normalized.contains("software caused connection abort") ||
            normalized.contains("failed to connect") ||
            normalized.contains("unable to resolve host") ||
            normalized.contains("network is unreachable") ||
            normalized.contains("stream was reset") ||
            normalized.contains("timeout") ||
            normalized.contains("timed out")
    }

}

internal const val DOWNLOAD_READ_BUFFER_BYTES = 64L * 1024L

internal const val YOUTUBE_DOWNLOAD_PREFERRED_CHUNK_SIZE_BYTES = 4L * 1024L * 1024L

/** 判定 googlevideo 签名直链是否同一媒体版本的字段，其余字段随每次解析变化 */
private val GOOGLE_VIDEO_VERSION_KEYS = listOf("itag", "lmt", "clen")

internal const val MAX_HLS_PLAYLIST_BYTES = 1L * 1024L * 1024L

internal const val MAX_HLS_SEGMENT_BYTES = 64L * 1024L * 1024L

internal const val DURABLE_CHECKPOINT_INTERVAL_BYTES = 1L * 1024L * 1024L

internal const val DURABLE_CHECKPOINT_INTERVAL_NS = 500_000_000L
