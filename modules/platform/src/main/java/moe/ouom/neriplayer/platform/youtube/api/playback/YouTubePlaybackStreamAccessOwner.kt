package moe.ouom.neriplayer.platform.youtube.api.playback

import androidx.media3.common.MimeTypes
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.platform.youtube.api.challenge.extractStreamQueryParameter
import moe.ouom.neriplayer.platform.youtube.api.challenge.playbackElapsedMs
import moe.ouom.neriplayer.platform.youtube.api.challenge.replaceStreamQueryParameter
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlaybackBootstrap
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayerClientProfile
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubeGvsPoTokenSession
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubePoTokenProvider
import moe.ouom.neriplayer.platform.youtube.api.potoken.appendWebRemixManifestPoToken
import moe.ouom.neriplayer.platform.youtube.api.potoken.carryForwardWebRemixManifestPoToken
import moe.ouom.neriplayer.platform.youtube.api.potoken.hasWebRemixManifestPoToken
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubeHlsAudioPlaylist
import moe.ouom.neriplayer.platform.youtube.api.protocol.YouTubeMusicHlsManifestParser
import moe.ouom.neriplayer.platform.youtube.api.protocol.buildBootstrapRequestAuth
import moe.ouom.neriplayer.platform.youtube.api.protocol.isYouTubeGoogleVideoStream
import moe.ouom.neriplayer.platform.youtube.api.protocol.requiresGvsPoToken
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_ERROR_RESPONSE_MAX_BYTES
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_TEXT_RESPONSE_MAX_BYTES
import moe.ouom.neriplayer.platform.youtube.api.transport.YouTubeHttpStatusException
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeStreamRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.parseRetryAfterMs
import moe.ouom.neriplayer.platform.youtube.api.transport.readErrorPreviewWithLimit
import moe.ouom.neriplayer.platform.youtube.api.transport.readTextWithLimit
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val WEB_REMIX_PO_TOKEN_PREFETCH_JOIN_TIMEOUT_MS = 150L
// 其余 client 都问完才会走到这里, token 已经在后台跑了一段; 再等太久会把首播推过下载超时
private const val WEB_REMIX_PO_TOKEN_RECOVERY_JOIN_TIMEOUT_MS = 1_500L
private const val YOUTUBE_PLAYBACK_DIAG_PREFIX = "[YT-DIAG-20260530]"
private const val HTTP_PARTIAL_CONTENT = 206
private const val MAX_WARMED_STREAM_URLS = 16
private const val HTTP_FORBIDDEN = 403

private fun YouTubePlayableAudio.missingPoTokenDiagnosticMetadata(clientName: String): String {
    return "client=$clientName " +
        "itag=${diagnosticItag(url)} " +
        "mimeType=${mimeType.diagnosticValue()} " +
        "bitrate=${bitrateKbps.diagnosticValue()} " +
        "sourceKind=$streamType " +
        "contentLength=${contentLength.diagnosticValue()}"
}

class LateWebRemixPoTokenResult(
    val token: String?,
    val unavailableReason: YouTubePoTokenUnavailableReason?
)

internal fun diagnosticItag(url: String): String =
    extractStreamQueryParameter(url, "itag")
        ?.takeIf { it.all(Char::isDigit) }
        ?: "<unknown>"

private fun Any?.diagnosticValue(): String = this?.toString() ?: "<unknown>"

/** 校验 token 时探的那个字节; 长度未知或只有一个字节时没法探 */
internal fun streamTailProbeOffset(contentLength: Long?): Long? =
    contentLength?.takeIf { it > 1L }?.minus(1L)

/**
 * GVS PoToken 要绑到这份 bootstrap 发出 /player 请求时的身份上
 *
 * 只有页面明确 LOGGED_IN 才用 DATASYNC_ID; 游客态页面同样带着 "V…||" 形式的 DATASYNC_ID,
 * 那不是 googlevideo 认的身份
 */
internal fun YouTubePlaybackBootstrap.gvsPoTokenSession(): YouTubeGvsPoTokenSession =
    YouTubeGvsPoTokenSession(
        visitorData = visitorData,
        dataSyncId = if (loggedIn) dataSyncId else "",
        remoteHost = remoteHost
    )

class YouTubePlaybackStreamAccessOwner(
    private val okHttpClient: OkHttpClient,
    private val poTokenProvider: YouTubePoTokenProvider?,
    private val scope: CoroutineScope
) {
    fun clearSession() {
        poTokenProvider?.clearSession()
        // 换了账号或 cookie, 之前被拒的结论不再代表新会话
        YouTubeStreamRejections.reset()
    }

    /**
     * googlevideo 拒绝了之前给出的这条直链 (403)
     *
     * 带 pot 时这个 token 不被认, 留在缓存里下次解析还会把它拼进直链;
     * 再记下是哪个 client 的流, 这首歌下次先问别的 client
     */
    fun reportRejectedStream(videoId: String, streamUrl: String) {
        val clientName = normalizedStreamClient(streamUrl)
        val poToken = extractStreamQueryParameter(streamUrl, "pot").orEmpty()
        // 空 token 交给 provider 也是空操作, 不必在这里再分一次支
        poTokenProvider?.invalidateGvsPoToken(poToken)
        val hadPoToken = poToken.isNotBlank()
        val firstReport = YouTubeStreamRejections.record(videoId, clientName, hadPoToken, streamUrl)
        NPLogger.w(
            "YouTubeMusicPlayback",
            "stream rejected by googlevideo: videoId=$videoId, client=$clientName, hadPoToken=$hadPoToken, " +
                "firstReport=$firstReport, gvsCoolingDown=${YouTubeStreamRejections.isGvsCoolingDown()}"
        )
    }

    /** 按 googlevideo 的拒绝记录调整这首歌要问的 client 顺序 */
    fun orderPlayerClients(
        videoId: String,
        profiles: List<YouTubePlayerClientProfile>,
        logOrder: Boolean
    ): List<YouTubePlayerClientProfile> {
        val deprioritized = YouTubeStreamRejections.deprioritizedClients(videoId)
        if (logOrder && deprioritized.isNotEmpty()) {
            NPLogger.d(
                "YouTubeMusicPlayback",
                "deprioritize clients after stream rejection: videoId=$videoId, clients=$deprioritized"
            )
        }
        return reorderPlayerClientsAfterStreamRejection(profiles, { it.clientName }, deprioritized)
    }

    fun warmSessionAsync(reason: String) {
        val provider = poTokenProvider ?: return
        scope.launch { warmSession(provider, reason) }
    }

    private val warmedStreamUrls = LinkedHashSet<String>()

    /**
     * 直链交给播放器之前先发一个 0-0 请求
     *
     * 播放器装载媒体项要在主线程上花零点几秒到一秒，这段时间先把 DNS、TLS 和 googlevideo 的跳转走完，
     * 播放器打开时就能直接用连接池里到目标节点的连接；同一条直链只预热一次
     */
    fun warmStreamConnectionAsync(playableAudio: YouTubePlayableAudio?, auth: YouTubeAuthBundle) {
        val streamUrl = playableAudio
            ?.takeIf { it.streamType == YouTubePlayableStreamType.DIRECT && isYouTubeGoogleVideoStream(it.url) }
            ?.url
            ?: return
        if (!claimStreamWarmup(streamUrl)) return
        scope.launch {
            val startedAtMs = System.currentTimeMillis()
            val code = probeStreamByte(streamUrl, 0L, auth)
            NPLogger.d(
                "YouTubeMusicPlayback",
                "stream connection warmed: code=$code, elapsedMs=${playbackElapsedMs(startedAtMs)}"
            )
        }
    }

    private fun claimStreamWarmup(streamUrl: String): Boolean = synchronized(warmedStreamUrls) {
        if (!warmedStreamUrls.add(streamUrl)) return false
        if (warmedStreamUrls.size > MAX_WARMED_STREAM_URLS) {
            warmedStreamUrls.remove(warmedStreamUrls.first())
        }
        true
    }

    private suspend fun warmSession(provider: YouTubePoTokenProvider, reason: String) {
        val startedAtMs = System.currentTimeMillis()
        val generation = YouTubeStreamRejections.currentGeneration()
        val ready = try {
            provider.warmSession()
        } catch (error: Throwable) {
            logSessionWarmFailure(reason, error)
            return
        }
        // 页面缺 ytcfg/WebPoClient 时 token 要么铸不出、要么要等好几秒 (实测 6.6s), 首首歌就先走 VISIONOS
        if (ready == false) {
            YouTubeStreamRejections.recordGvsTokenUnavailable(expectedGeneration = generation)
        }
        NPLogger.d(
            "YouTubeMusicPlayback",
            "Warm WebPo session finished in background: reason=$reason, ready=$ready, " +
                "elapsedMs=${playbackElapsedMs(startedAtMs)}"
        )
    }

    private fun logSessionWarmFailure(reason: String, error: Throwable) {
        if (error is CancellationException) throw error
        NPLogger.w("YouTubeMusicPlayback", "Warm WebPo session failed in background: reason=$reason", error)
    }

    suspend fun maybeAttachGvsPoToken(
        playableAudio: YouTubePlayableAudio?,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        auth: YouTubeAuthBundle,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>? = null,
        allowBlockingAcquisition: Boolean,
        allowUnverifiedDirectFallback: Boolean
    ): YouTubePlayableAudio? {
        if (playableAudio == null) return null
        if (!needsDirectGvsPoToken(playableAudio, profile)) return playableAudio
        if (!isYouTubeGoogleVideoStream(playableAudio.url)) return playableAudio
        return attachGoogleVideoPoToken(
            playableAudio, profile, videoId, auth, bootstrap, forceRefresh,
            prefetchedPoToken, allowBlockingAcquisition, allowUnverifiedDirectFallback
        )
    }

    private fun needsDirectGvsPoToken(
        playableAudio: YouTubePlayableAudio,
        profile: YouTubePlayerClientProfile
    ): Boolean = playableAudio.streamType == YouTubePlayableStreamType.DIRECT && profile.requiresGvsPoToken()

    private suspend fun attachGoogleVideoPoToken(
        playableAudio: YouTubePlayableAudio,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        auth: YouTubeAuthBundle,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>?,
        allowBlockingAcquisition: Boolean,
        allowUnverifiedDirectFallback: Boolean
    ): YouTubePlayableAudio? {
        val startedAtMs = System.currentTimeMillis()
        val existingPoToken = extractStreamQueryParameter(playableAudio.url, "pot").orEmpty()
        if (existingPoToken.isNotBlank()) {
            NPLogger.d(
                "YouTubeMusicPlayback",
                "reuse existing stream PO token: videoId=$videoId, elapsedMs=${playbackElapsedMs(startedAtMs)}, forceRefresh=$forceRefresh"
            )
            // 链接里原本就带的 pot 同样可能不被认, 和新拼上的走同一次尾字节校验
            return verifyDirectTail(
                playableAudio, profile.clientName, videoId, buildBootstrapRequestAuth(auth, bootstrap), existingPoToken
            )
        }
        return attachMissingGvsPoToken(
            playableAudio, profile, videoId, auth, bootstrap, startedAtMs, forceRefresh,
            prefetchedPoToken, allowBlockingAcquisition, allowUnverifiedDirectFallback
        )
    }

    private suspend fun attachMissingGvsPoToken(
        playableAudio: YouTubePlayableAudio,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        auth: YouTubeAuthBundle,
        bootstrap: YouTubePlaybackBootstrap,
        startedAtMs: Long,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>?,
        allowBlockingAcquisition: Boolean,
        allowUnverifiedDirectFallback: Boolean
    ): YouTubePlayableAudio? {
        val poToken = resolveWebRemixPoToken(
            videoId = videoId,
            bootstrap = bootstrap,
            forceRefresh = forceRefresh,
            prefetchedPoToken = prefetchedPoToken,
            allowBlockingAcquisition = allowBlockingAcquisition
        )
        return attachGvsTokenResult(
            playableAudio, profile, videoId, auth, bootstrap, startedAtMs,
            forceRefresh, allowBlockingAcquisition, allowUnverifiedDirectFallback, poToken
        )
    }

    private fun attachGvsTokenResult(
        playableAudio: YouTubePlayableAudio,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        auth: YouTubeAuthBundle,
        bootstrap: YouTubePlaybackBootstrap,
        startedAtMs: Long,
        forceRefresh: Boolean,
        allowBlockingAcquisition: Boolean,
        allowUnverifiedDirectFallback: Boolean,
        poToken: String
    ): YouTubePlayableAudio? {
        if (poToken.isNotBlank()) {
            val tokenized = attachResolvedGvsPoToken(playableAudio, poToken, videoId, forceRefresh, startedAtMs)
            return verifyDirectTail(
                tokenized, profile.clientName, videoId, buildBootstrapRequestAuth(auth, bootstrap), poToken
            )
        }
        if (allowUnverifiedDirectFallback && profile.clientName != YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME) {
            // 不带 pot 的 WEB_CREATOR 直链实测同样只放行开头约 1MB, 登录态冷启动 token 还没铸好时会走到这里;
            // TV 没有实测证据, 维持原来不经探测直接交出去
            if (profile.clientName != YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME) return playableAudio
            return verifyDirectTail(
                playableAudio, profile.clientName, videoId, buildBootstrapRequestAuth(auth, bootstrap), poToken = null
            )
        }
        return withoutGvsPoToken(
            playableAudio, profile, videoId, startedAtMs, forceRefresh, allowBlockingAcquisition
        )
    }

    /**
     * pot 不被认 (或干脆没有) 时 googlevideo 只放行开头一段 (实测约 1MB), 往后的区间一律 403
     *
     * 0-0 乃至 1MB 处的单字节探测照样 206, 只有探末尾才看得出来; 交出去之前探一次,
     * 免得下载第一个分片就 403、播放放到一分钟左右开始卡
     *
     * @param poToken 链接上挂的 pot; 为 null 时链接没带 token
     */
    private fun verifyDirectTail(
        playableAudio: YouTubePlayableAudio,
        clientName: String,
        videoId: String,
        requestAuth: YouTubeAuthBundle,
        poToken: String?
    ): YouTubePlayableAudio? {
        val lastByte = streamTailProbeOffset(playableAudio.contentLength) ?: return playableAudio
        // 探测期间可能 clearSession(), 旧会话的结论不能写进新会话的记录
        val generation = YouTubeStreamRejections.currentGeneration()
        val startedAtMs = System.currentTimeMillis()
        val code = probeStreamByte(playableAudio.url, lastByte, requestAuth)
        // 没带 pot 的流被放行说明不了 token 好不好, 不能清掉连续被拒的计数
        if (code == HTTP_PARTIAL_CONTENT && poToken != null) {
            YouTubeStreamRejections.recordGvsAccepted(expectedGeneration = generation)
        }
        // 只认明确的 403; 超时或断网说明不了链接不好
        if (code != HTTP_FORBIDDEN) return playableAudio
        recordTailRejection(playableAudio.url, clientName, videoId, poToken, generation, startedAtMs)
        return null
    }

    private fun recordTailRejection(
        streamUrl: String,
        clientName: String,
        videoId: String,
        poToken: String?,
        generation: Long,
        startedAtMs: Long
    ) {
        poToken?.let { poTokenProvider?.invalidateGvsPoToken(it) }
        YouTubeStreamRejections.record(
            videoId, clientName, hadPoToken = poToken != null, streamUrl = streamUrl, expectedGeneration = generation
        )
        val event = if (poToken != null) "gvs_po_token_rejected_by_tail_probe" else "missing_pot_direct_rejected_by_tail_probe"
        NPLogger.w(
            "YouTubeMusicPlayback",
            "$YOUTUBE_PLAYBACK_DIAG_PREFIX $event videoId=$videoId client=$clientName " +
                "itag=${diagnosticItag(streamUrl)} elapsedMs=${playbackElapsedMs(startedAtMs)} " +
                "gvsCoolingDown=${YouTubeStreamRejections.isGvsCoolingDown()}"
        )
    }

    /** @return 响应码, 请求没发出去时为 -1 */
    private fun probeStreamByte(streamUrl: String, offset: Long, auth: YouTubeAuthBundle): Int {
        val request = buildYouTubeStreamRequest(streamUrl, auth)
            .newBuilder()
            .header("Range", "bytes=$offset-$offset")
            .build()
        return try {
            okHttpClient.newCall(request).execute().use { it.code }
        } catch (error: IOException) {
            NPLogger.d("YouTubeMusicPlayback", "stream tail probe failed: ${error.javaClass.simpleName}")
            -1
        }
    }

    private fun attachResolvedGvsPoToken(
        playableAudio: YouTubePlayableAudio,
        poToken: String,
        videoId: String,
        forceRefresh: Boolean,
        startedAtMs: Long
    ): YouTubePlayableAudio {
        NPLogger.d(
            "YouTubeMusicPlayback",
            "attached stream PO token: videoId=$videoId, elapsedMs=${playbackElapsedMs(startedAtMs)}, forceRefresh=$forceRefresh"
        )
        return playableAudio.copy(
            url = replaceStreamQueryParameter(playableAudio.url, "pot", poToken)
        )
    }

    private fun withoutGvsPoToken(
        playableAudio: YouTubePlayableAudio,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        startedAtMs: Long,
        forceRefresh: Boolean,
        allowBlockingAcquisition: Boolean
    ): YouTubePlayableAudio? {
        if (!allowBlockingAcquisition) {
            NPLogger.d(
                "YouTubeMusicPlayback",
                "$YOUTUBE_PLAYBACK_DIAG_PREFIX missing_pot_web_direct_fast_fallback " +
                    "videoId=$videoId ${playableAudio.missingPoTokenDiagnosticMetadata(profile.clientName)} " +
                    "fallbackReason=missing_pot_fast_path_timeout " +
                    "fallbackPath=continue_player_clients " +
                    "branchElapsedMs=${playbackElapsedMs(startedAtMs)} " +
                    "forceRefresh=$forceRefresh"
            )
            return null
        }
        // 不带 pot 的 WEB_REMIX 直链开头几个分片照样 206, 往后才 403;
        // 拿 Range 0-0 探一下放行只会把坏链接塞进缓存, 交给后面不需要 token 的 client
        NPLogger.w(
            "YouTubeMusicPlayback",
            "$YOUTUBE_PLAYBACK_DIAG_PREFIX missing_pot_webremix_direct_rejected " +
                "videoId=$videoId ${playableAudio.missingPoTokenDiagnosticMetadata(profile.clientName)} " +
                "fallbackPath=continue_player_clients " +
                "branchElapsedMs=${playbackElapsedMs(startedAtMs)}"
        )
        return null
    }

    fun prefetchWebRemixPoToken(
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean
    ): Deferred<String?>? {
        val provider = poTokenProvider ?: return null
        if (bootstrap.visitorData.isBlank()) {
            return null
        }
        return scope.async { acquirePrefetchedToken(provider, videoId, bootstrap, forceRefresh) }
    }

    private suspend fun acquirePrefetchedToken(
        provider: YouTubePoTokenProvider,
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean
    ): String? {
        val startedAtMs = System.currentTimeMillis()
        val token = try {
            provider.getWebRemixGvsPoToken(videoId, bootstrap.gvsPoTokenSession(), forceRefresh)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            NPLogger.w(
                "YouTubeMusicPlayback",
                "prefetch GVS PO token failed: videoId=$videoId, elapsedMs=${playbackElapsedMs(startedAtMs)}, error=${error.message}",
                error
            )
            return null
        }
        NPLogger.d(
            "YouTubeMusicPlayback",
            "prefetch GVS PO token finished: videoId=$videoId, hasToken=${!token.isNullOrBlank()}, elapsedMs=${playbackElapsedMs(startedAtMs)}"
        )
        return token
    }

    fun shouldPrefetchWebRemixPoToken(root: JSONObject): Boolean {
        val streamingData = root.optJSONObject("streamingData") ?: return false
        val hlsManifestUrl = streamingData.optString("hlsManifestUrl").trim()
        if (hlsManifestUrl.isNotBlank()) return !hasWebRemixManifestPoToken(hlsManifestUrl)
        val formatArrays = listOfNotNull(
            streamingData.optJSONArray("adaptiveFormats"),
            streamingData.optJSONArray("formats")
        )
        return formatArrays.any { formats ->
            (0 until formats.length()).any { index ->
                formats.optJSONObject(index)?.let(::audioFormatNeedsPoToken) == true
            }
        }
    }

    private fun audioFormatNeedsPoToken(format: JSONObject): Boolean {
        if (!isAudioFormat(format)) return false
        val directUrl = format.optString("url").trim()
        return if (directUrl.isNotBlank()) directUrlNeedsPoToken(directUrl)
        else cipherFormatNeedsPoToken(format)
    }

    private fun isAudioFormat(format: JSONObject): Boolean =
        format.optString("mimeType").substringBefore(';').trim().startsWith("audio/")

    private fun directUrlNeedsPoToken(url: String): Boolean =
        isYouTubeGoogleVideoStream(url) && extractStreamQueryParameter(url, "pot").isNullOrBlank()

    private fun cipherFormatNeedsPoToken(format: JSONObject): Boolean =
        format.optString("signatureCipher").ifBlank { format.optString("cipher") }.isNotBlank()

    /**
     * WEB_REMIX 这一轮只差 GVS PoToken 时, 判断 token 能不能补上, 补不上又是为什么
     *
     * 快路径放弃的 token 可能在回退期间才铸好, 还能再重试一轮时在有限预算内再看一眼;
     * 不再重试时不额外等待, 这时才铸好的 token 也赶不上这次解析, 同样算超时
     *
     * @param awaitLateToken 还有下一轮可以用上迟到的 token 时为 true
     * @return token 非空即为恢复成功; 否则 unavailableReason 给出拿不到的原因
     */
    suspend fun resolveMissingWebRemixPoToken(
        videoId: String,
        prefetchedPoToken: Deferred<String?>?,
        awaitLateToken: Boolean
    ): LateWebRemixPoTokenResult {
        val deferred = prefetchedPoToken
            ?: return LateWebRemixPoTokenResult(null, YouTubePoTokenUnavailableReason.EMPTY)
        val startedAtMs = System.currentTimeMillis()
        val token = awaitPrefetchedWebRemixPoToken(
            videoId = videoId,
            prefetchedPoToken = deferred,
            timeoutMs = lateWebRemixPoTokenWaitBudgetMs(awaitLateToken)
        ).orEmpty()
        val result = lateWebRemixPoTokenResult(token, deferred.isCompleted, awaitLateToken)
        NPLogger.d(
            "YouTubeMusicPlayback",
            "$YOUTUBE_PLAYBACK_DIAG_PREFIX late_gvs_po_token_recovery videoId=$videoId " +
                "outcome=${result.diagnosticOutcome()} " +
                "awaited=$awaitLateToken waitedMs=${playbackElapsedMs(startedAtMs)}"
        )
        return result
    }

    private fun lateWebRemixPoTokenWaitBudgetMs(awaitLateToken: Boolean): Long =
        if (awaitLateToken) WEB_REMIX_PO_TOKEN_RECOVERY_JOIN_TIMEOUT_MS else 0L

    private fun lateWebRemixPoTokenResult(
        token: String,
        completed: Boolean,
        awaitLateToken: Boolean
    ): LateWebRemixPoTokenResult {
        val unavailableReason = lateWebRemixPoTokenOutcome(token, completed)
            ?: YouTubePoTokenUnavailableReason.TIMEOUT.takeUnless { awaitLateToken }
        return LateWebRemixPoTokenResult(token.takeIf { unavailableReason == null }, unavailableReason)
    }

    private fun LateWebRemixPoTokenResult.diagnosticOutcome(): String =
        unavailableReason?.code ?: "recovered"

    // timeout 表示还在铸, empty 表示 provider 已确定拿不到, 两者排查方向不同; null 表示已恢复
    private fun lateWebRemixPoTokenOutcome(
        token: String,
        completed: Boolean
    ): YouTubePoTokenUnavailableReason? = when {
        token.isNotBlank() -> null
        completed -> YouTubePoTokenUnavailableReason.EMPTY
        else -> YouTubePoTokenUnavailableReason.TIMEOUT
    }

    private suspend fun awaitPrefetchedWebRemixPoToken(
        videoId: String,
        prefetchedPoToken: Deferred<String?>?,
        timeoutMs: Long? = null
    ): String? {
        val deferred = prefetchedPoToken ?: return null
        return try {
            awaitPoToken(deferred, timeoutMs)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            NPLogger.w(
                "YouTubeMusicPlayback",
                "Await prefetched GVS PO token failed: videoId=$videoId, error=${error.message}",
                error
            )
            null
        }
    }

    private suspend fun awaitPoToken(deferred: Deferred<String?>, timeoutMs: Long?): String? {
        if (timeoutMs == null || deferred.isCompleted) return deferred.await()
        return withTimeoutOrNull(timeoutMs.milliseconds) { deferred.await() }
    }

    private suspend fun resolveWebRemixPoToken(
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>?,
        allowBlockingAcquisition: Boolean
    ): String {
        val generation = YouTubeStreamRejections.currentGeneration()
        val prefetchedToken = awaitPrefetchedWebRemixPoToken(
            videoId = videoId,
            prefetchedPoToken = prefetchedPoToken,
            timeoutMs = if (allowBlockingAcquisition) {
                null
            } else {
                WEB_REMIX_PO_TOKEN_PREFETCH_JOIN_TIMEOUT_MS
            }
        ).orEmpty()
        if (prefetchedToken.isNotBlank()) {
            return prefetchedToken
        }
        if (!allowBlockingAcquisition) {
            NPLogger.d(
                "YouTubeMusicPlayback",
                "skip blocking GVS PO token mint for fallback-eligible request: videoId=$videoId"
            )
            return ""
        }
        // 快速路径没等 token, 拿不到说明不了什么; 肯等还是落空才说明会话铸不出来. 直链和 HLS 清单都经过这里
        return mintWebRemixToken(videoId, bootstrap, forceRefresh).also { token ->
            if (token.isBlank()) YouTubeStreamRejections.recordGvsTokenUnavailable(expectedGeneration = generation)
        }
    }

    private suspend fun mintWebRemixToken(
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean
    ): String = poTokenProvider?.getWebRemixGvsPoToken(
        videoId = videoId,
        session = bootstrap.gvsPoTokenSession(),
        forceRefresh = forceRefresh
    ).orEmpty()

    suspend fun resolveHlsPlayableAudio(
        root: JSONObject,
        preferredQualityKey: String,
        auth: YouTubeAuthBundle,
        durationMs: Long,
        profile: YouTubePlayerClientProfile,
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>? = null,
        allowBlockingAcquisition: Boolean
    ): YouTubePlayableAudio? {
        val resolvedManifestUrl = resolveHlsManifestUrl(
            hlsManifestUrl(root), profile.clientName, videoId, bootstrap,
            forceRefresh, prefetchedPoToken, allowBlockingAcquisition
        )
        return fetchHlsPlayableAudio(resolvedManifestUrl, preferredQualityKey, auth, durationMs, profile, bootstrap)
    }

    private fun hlsManifestUrl(root: JSONObject): String =
        root.optJSONObject("streamingData")?.optString("hlsManifestUrl").orEmpty().trim()

    private fun fetchHlsPlayableAudio(
        manifestUrl: String?,
        preferredQualityKey: String,
        auth: YouTubeAuthBundle,
        durationMs: Long,
        profile: YouTubePlayerClientProfile,
        bootstrap: YouTubePlaybackBootstrap
    ): YouTubePlayableAudio? {
        val resolvedManifestUrl = manifestUrl ?: return null
        val requestAuth = buildBootstrapRequestAuth(auth = auth, bootstrap = bootstrap)
        val masterManifest = executeText(buildYouTubeStreamRequest(resolvedManifestUrl, requestAuth))
        val selectedAudioPlaylist = YouTubeMusicHlsManifestParser.selectAudioPlaylist(
            masterManifest = masterManifest,
            masterManifestUrl = resolvedManifestUrl,
            preferredQualityKey = preferredQualityKey,
            durationMs = durationMs
        ) ?: run {
            NPLogger.w(
                "YouTubeMusicPlayback",
                "HLS manifest has no usable audio playlist: client=${profile.clientName}, quality=$preferredQualityKey, manifestChars=${masterManifest.length}"
            )
            return null
        }
        return hlsPlayableAudio(selectedAudioPlaylist, resolvedManifestUrl, durationMs, profile.clientName)
    }

    private fun hlsPlayableAudio(
        selectedAudioPlaylist: YouTubeHlsAudioPlaylist,
        resolvedManifestUrl: String,
        durationMs: Long,
        clientName: String
    ): YouTubePlayableAudio {
        return YouTubePlayableAudio(
            url = playlistUrlForClient(selectedAudioPlaylist.uri, resolvedManifestUrl, clientName),
            durationMs = durationMs,
            mimeType = MimeTypes.APPLICATION_M3U8,
            contentLength = selectedAudioPlaylist.contentLength,
            streamType = YouTubePlayableStreamType.HLS,
            bitrateKbps = estimatedHlsBitrateKbps(selectedAudioPlaylist.estimatedBitrate)
        )
    }

    private fun playlistUrlForClient(playlistUrl: String, manifestUrl: String, clientName: String): String =
        if (clientName == YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME) {
            carryForwardWebRemixManifestPoToken(manifestUrl, playlistUrl)
        } else playlistUrl

    private fun estimatedHlsBitrateKbps(estimatedBitrate: Int): Int? =
        if (estimatedBitrate > 0) (estimatedBitrate + 500) / 1000 else null

    private suspend fun resolveHlsManifestUrl(
        manifestUrl: String,
        clientName: String,
        videoId: String,
        bootstrap: YouTubePlaybackBootstrap,
        forceRefresh: Boolean,
        prefetchedPoToken: Deferred<String?>?,
        allowBlockingAcquisition: Boolean
    ): String? {
        if (manifestUrl.isBlank()) return null
        if (!needsHlsManifestPoToken(clientName, manifestUrl)) return manifestUrl
        val poToken = resolveWebRemixPoToken(
            videoId, bootstrap, forceRefresh, prefetchedPoToken, allowBlockingAcquisition
        )
        return tokenizedHlsManifestUrl(manifestUrl, poToken)
    }

    private fun needsHlsManifestPoToken(clientName: String, manifestUrl: String): Boolean =
        clientName == YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME && !hasWebRemixManifestPoToken(manifestUrl)

    private fun tokenizedHlsManifestUrl(manifestUrl: String, poToken: String): String? {
        if (poToken.isNotBlank()) return appendWebRemixManifestPoToken(manifestUrl, poToken)
        return manifestUrl.takeIf { poTokenProvider == null }
    }

    private fun buildYouTubeStreamRequest(
        url: String,
        auth: YouTubeAuthBundle
    ): Request {
        val headers = auth.buildYouTubeStreamRequestHeaders(
            refererOrigin = auth.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
            streamUrl = url
        )
        return Request.Builder()
            .url(url)
            .apply {
                headers.forEach { (name, value) ->
                    header(name, value)
                }
            }
            .build()
    }

    private fun executeText(request: Request): String {
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val preview = response.body.readErrorPreviewWithLimit(YOUTUBE_ERROR_RESPONSE_MAX_BYTES)
                throw YouTubeHttpStatusException(
                    statusCode = response.code,
                    retryAfterMs = parseRetryAfterMs(response.header("Retry-After")),
                    message = "YouTube Music request failed: ${response.code} $preview"
                )
            }
            return response.body.readTextWithLimit(YOUTUBE_TEXT_RESPONSE_MAX_BYTES)
        }
    }
}
