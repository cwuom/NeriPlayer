package moe.ouom.neriplayer.platform.netease.api.client

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.api.netease/NeteaseClient
 * Created: 2025/8/10
 */

import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import moe.ouom.neriplayer.data.model.comments.NeteaseCommentThread
import moe.ouom.neriplayer.data.model.netease.crypto.CryptoMode
import moe.ouom.neriplayer.data.model.encyclopedia.EncyclopediaArtistInfo
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_AUDIO_MATCH_URL
import moe.ouom.neriplayer.platform.netease.api.request.neteaseAudioMatchParams
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteasePlaylistAddTracksParams
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseCloudParams
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseFollowedArtistsParams
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobble
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_SONG_ALREADY_LIKED_CODE
import moe.ouom.neriplayer.platform.netease.api.request.NeteaseScrobbleIdentity
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteaseDesktopLikeRequest
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteasePlaylistSubscriptionRequest
import moe.ouom.neriplayer.platform.netease.api.request.isNeteaseDesktopLikeRefused
import moe.ouom.neriplayer.platform.netease.api.request.isNeteaseLikeAnswered
import moe.ouom.neriplayer.common.json.JsonUtil.jsonQuote
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.network.http.isConnectionNeverMade
import moe.ouom.neriplayer.network.http.isTransientHttp2StreamReset
import moe.ouom.neriplayer.common.io.readBytesLimited
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.network.http.nonReplayable
import okio.ByteString.Companion.encodeUtf8
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.brotli.dec.BrotliInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.time.Duration.Companion.milliseconds

internal fun buildNeteaseRadarPlaylistMetadataParams(playlistId: Long): Map<String, Any> {
    require(playlistId > 0L) { "playlistId must be positive" }
    return linkedMapOf(
        "id" to playlistId.toString(),
        "n" to "1",
        "s" to "0",
        "uiPlaylistType" to "MGC"
    )
}

internal fun buildNeteaseSearchParams(
    keyword: String,
    limit: Int,
    offset: Int,
    type: Int
): Map<String, Any> = linkedMapOf(
    "s" to keyword,
    "type" to type.toString(),
    "limit" to limit.toString(),
    "offset" to offset.toString(),
    "total" to "true"
)

private const val NETEASE_MAIN_HOST = "music.163.com"
private const val NETEASE_SEARCH_URL = "https://$NETEASE_MAIN_HOST/weapi/cloudsearch/get/web"
private const val NETEASE_PC_SEARCH_URL = "https://interface.music.163.com/eapi/cloudsearch/pc"
private const val PRIVATE_PLAYLIST = "10"

class NeteaseClient internal constructor(
    private val commentCheckToken: suspend () -> String,
    private val sessionStore: NeteaseRequestSessionStore = NeteaseRequestSessionStore(),
    private val deviceName: () -> String = { NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME }
) {
    /**
     * [deviceName] 要和听歌打卡传的一致，网易云才会把两者当作同一台设备。
     * [initialCookies] 用于直接以指定账号凭证创建独立会话，避免先建空会话再替换。
     */
    constructor(
        deviceName: () -> String = { NETEASE_SCROBBLE_FALLBACK_DEVICE_NAME },
        initialCookies: Map<String, String> = emptyMap(),
        commentCheckToken: suspend () -> String
    ) : this(commentCheckToken, NeteaseRequestSessionStore(initialCookies), deviceName)

    companion object {
        /** 以给定 Cookie 创建独立客户端会话（收藏同步、播放回退、资料读取等临时会话） */
        fun withCookies(cookies: Map<String, String>): NeteaseClient =
            NeteaseClient(initialCookies = cookies) { "" }

        const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val PLAYLIST_TOKEN_TIMEOUT_MS = 40_000L
    }

    private val neteaseMainUrl = "https://$NETEASE_MAIN_HOST/".toHttpUrl()

    @VisibleForTesting
    internal fun sessionStoreForTest(): NeteaseRequestSessionStore = sessionStore

    fun evictConnections() {
        sessionStore.currentSession().okHttpClient.connectionPool.evictAll()
    }

    /** 是否已登录 */
    fun hasLogin(): Boolean = sessionStore.currentSession().hasLogin()

    fun commentCacheSessionKey(): String? =
        sessionStore.currentSession().persistedCookiesSnapshot()["MUSIC_U"]
            ?.takeIf { it.isNotBlank() }?.encodeUtf8()?.sha256()?.hex()

    /** 设置/更新持久化 Cookie, 并把它们注入到本实例的 CookieJar */
    fun setPersistedCookies(cookies: Map<String, String>) {
        sessionStore.setPersistedCookies(cookies)
    }

    /**
     * Returns a snapshot of all cookies currently in memory, flattened by name.
     * Later occurrences override earlier ones.
     */
    fun getCookies(): Map<String, String> = sessionStore.currentSession().cookiesSnapshot()

    /** Returns the exact Cookie context used for music.163.com requests. */
    fun getNeteaseRequestCookies(): Map<String, String> {
        return sessionStore.currentSession().requestCookiesForUrl(neteaseMainUrl)
    }

    fun logout() {
        sessionStore.logout()
    }

    /** Preheats the personalized session once for the current login identity. */
    @Throws(IOException::class)
    fun ensurePersonalizedSession() {
        ensurePersonalizedSession(sessionStore.currentSession())
    }

    private fun ensurePersonalizedSession(session: NeteaseRequestSession) {
        if (!session.hasLogin()) return
        val fingerprint = session.authCookieFingerprint()
        synchronized(session.personalizedSessionLock) {
            if (session.hasPreheatedPersonalizedSession(fingerprint, neteaseMainUrl)) return

            ensureWeapiSession(session)
            session.markPersonalizedSessionPreheated(fingerprint, neteaseMainUrl)
        }
    }

    /** 访问一次站点首页, 通常会下发 __csrf 等 Cookie */
    @Throws(IOException::class)
    fun ensureWeapiSession() {
        ensureWeapiSession(sessionStore.currentSession())
    }

    private fun ensureWeapiSession(session: NeteaseRequestSession) {
        requestForSession(
            session = session,
            url = "https://music.163.com/",
            params = emptyMap(),
            mode = CryptoMode.API,
            method = "GET",
            usePersistedCookies = true
        )
    }

    @Throws(IOException::class)
    fun request(
        url: String,
        params: Map<String, Any>,
        mode: CryptoMode = CryptoMode.WEAPI,
        method: String = "POST",
        usePersistedCookies: Boolean = true,
        retryHttp1OnStreamReset: Boolean = false
    ): String {
        return requestForSession(
            session = sessionStore.currentSession(),
            url = url,
            params = params,
            mode = mode,
            method = method,
            usePersistedCookies = usePersistedCookies,
            retryHttp1OnStreamReset = retryHttp1OnStreamReset
        )
    }

    @Throws(IOException::class)
    private fun requestForSession(
        session: NeteaseRequestSession,
        url: String,
        params: Map<String, Any>,
        mode: CryptoMode,
        method: String,
        usePersistedCookies: Boolean,
        retryHttp1OnStreamReset: Boolean = false,
        once: Boolean = false,
        beforeWrite: (() -> Unit)? = null
    ): String {
        ensureWeapiSessionIfNeeded(session, mode, usePersistedCookies)
        val request = buildRequest(
            url = url,
            params = params,
            mode = mode,
            method = method,
            usePersistedCookies = usePersistedCookies,
            session = session
        )
        beforeWrite?.invoke()
        return try {
            executeRequest(if (once) session.onceClient else session.okHttpClient, request)
        } catch (error: IOException) {
            if (!retryHttp1OnStreamReset || !error.isTransientHttp2StreamReset()) throw error
            NPLogger.w(
                "NERI-NeteaseClient",
                "HTTP/2 stream reset for $url, retrying with HTTP/1.1: ${error.message.orEmpty()}"
            )
            executeRequest(session.http1RetryClient, request)
        }
    }

    private suspend fun requestCancellable(
        url: String,
        params: Map<String, Any>,
        mode: CryptoMode = CryptoMode.WEAPI,
        method: String = "POST",
        usePersistedCookies: Boolean = true,
        retryHttp1OnStreamReset: Boolean = false,
        session: NeteaseRequestSession = sessionStore.currentSession(),
        once: Boolean = false,
        beforeWrite: (() -> Unit)? = null
    ): String {
        if (mode == CryptoMode.WEAPI) {
            withContext(Dispatchers.IO) {
                ensureWeapiSessionIfNeeded(session, mode, usePersistedCookies)
            }
        }
        // 预热结束会回到调用线程，加密和表单构造也要避开主线程
        val request = withContext(Dispatchers.Default) {
            buildRequest(
                url = url,
                params = params,
                mode = mode,
                method = method,
                usePersistedCookies = usePersistedCookies,
                session = session
            )
        }
        beforeWrite?.invoke()
        return try {
            executeRequestCancellable(if (once) session.onceClient else session.okHttpClient, request)
        } catch (error: IOException) {
            if (!retryHttp1OnStreamReset || !error.isTransientHttp2StreamReset()) throw error
            NPLogger.w(
                "NERI-NeteaseClient",
                "HTTP/2 stream reset for $url, retrying with HTTP/1.1: ${error.message.orEmpty()}"
            )
            executeRequestCancellable(session.http1RetryClient, request)
        }
    }

    @Throws(IOException::class)
    private fun ensureWeapiSessionIfNeeded(
        session: NeteaseRequestSession,
        mode: CryptoMode,
        usePersistedCookies: Boolean
    ) {
        if (mode != CryptoMode.WEAPI) return
        val needsPreheat = session.needsWeapiSessionPreheat(
            requestUrl = neteaseMainUrl,
            usePersistedCookies = usePersistedCookies
        )
        if (!needsPreheat) return

        ensurePersonalizedSession(session)

        val stillMissingCsrf = session.needsWeapiSessionPreheat(
            requestUrl = neteaseMainUrl,
            usePersistedCookies = usePersistedCookies
        )
        if (stillMissingCsrf) {
            throw IOException("NetEase session preheat did not provide __csrf")
        }
    }

    private fun buildRequest(
        url: String,
        params: Map<String, Any>,
        mode: CryptoMode,
        method: String,
        usePersistedCookies: Boolean,
        session: NeteaseRequestSession
    ): Request {
        val requestUrl = url.toHttpUrl()

        NPLogger.d("NERI-NeteaseClient", "call $url, $method, $mode")
        val bodyParams: Map<String, String> = when (mode) {
            CryptoMode.WEAPI -> NeteaseCrypto.weApiEncrypt(params)
            CryptoMode.EAPI  -> NeteaseCrypto.eApiEncrypt(requestUrl.encodedPath, params)
            CryptoMode.LINUX -> NeteaseCrypto.linuxApiEncrypt(params)
            CryptoMode.API   -> params.mapValues { it.value.toString() }
        }

        var reqUrl = requestUrl
        val builder = Request.Builder()
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
            .header("Connection", "keep-alive")
            .header("Referer", "https://music.163.com")
            .header("Host", requestUrl.host)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 10; NeriPlayer) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")

        // WEAPI 的 csrf_token 优先用持久化 Cookie, 再回退本地 CookieJar
        if (mode == CryptoMode.WEAPI) {
            val csrf = if (usePersistedCookies) {
                session.requestCookiesForUrl(requestUrl)["__csrf"].orEmpty()
            } else {
                ""
            }
            reqUrl = requestUrl.newBuilder()
                .setQueryParameter("csrf_token", csrf)
                .build()
        }

        builder.url(reqUrl)

        when (method.uppercase(Locale.ROOT)) {
            "POST" -> {
                val formBodyBuilder = FormBody.Builder(StandardCharsets.UTF_8)
                bodyParams.forEach { (k, v) -> formBodyBuilder.add(k, v) }
                builder.post(formBodyBuilder.build())
            }
            "GET" -> {
                val urlBuilder = reqUrl.newBuilder()
                bodyParams.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
                builder.url(urlBuilder.build())
            }
            else -> throw IllegalArgumentException("不支持的请求方法: $method")
        }

        return builder.build()
    }

    @Throws(IOException::class)
    private fun executeRequest(client: OkHttpClient, request: Request): String {
        client.newCall(request).execute().use { resp ->
            return readResponseString(resp)
        }
    }

    private suspend fun executeRequestCancellable(client: OkHttpClient, request: Request): String {
        return client.newCall(request).awaitResponse(::readResponseString)
    }

    private fun readResponseString(response: Response): String {
        val responseBody = response.body
        val encoding = response.header("Content-Encoding")?.lowercase(Locale.ROOT)
        val bytes = when (encoding) {
            "br" -> BrotliInputStream(responseBody.byteStream()).use {
                it.readBytesLimited(MAX_RESPONSE_BYTES)
            }
            "gzip" -> GZIPInputStream(responseBody.byteStream()).use {
                it.readBytesLimited(MAX_RESPONSE_BYTES)
            }
            else -> responseBody.byteStream().use { it.readBytesLimited(MAX_RESPONSE_BYTES) }
        }
        if (response.code == HTTP_TOO_MANY_REQUESTS) throw NeteaseThrottledException(response.code, serverMessage = null)
        if (!response.isSuccessful) {
            val message = String(bytes, StandardCharsets.UTF_8)
            throw IOException("HTTP ${response.code}: $message")
        }
        return logNeteaseRejection(response.request.url.encodedPath, String(bytes, StandardCharsets.UTF_8))
    }

    @Throws(IOException::class)
    fun callWeApi(path: String, params: Map<String, Any>, usePersistedCookies: Boolean = true): String {
        val p = if (path.startsWith("/")) path else "/$path"
        val url = "https://music.163.com/weapi$p"
        return request(url, params, CryptoMode.WEAPI, "POST", usePersistedCookies)
    }

    @Throws(IOException::class)
    fun callEApi(
        path: String,
        params: Map<String, Any>,
        usePersistedCookies: Boolean = true,
        retryHttp1OnStreamReset: Boolean = false
    ): String {
        val p = if (path.startsWith("/")) path else "/$path"
        val url = "https://interface.music.163.com/eapi$p"
        return request(
            url = url,
            params = params,
            mode = CryptoMode.EAPI,
            method = "POST",
            usePersistedCookies = usePersistedCookies,
            retryHttp1OnStreamReset = retryHttp1OnStreamReset
        )
    }

    @Throws(IOException::class)
    fun callLinuxApi(path: String, params: Map<String, Any>, usePersistedCookies: Boolean = true): String {
        val p = if (path.startsWith("/")) path else "/$path"
        val url = "https://music.163.com/api$p"
        return request(url, params, CryptoMode.LINUX, "POST", usePersistedCookies)
    }

    // 业务接口
    @Throws(IOException::class)
    fun getRecommendedPlaylists(
        limit: Int = 30,
        usePersistedCookies: Boolean = true
    ): String {
        val url = "https://music.163.com/weapi/personalized/playlist"
        val params = mapOf("limit" to limit.toString())
        return request(url, params, CryptoMode.WEAPI, "POST", usePersistedCookies = usePersistedCookies)
    }

    @Throws(IOException::class)
    fun getDailyRecommendedPlaylists(): String {
        return callWeApi("/v1/discovery/recommend/resource", emptyMap(), usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getDailyRecommendedSongs(afresh: Boolean = false): String {
        return callWeApi(
            "/v3/discovery/recommend/songs",
            mapOf("afresh" to afresh.toString()),
            usePersistedCookies = true
        )
    }

    @Throws(IOException::class)
    fun getPersonalFmSongs(): String {
        return callWeApi("/v1/radio/get", emptyMap(), usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getPersonalizedNewSongs(
        limit: Int = 30,
        usePersistedCookies: Boolean = true
    ): String {
        val params = mapOf(
            "type" to "recommend",
            "limit" to limit.toString(),
            "areaId" to "0"
        )
        return callWeApi("/personalized/newsong", params, usePersistedCookies = usePersistedCookies)
    }

    @Throws(IOException::class)
    fun getTopPlaylists(
        cat: String = "全部",
        order: String = "hot",
        limit: Int = 30,
        offset: Int = 0,
        usePersistedCookies: Boolean = true
    ): String {
        val params = mapOf<String, Any>(
            "cat" to cat,
            "order" to order,
            "limit" to limit.toString(),
            "offset" to offset.toString(),
            "total" to "true"
        )
        return callWeApi("/playlist/list", params, usePersistedCookies = usePersistedCookies)
    }

    /** 海外出口返回的加密结果会在这里解开，调用方拿到的始终是明文结构；网页搜索要求登录时改走 PC 端搜索 */
    @Throws(IOException::class)
    fun searchSongs(
        keyword: String,
        limit: Int = 30,
        offset: Int = 0,
        type: Int = 1,
        usePersistedCookies: Boolean = true
    ): String {
        val params = buildNeteaseSearchParams(keyword, limit, offset, type)
        val web = decodeNeteaseAbroadSearchResponse(
            request(NETEASE_SEARCH_URL, params, CryptoMode.WEAPI, "POST", usePersistedCookies)
        )
        if (!isNeteaseWebSearchLoginRequired(web)) return web
        return decodeNeteaseAbroadSearchResponse(
            request(NETEASE_PC_SEARCH_URL, params, CryptoMode.EAPI, "POST", usePersistedCookies)
        )
    }

    /** 业务码非 200 时抛出 [NeteaseApiException]，避免风控、限流被当成“没有结果” */
    @Throws(IOException::class)
    suspend fun searchSongsCancellable(
        keyword: String,
        limit: Int = 30,
        offset: Int = 0,
        type: Int = 1,
        usePersistedCookies: Boolean = true
    ): String {
        val params = buildNeteaseSearchParams(keyword, limit, offset, type)
        val web = decodeNeteaseAbroadSearchResponse(
            requestCancellable(NETEASE_SEARCH_URL, params, CryptoMode.WEAPI, "POST", usePersistedCookies)
        )
        val decoded = if (!isNeteaseWebSearchLoginRequired(web)) web else decodeNeteaseAbroadSearchResponse(
            requestCancellable(NETEASE_PC_SEARCH_URL, params, CryptoMode.EAPI, "POST", usePersistedCookies)
        )
        neteaseApiFailureOrNull(JSONObject(decoded))?.let { throw it }
        return decoded
    }

    /**
     * 听歌识曲。[fingerprint] 是 Base64 编码的声音指纹，[seconds] 只能取接口认得的几档时长。
     *
     * 接口不要求登录，这里也不带 Cookie：周围在放什么歌不该和账号连在一起。
     */
    @Throws(IOException::class)
    suspend fun matchAudioCancellable(fingerprint: String, seconds: Int): String {
        val session = sessionStore.currentSession()
        val request = buildRequest(
            url = NETEASE_AUDIO_MATCH_URL,
            params = neteaseAudioMatchParams(fingerprint, seconds),
            mode = CryptoMode.API,
            method = "POST",
            usePersistedCookies = false,
            session = session
        )
        val raw = executeRequestCancellable(ownCookieClient(session, once = false), request)
        neteaseApiFailureOrNull(JSONObject(raw))?.let { throw it }
        return raw
    }

    /**
     * 获取下载链接
     * 如果已登录但拿不到 URL, 先预热拿 __csrf 再重试一次
     * @param songId 歌曲 ID
     * @param level 音质 (standard, exhigh, lossless, hires, jyeffect(高清环绕声), sky(沉浸环绕声), jymaster(超清母带))
     * */
    @Throws(IOException::class)
    fun getSongDownloadUrl(songId: Long, level: String = "lossless"): String {
        fun call(usePersistedCookies: Boolean): String {
            val params = mutableMapOf<String, Any>(
                "ids" to "[$songId]",
                "level" to level,
                "encodeType" to "flac",
            )
            return callEApi(
                "/song/enhance/player/url/v1",
                params,
                usePersistedCookies = usePersistedCookies,
                retryHttp1OnStreamReset = true
            )
        }

        val preferPersistedCookies = hasLogin()
        var resp = call(usePersistedCookies = preferPersistedCookies)
        return try {
            val code = JSONObject(resp).optInt("code", -1)
            if (code == 301 && hasLogin()) {
                try { ensureWeapiSession() } catch (e: Exception) { NPLogger.fallback("NERI-NeteaseClient", "getSongDownloadUrl($songId) session preheat failed after code=301", e) }
                resp = call(usePersistedCookies = true)
            }
            resp
        } catch (e: Exception) {
            NPLogger.fallback("NERI-NeteaseClient", "getSongDownloadUrl($songId) retry failed, keep first response", e); resp
        }
    }

    @Throws(IOException::class)
    fun getSongUrl(songId: Long, bitrate: Int = 320000): String {
        val url = "https://music.163.com/weapi/song/enhance/player/url"
        val params = mutableMapOf<String, Any>(
            "ids" to "[$songId]",
            "br" to bitrate.toString()
        )
        return request(url, params, CryptoMode.WEAPI, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getSongDetail(ids: List<Long>): String {
        require(ids.isNotEmpty()) { "ids must not be empty" }
        val url = "https://music.163.com/weapi/v3/song/detail"
        val idsParam = ids.joinToString(",")
        val detailParam = ids.joinToString(
            separator = ",",
            prefix = "[",
            postfix = "]"
        ) { id -> """{"id":$id}""" }
        val params = mapOf(
            "c" to detailParam,
            "ids" to "[$idsParam]"
        )
        return request(url, params, CryptoMode.WEAPI, "POST", usePersistedCookies = true)
    }

    suspend fun getSongDetailCancellable(ids: List<Long>): String {
        require(ids.isNotEmpty()) { "ids must not be empty" }
        val url = "https://music.163.com/weapi/v3/song/detail"
        // 拼接大批量参数期间可能切换账号，请求仍归发起时的会话
        val session = sessionStore.currentSession()
        val params = withContext(Dispatchers.Default) {
            val idsParam = ids.joinToString(",")
            val detailParam = ids.joinToString(",", "[", "]") { id -> """{"id":$id}""" }
            mapOf("c" to detailParam, "ids" to "[$idsParam]")
        }
        return requestCancellable(url, params, session = session)
    }

    @Throws(IOException::class)
    fun getUserPlaylists(userId: Long, offset: Int = 0, limit: Int = 30): String {
        val url = "https://music.163.com/weapi/user/playlist"
        val params = mutableMapOf<String, Any>(
            "uid" to userId.toString(),
            "offset" to offset.toString(),
            "limit" to limit.toString(),
            "includeVideo" to "true"
        )
        return request(url, params, CryptoMode.WEAPI, "POST", usePersistedCookies = true)
    }

    /**
     * 分页获取用户云盘歌曲
     * @param offset 偏移量
     * @param limit 单页数量
     */
    suspend fun getCloudSongsCancellable(offset: Int = 0, limit: Int = 200): String {
        return requestCancellable(
            url = "https://music.163.com/weapi/v1/cloud/get",
            params = buildNeteaseCloudParams(offset, limit),
            mode = CryptoMode.WEAPI,
            method = "POST",
            usePersistedCookies = true
        )
    }

    @Throws(IOException::class)
    fun getUserAlbums(userId: Long, offset: Int = 0, limit: Int = 30): String {
        val url = "https://interface3.music.163.com/eapi/mine/rn/resource/list"
        val params = mutableMapOf<String, Any>(
            "userId" to userId.toString(),
            "offset" to offset.toString(),
            "limit" to limit.toString(),
            "pageType" to "3",
            "needRcmd" to "0",
            "isVistor" to "false",
            "includeStarPodcast" to "true"
        )
        return request(url, params, CryptoMode.EAPI, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getAlbumDetail(albumId: Long, n: Int = 100000, s: Int = 8): String {
        require(albumId > 0L) { "albumId must be positive" }
        val url = "https://interface.music.163.com/weapi/v1/album/$albumId"
        val params = mutableMapOf<String, Any>(
            "n" to n.toString(),
            "s" to s.toString()
        )
        return request(
            url = url,
            params = params,
            mode = CryptoMode.WEAPI,
            method = "POST",
            usePersistedCookies = true,
            retryHttp1OnStreamReset = true
        )
    }

    @Throws(IOException::class)
    fun getFollowedArtists(offset: Int = 0, limit: Int = 50): String {
        val params = buildNeteaseFollowedArtistsParams(offset, limit)
        return request(
            "https://music.163.com/weapi/artist/sublist",
            params,
            CryptoMode.WEAPI,
            "POST",
            usePersistedCookies = true
        )
    }

    @Throws(IOException::class)
    fun getArtistDetail(artistId: Long): String {
        val url = "https://music.163.com/api/artist/head/info/get"
        val params = mapOf("id" to artistId.toString())
        return request(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getArtistSongs(
        artistId: Long,
        order: String = "hot",
        offset: Int = 0,
        limit: Int = 50
    ): String {
        val url = "https://music.163.com/api/v1/artist/songs"
        val params = mapOf(
            "id" to artistId.toString(),
            "private_cloud" to "true",
            "work_type" to "1",
            "order" to order,
            "offset" to offset.toString(),
            "limit" to limit.toString()
        )
        return request(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getArtistAlbums(
        artistId: Long,
        offset: Int = 0,
        limit: Int = 30
    ): String {
        val url = "https://music.163.com/api/artist/albums/$artistId"
        val params = mapOf(
            "limit" to limit.toString(),
            "offset" to offset.toString(),
            "total" to "true"
        )
        return request(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun getPlaylistDetail(playlistId: Long, n: Int = 100000, s: Int = 8): String {
        val url = "https://music.163.com/api/v6/playlist/detail"
        val params = mutableMapOf<String, Any>(
            "id" to playlistId.toString(),
            "n" to n.toString(),
            "s" to s.toString()
        )
        return request(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    suspend fun getPlaylistDetailCancellable(
        playlistId: Long,
        n: Int = 100000,
        s: Int = 8
    ): String {
        val url = "https://music.163.com/api/v6/playlist/detail"
        val params = mapOf<String, Any>(
            "id" to playlistId.toString(),
            "n" to n.toString(),
            "s" to s.toString()
        )
        return requestCancellable(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    /** 雷达普通详情接口返回当前推荐周期的标题和封面，曲目仍由 v6 接口加载 */
    suspend fun getRadarPlaylistMetadataCancellable(playlistId: Long): String {
        val url = "https://music.163.com/api/playlist/detail"
        val params = buildNeteaseRadarPlaylistMetadataParams(playlistId)
        return requestCancellable(url, params, CryptoMode.API, "POST", usePersistedCookies = true)
    }

    @Throws(IOException::class)
    fun addSongsToPlaylist(playlistId: Long, songIds: List<Long>): String {
        return callWeApi(
            path = "/playlist/manipulate/tracks",
            params = buildNeteasePlaylistAddTracksParams(playlistId, songIds),
            usePersistedCookies = true
        )
    }

    internal fun createVerifiedPlaylistAdder(
        playlistId: Long,
        once: Boolean = false,
        beforeWrite: (() -> Unit)? = null
    ): (suspend (List<Long>) -> String?)? {
        val session = sessionStore.currentSession()
        if (!session.hasLogin()) return null
        var verificationRequested = false
        var checkToken = ""
        return add@{ songIds ->
            if (sessionStore.currentSession() !== session) return@add "{\"code\":301}"
            if (!verificationRequested) {
                verificationRequested = true
                checkToken = playlistVerificationToken()
            }
            if (sessionStore.currentSession() !== session) return@add "{\"code\":301}"
            if (checkToken.isBlank()) return@add null
            requestVerifiedPlaylistAdd(
                session,
                buildNeteasePlaylistAddTracksParams(playlistId, songIds, checkToken),
                once,
                beforeWrite
            )
        }
    }

    private suspend fun requestVerifiedPlaylistAdd(
        session: NeteaseRequestSession,
        params: Map<String, Any>,
        once: Boolean,
        beforeWrite: (() -> Unit)?
    ): String {
        suspend fun addBatch(): String = requestCancellable(
            url = "https://music.163.com/weapi/playlist/manipulate/tracks",
            params = params,
            session = session,
            once = once,
            beforeWrite = beforeWrite
        )
        val response = addBatch()
        if (runCatching { JSONObject(response).optInt("code") }.getOrNull() != 301) return response
        if (sessionStore.currentSession() !== session) return "{\"code\":301}"
        try {
            withContext(Dispatchers.IO) { ensureWeapiSession(session) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-NeteaseClient", "Verified playlist session refresh failed", error)
        }
        if (sessionStore.currentSession() !== session) return "{\"code\":301}"
        return addBatch()
    }

    private suspend fun playlistVerificationToken(): String {
        return try {
            // 歌单写入与评论沿用同一个网页业务校验令牌
            commentCheckToken()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-NeteaseClient", "Playlist verification unavailable", error)
            ""
        }
    }

    @Throws(IOException::class)
    fun getHighQualityPlaylists(
        cat: String = "全部",
        limit: Int = 50,
        before: Long = 0L
    ): String {
        val params = mapOf<String, Any>(
            "cat" to cat,
            "limit" to limit,
            "lasttime" to before,
            "total" to true
        )
        return callWeApi("/playlist/highquality/list", params, usePersistedCookies = true)
    }

    /**
     * 获取用户创建的歌单
     * @param userId 用户 ID; 传 0 时自动使用当前登录用户 ID
     * @param offset 偏移量, 分页用
     * @param limit  每页返回数量
     */
    @Throws(IOException::class)
    fun getUserCreatedPlaylists(userId: Long, offset: Int = 0, limit: Int = 1000): String {
        val uid = if (userId == 0L) getCurrentUserId() else userId
        val raw = getUserPlaylists(uid, offset, limit)
        return try {
            val root = JSONObject(raw)
            val code = root.optInt("code", 200)
            val list = root.optJSONArray("playlist") ?: JSONArray()
            val created = JSONArray()
            for (i in 0 until list.length()) {
                val pl = list.optJSONObject(i) ?: continue
                val subscribed = pl.optBoolean("subscribed", false)
                val creatorId = pl.optJSONObject("creator")?.optLong("userId") ?: -1L
                if (creatorId == uid || !subscribed) {
                    created.put(pl)
                }
            }
            JSONObject().apply {
                put("code", code)
                put("playlist", created)
                put("count", created.length())
            }.toString()
        } catch (e: Exception) {
            NPLogger.w("NERI-NeteaseClient", "getUserCreatedPlaylists response could not be parsed, responseChars=${raw.length}", e); """{ "code": 500, "msg": ${jsonQuote(e.message ?: "parse error")} }"""
        }
    }

    /**
     * 获取用户收藏的专辑
     * @param userId 用户 ID; 传 0 时自动使用当前登录用户 ID
     * @param offset 偏移量, 分页用
     * @param limit  每页返回数量
     */
    @Throws(IOException::class)
    fun getUserStaredAlbums(userId: Long, offset: Int = 0, limit: Int = 1000): String {
        val uid = if (userId == 0L) getCurrentUserId() else userId
        val raw = getUserAlbums(uid, offset, limit)
        return try {
            val root = JSONObject(raw)
            val code = root.optInt("code", 200)
            val list = root.optJSONObject("data")?.optJSONObject("mainCollectInfo")?.optJSONObject("mineAllTabDto")?.optJSONArray("dataList") ?: JSONArray()
            val created = JSONArray()
            for (i in 0 until list.length()) {
                val pl = list.optJSONObject(i) ?: continue
                created.put(pl)
                
            }
            JSONObject().apply {
                put("code", code)
                put("playlist", created)
                put("count", created.length())
            }.toString()
        } catch (e: Exception) {
            NPLogger.w("NERI-NeteaseClient", "getUserStaredAlbums response could not be parsed, responseChars=${raw.length}", e); """{ "code": 500, "msg": ${jsonQuote(e.message ?: "parse error")} }"""
        }
    }
    
    /**
     * 获取用户收藏的歌单
     * @param userId 用户 ID; 传 0 时自动使用当前登录用户 ID
     * @param offset 偏移量, 分页用
     * @param limit  每页返回数量
     */
    @Throws(IOException::class)
    fun getUserSubscribedPlaylists(userId: Long, offset: Int = 0, limit: Int = 1000): String {
        val uid = if (userId == 0L) getCurrentUserId() else userId
        val raw = getUserPlaylists(uid, offset, limit)
        return try {
            val root = JSONObject(raw)
            val code = root.optInt("code", 200)
            val list = root.optJSONArray("playlist") ?: JSONArray()
            val subs = JSONArray()
            for (i in 0 until list.length()) {
                val pl = list.optJSONObject(i) ?: continue
                if (pl.optBoolean("subscribed", false)) subs.put(pl)
            }
            JSONObject().apply {
                put("code", code)
                put("playlist", subs)
                put("count", subs.length())
            }.toString()
        } catch (e: Exception) {
            NPLogger.w("NERI-NeteaseClient", "getUserSubscribedPlaylists response could not be parsed, responseChars=${raw.length}", e); """{ "code": 500, "msg": ${jsonQuote(e.message ?: "parse error")} }"""
        }
    }

    /**
     * 获取"我喜欢的音乐"歌单 ID
     * @param userId 用户 ID; 传 0 时自动使用当前登录用户 ID
     */
    @Throws(IOException::class)
    fun getLikedPlaylistId(userId: Long): String {
        val uid = if (userId == 0L) getCurrentUserId() else userId
        val raw = getUserPlaylists(uid, 0, 1000)
        return try {
            val root = JSONObject(raw)
            if (root.optInt("code", -1) != 200) return raw
            val list = root.optJSONArray("playlist")
                ?: return """{ "code": 500, "msg": "invalid playlist response" }"""
            var likedId: Long? = null
            for (i in 0 until list.length()) {
                val pl = list.optJSONObject(i) ?: continue
                val specialType = pl.optInt("specialType", 0)
                val creatorId = pl.optJSONObject("creator")?.optLong("userId") ?: -1L
                val playlistId = pl.optLong("id", 0L)
                if (creatorId == uid && specialType == 5 && playlistId > 0L) {
                    likedId = playlistId
                    break
                }
            }
            if (likedId != null) {
                """{ "code": 200, "playlistId": $likedId }"""
            } else {
                """{ "code": 404, "msg": "liked playlist not found", "neriplayerLikedPlaylistNotFound": true }"""
            }
        } catch (e: Exception) {
            NPLogger.w("NERI-NeteaseClient", "getLikedPlaylistId response could not be parsed, responseChars=${raw.length}", e); """{ "code": 500, "msg": ${jsonQuote(e.message ?: "parse error")} }"""
        }
    }

    /**
     * 喜欢/取消喜欢一首歌
     * @param songId 歌曲 ID
     * @param like 是否喜欢 (true=喜欢, false=取消喜欢)
     * @param time 可选播放时长, 默认 3
     */
    @Throws(IOException::class)
    fun likeSong(songId: Long, like: Boolean = true, time: Long? = null): String {
        return callWeApi("/radio/like", buildSongLikeParams(songId, like, time), usePersistedCookies = true)
    }

    /** [once] 为 true 时每个请求只发一次，网络断在半路就算失败 */
    fun openFavoriteSession(once: Boolean = false): FavoriteSession? =
        sessionStore.currentSession().takeIf { it.hasLogin() }?.let { FavoriteSession(it, once) }

    inner class FavoriteSession internal constructor(
        private val session: NeteaseRequestSession,
        private val once: Boolean = false
    ) {
        val isCurrent: Boolean
            get() = sessionStore.currentSession() === session

        fun accountId(): Long = validate {
            val response = requestFavoriteEndpoint(session, "/w/nuser/account/get", emptyMap())
            parseCurrentUserId(response).also { check(it > 0L) }
        }

        fun likedIds(accountId: Long): Set<Long> = validate {
            val response = JSONObject(
                requestFavoriteEndpoint(session, "/song/like/get", mapOf("uid" to accountId.toString()))
            )
            check(response.optInt("code") == 200) { "Could not read NetEase favorites" }
            val ids = response.getJSONArray("ids")
            val result = ArrayList<Long>(ids.length())
            for (index in 0 until ids.length()) {
                result.add(ids.getLong(index).also { check(it > 0L) })
            }
            result.toSet()
        }

        fun setLiked(songId: Long, liked: Boolean) {
            validate {
                val response = JSONObject(requestSongLike(session, buildSongLikeParams(songId, liked), once))
                val alreadyLiked = liked && response.optInt("code") == NETEASE_SONG_ALREADY_LIKED_CODE
                if (!alreadyLiked) requireFavoriteSaved(response)
            }
        }

        /**
         * 收藏要带现取的校验令牌，拿不到时照常发送，由网易云决定接不接受。
         *
         * 取令牌要好几秒，[stillWanted] 在真正发送前再问一次；返回 false 表示没有发送。
         */
        suspend fun setPlaylistSubscribed(
            playlistId: Long,
            subscribed: Boolean,
            stillWanted: suspend () -> Boolean = { true }
        ): Boolean {
            require(playlistId > 0L)
            // 每一步都可能等很久，分开核对账号，换过账号就不再往下走
            validate {
                withContext(Dispatchers.IO) {
                    ensureWeapiSessionIfNeeded(session, CryptoMode.WEAPI, usePersistedCookies = true)
                }
            }
            // 网页卡住时脚本可能一直没有回音，不能让后面的同步跟着等
            val checkToken = if (!subscribed) "" else validate {
                withTimeoutOrNull(PLAYLIST_TOKEN_TIMEOUT_MS.milliseconds) { playlistVerificationToken() }.orEmpty()
            }
            if (!stillWanted()) return false
            validate {
                val cookies = session.requestCookiesForUrl(neteaseMainUrl)
                val request = buildNeteasePlaylistSubscriptionRequest(playlistId, subscribed, cookies, checkToken)
                val response = JSONObject(executeRequestCancellable(ownCookieClient(session, once), request))
                val alreadySubscribed =
                    subscribed && response.optInt("code") == NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE
                if (!alreadySubscribed) requireFavoriteSaved(response)
            }
            return true
        }

        /** 新歌单只有自己看得到，返回编号 */
        fun createPlaylist(title: String): Long = validate {
            val params = mapOf("name" to title, "privacy" to PRIVATE_PLAYLIST, "type" to "NORMAL")
            writeFavorite("/playlist/create", params).optLong("id").also { check(it > 0L) { "NetEase named no new playlist" } }
        }

        fun removeFromPlaylist(playlistId: Long, songIds: List<Long>) {
            val params = buildNeteasePlaylistAddTracksParams(playlistId, songIds, operation = "del")
            validate { writeFavorite("/playlist/manipulate/tracks", params) }
        }

        private fun writeFavorite(path: String, params: Map<String, Any>): JSONObject =
            requireFavoriteSaved(JSONObject(requestFavoriteEndpoint(session, path, params, once)))

        private fun requireFavoriteSaved(response: JSONObject): JSONObject {
            if (response.optInt("code") != 200) {
                throw neteaseApiFailureOrNull(response) ?: IOException("NetEase favorite response has no code")
            }
            return response
        }

        fun addToPlaylist(playlistId: Long, songIds: List<Long>): String = addToPlaylist(playlistId, songIds, null)

        internal fun addToPlaylist(playlistId: Long, songIds: List<Long>, beforeWrite: (() -> Unit)?): String = validate {
            requestFavoriteEndpoint(
                session, "/playlist/manipulate/tracks", buildNeteasePlaylistAddTracksParams(playlistId, songIds), once, beforeWrite
            )
        }

        private inline fun <T> validate(request: () -> T): T {
            check(isCurrent) { "NetEase account changed" }
            val result = request()
            check(isCurrent) { "NetEase account changed" }
            return result
        }
    }

    private fun requestFavoriteEndpoint(
        session: NeteaseRequestSession,
        path: String,
        params: Map<String, Any>,
        once: Boolean = false,
        beforeWrite: (() -> Unit)? = null
    ): String = requestForSession(
        session, "https://music.163.com/weapi$path", params, CryptoMode.WEAPI, "POST",
        usePersistedCookies = true, once = once, beforeWrite = beforeWrite
    )

    /**
     * 给自己写好 Cookie 的请求用。会话的 CookieJar 会混进默认的 os=pc / appver，和请求自称的身份对不上；
     * 手工放进请求头的 Cookie 跟着重定向走，会把登录凭据带到别的地址。
     */
    private fun ownCookieClient(session: NeteaseRequestSession, once: Boolean): OkHttpClient =
        (if (once) session.onceClient else session.okHttpClient).newBuilder()
            .cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()

    internal fun createSongLiker(once: Boolean = false, beforeWrite: (() -> Unit)? = null): (Long) -> String {
        val session = sessionStore.currentSession()
        // 发出去却没拿到答复的歌曲可能已经写进去了，再试时不能走网页端
        val answered = mutableMapOf<Long, Boolean>()
        return { songId ->
            if (!session.hasLogin() || sessionStore.currentSession() !== session) {
                "{\"code\":301}"
            } else {
                val webAllowed = answered[songId] != false
                answered[songId] = false
                requestSongLike(session, buildSongLikeParams(songId), once, webAllowed, beforeWrite).also {
                    answered[songId] = isNeteaseLikeAnswered(it)
                }
            }
        }
    }

    /**
     * 先走桌面端接口，它不认或连不上时再用原来的网页端接口。
     * 已经喜欢过的歌曲在桌面端再发一次只会回 502，在网页端被拒绝却会一起取消，所以可能写进去过的歌曲
     * 要把 [webAllowed] 设为 false。
     */
    private fun requestSongLike(
        session: NeteaseRequestSession,
        params: Map<String, Any>,
        once: Boolean,
        webAllowed: Boolean = true,
        beforeWrite: (() -> Unit)? = null
    ): String {
        val identity = NeteaseScrobbleIdentity(
            musicU = session.persistedCookiesSnapshot()["MUSIC_U"].orEmpty(),
            sessionCookies = session.requestCookiesForUrl(neteaseMainUrl),
            deviceName = deviceName()
        )
        val request = buildNeteaseDesktopLikeRequest(identity, params, System.currentTimeMillis())
        beforeWrite?.invoke()
        val response = try {
            ownCookieClient(session, once).newCall(request).execute().use { answer ->
                if (webAllowed && isNeteaseDesktopLikeRefused(answer.code)) null else readResponseString(answer)
            }
        } catch (error: IOException) {
            if (!webAllowed || !error.isConnectionNeverMade()) throw error
            null
        }
        if (response != null && !(webAllowed && isNeteaseDesktopLikeRefused(response))) return response
        // 等待期间可能换了账号，不能再往原来的账号写一次
        check(sessionStore.currentSession() === session) { "NetEase account changed" }
        NPLogger.i("NERI-NeteaseClient", "Desktop like not accepted, trying the web endpoint")
        return requestFavoriteEndpoint(session, "/radio/like", params, once, beforeWrite)
    }

    private fun buildSongLikeParams(
        songId: Long,
        like: Boolean = true,
        time: Long? = null
    ): Map<String, Any> {
        return mapOf(
            "alg" to "itembased",
            "trackId" to songId.toString(),
            "like" to like,
            "time" to (time ?: 3L).toString()
        )
    }

    private val scrobbleUploader = NeteaseScrobbleUploader()

    /**
     * 听歌打卡，计入网易云的最近播放与听歌排行。
     * 未登录时直接跳过；未被接收只抛出异常交给调用方记录，不能当作登录失效处理。
     * durationSec 未知时传 0；completed 表示自然播完而不是中途切走；
     * deviceName 是本机名称，网易云的播放记录按它显示设备。
     */
    @Throws(IOException::class)
    suspend fun scrobbleSongCancellable(
        songId: Long,
        listenedSec: Long,
        durationSec: Long,
        completed: Boolean,
        deviceName: String
    ) {
        val session = sessionStore.currentSession()
        val musicU = session.persistedCookiesSnapshot()["MUSIC_U"]?.takeIf { it.isNotBlank() } ?: return
        withContext(Dispatchers.IO) { ensureWeapiSessionIfNeeded(session, CryptoMode.WEAPI, usePersistedCookies = true) }
        val identity = NeteaseScrobbleIdentity(musicU, session.requestCookiesForUrl(neteaseMainUrl), deviceName)
        // Cookie 必须与加密元数据里的设备配置一致，不能让会话 CookieJar 混进网页端的 os=pc / appver
        val client = session.okHttpClient.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        scrobbleUploader.upload(identity, NeteaseScrobble(songId, listenedSec, durationSec, completed)) { request ->
            executeRequestCancellable(client, request)
        }
    }

    /**
     * 获取当前登录用户的账户信息 (包含 userId)
     */
    @Throws(IOException::class)
    fun getCurrentUserAccount(): String {
        return callWeApi("/w/nuser/account/get", emptyMap(), usePersistedCookies = true)
    }

    /**
     * 获取当前登录用户的 userId
     */
    @Throws(IOException::class)
    fun getCurrentUserId(): Long {
        return parseCurrentUserId(getCurrentUserAccount())
    }

    private fun parseCurrentUserId(raw: String): Long {
        val root = JSONObject(raw)
        if (root.optInt("code", -1) != 200) {
            throw IllegalStateException("获取用户信息失败: $raw")
        }
        val profile = root.optJSONObject("profile")
        return profile?.optLong("userId")
            ?: throw IllegalStateException("未找到 userId: $raw")
    }

    @Throws(IOException::class)
    fun getLyricNew(
        songId: Long,
    ): String {
        val params = mutableMapOf<String, Any>(
            "id" to songId.toString(),
            "cp" to "false",
            "lv" to 0,
            "tv" to 1,
            "rv" to 0,
            "yv" to 1,
            "ytv" to 1,
            "yrv" to 0,
        )

        fun call(): String = this.callEApi(
            "/song/lyric/v1",
            params,
            usePersistedCookies = true,
            retryHttp1OnStreamReset = true
        )

        var resp = call()
        try {
            val code = JSONObject(resp).optInt("code", 200)
            if (code == 301 && this.hasLogin()) {
                try { this.ensureWeapiSession() } catch (e: Exception) { NPLogger.fallback("NERI-NeteaseClient", "getLyricNew($songId) session preheat failed after code=301", e) }
                resp = call()
            }
        } catch (e: Exception) { NPLogger.fallback("NERI-NeteaseClient", "getLyricNew($songId) retry failed, keep first response", e) }
        return resp
    }

    // 最新排序必须使用上一页的游标，不能用 offset 替代时间边界
    // 播客的评论接口相同，[thread] 决定前面的编号是歌曲、节目还是播客的
    suspend fun getSongCommentsCancellable(
        songId: Long,
        page: Int = 1,
        pageSize: Int = 20,
        sortType: Int = 2,
        cursor: String? = null,
        thread: NeteaseCommentThread = NeteaseCommentThread.SONG,
    ): String {
        require(songId > 0L) { "songId 必须为正数" }
        require(page > 0 && pageSize in 1..100)
        require(sortType in setOf(2, 3, 99))
        require(sortType != 3 || page == 1 || !cursor.isNullOrBlank())
        val offset = (page.toLong() - 1L) * pageSize
        val nextCursor = when (sortType) {
            2 -> "normalHot#$offset"
            3 -> if (page == 1) "0" else requireNotNull(cursor)
            else -> offset.toString()
        }
        return requestCancellable(
            url = "https://music.163.com/api/v2/resource/comments",
            params = mapOf(
                "threadId" to thread.prefix + songId,
                "pageNo" to page,
                "pageSize" to pageSize,
                "sortType" to sortType,
                "cursor" to nextCursor,
                "showInner" to true
            ),
            mode = CryptoMode.API,
        )
    }

    suspend fun setSongCommentLiked(
        songId: Long,
        commentId: String,
        liked: Boolean,
        thread: NeteaseCommentThread = NeteaseCommentThread.SONG
    ): String {
        require(songId > 0L && (commentId.toLongOrNull() ?: 0L) > 0L)
        val session = sessionStore.currentSession()
        if (!session.hasLogin()) return "{\"code\":301}"
        withContext(Dispatchers.IO) {
            ensureWeapiSessionIfNeeded(session, CryptoMode.WEAPI, usePersistedCookies = true)
        }
        val checkToken = commentCheckToken()
        if (sessionStore.currentSession() !== session) return "{\"code\":301}"
        check(checkToken.isNotBlank()) { "NetEase comment verification unavailable" }
        val action = if (liked) "like" else "unlike"
        return requestCancellable(
            url = "https://music.163.com/weapi/v1/comment/$action",
            params = mapOf(
                "threadId" to thread.prefix + songId,
                "commentId" to commentId,
                "like" to liked,
                "checkToken" to checkToken,
                "csrf_token" to session.requestCookiesForUrl(neteaseMainUrl)["__csrf"].orEmpty()
            ),
            mode = CryptoMode.WEAPI,
            session = session
        )
    }

    suspend fun getSongCommentReplies(
        songId: Long,
        rootId: String,
        pageSize: Int,
        cursor: String?,
        thread: NeteaseCommentThread = NeteaseCommentThread.SONG
    ): String {
        require(songId > 0L && (rootId.toLongOrNull() ?: 0L) > 0L)
        require(pageSize in 1..100)
        return requestCancellable(
            url = "https://music.163.com/weapi/resource/comment/floor/get",
            params = mapOf(
                "threadId" to thread.prefix + songId,
                "parentCommentId" to rootId,
                "limit" to pageSize,
                "time" to (cursor ?: "-1")
            )
        )
    }

    suspend fun sendSongComment(
        songId: Long,
        content: String,
        replyToId: String? = null,
        thread: NeteaseCommentThread = NeteaseCommentThread.SONG
    ): String {
        require(songId > 0L && content.isNotBlank())
        require(replyToId == null || (replyToId.toLongOrNull() ?: 0L) > 0L)
        val session = sessionStore.currentSession()
        if (!session.hasLogin()) return "{\"code\":301}"
        withContext(Dispatchers.IO) {
            ensureWeapiSessionIfNeeded(session, CryptoMode.WEAPI, usePersistedCookies = true)
        }
        val checkToken = commentCheckToken()
        if (sessionStore.currentSession() !== session) return "{\"code\":301}"
        check(checkToken.isNotBlank()) { "NetEase comment verification unavailable" }
        val path = if (replyToId == null) "resource/comments/add" else "v1/resource/comments/reply"
        val params = mutableMapOf<String, Any>(
            "threadId" to thread.prefix + songId,
            "content" to content,
            "checkToken" to checkToken,
            "csrf_token" to session.requestCookiesForUrl(neteaseMainUrl)["__csrf"].orEmpty()
        )
        replyToId?.let { params["commentId"] = it }
        val request = buildRequest(
            "https://music.163.com/weapi/$path",
            params, CryptoMode.WEAPI, "POST", true, session
        ).let { it.newBuilder().post(requireNotNull(it.body).nonReplayable()).build() }
        // 发评没有幂等键，连接失败时交给用户核对，不能自动重发
        val client = session.okHttpClient.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
        return executeRequestCancellable(client, request)
    }

    /**
     * 歌曲百科基础板块（曲风、语种、BPM、获奖、影视节目等）。
     *
     * 该端点匿名可用；不存在的歌曲同样返回 code=200，但不会带
     * SONG_PLAY_ABOUT_SONG_BASIC 板块，由解析层判定为「暂无资料」。
     */
    suspend fun getSongEncyclopediaSummaryCancellable(songId: Long): String {
        require(songId > 0L) { "songId 必须为正数" }
        return requestCancellable(
            url = "https://music.163.com/api/song/play/about/block/page",
            params = mapOf("songId" to songId.toString()),
            mode = CryptoMode.API,
            method = "GET",
        )
    }

    /** 副歌起止时间。匿名可用；未收录时 `chorus` 为空数组。ids 必须带方括号。 */
    suspend fun getSongChorusCancellable(songId: Long): String {
        require(songId > 0L) { "songId 必须为正数" }
        return requestCancellable(
            url = "https://music.163.com/api/song/chorus",
            params = mapOf("ids" to "[$songId]"),
            mode = CryptoMode.API,
            method = "POST",
        )
    }

    /** 歌曲百科创作团队。匿名可用；无数据时 songCreatorsRoleVos 为 null。 */
    suspend fun getSongCreatorsCancellable(songId: Long): String {
        require(songId > 0L) { "songId 必须为正数" }
        return requestCancellable(
            url = "https://music.163.com/api/song/creators",
            params = mapOf("songId" to songId.toString()),
            mode = CryptoMode.API,
            method = "GET",
        )
    }

    /**
     * 歌曲详情（专辑、发行公司、发行时间、时长、主歌手 id）。
     *
     * ids 必须带方括号（如 `[123,456]`），`requestCancellable` 内部走
     * `addQueryParameter`，OkHttp 会自动完成 `%5B` `%5D` 编码。
     */
    suspend fun getSongDetailByIdsCancellable(songIds: List<Long>): String {
        require(songIds.isNotEmpty()) { "songIds 不能为空" }
        val ids = songIds.joinToString(prefix = "[", postfix = "]") { it.toString() }
        return requestCancellable(
            url = "https://music.163.com/api/song/detail",
            params = mapOf("ids" to ids),
            mode = CryptoMode.API,
            method = "GET",
        )
    }

    /**
     * 艺人简要资料（头像、简介、专辑数、单曲数）。
     *
     * 匿名可用。该端点不返回粉丝数，[EncyclopediaArtistInfo.fansCount] 恒为 null。
     * 艺人不存在时返回 code=404 且无 artist 字段，由解析层返回 null。
     */
    suspend fun getArtistInfoCancellable(artistId: Long): String {
        require(artistId > 0L) { "artistId 必须为正数" }
        return requestCancellable(
            url = "https://music.163.com/api/v1/artist/$artistId",
            params = emptyMap(),
            mode = CryptoMode.API,
            method = "GET",
        )
    }

    /**
     * 心动模式（playmode/intelligence/list）下一首推荐。
     *
     * 走 **eapi** 加密：官方 `createOption(query)` 未指定 crypto，Enhanced 默认
     * `APP_CONF.encrypt = true`，因此该接口实际以 eapi 发出。
     *
     * - 路径推导：NCM 客户端在 eapi 模式下把 `/api/xxx` 改写为 `/eapi/` + `uri.substr(5)`，
     *   即 `/api/playmode/intelligence/list` -> `/eapi/playmode/intelligence/list`。
     *   [callEApi] 会自动补 `/eapi` 前缀，所以这里必须传 `"/playmode/intelligence/list"`；
     *   加密 uri 由 [NeteaseCrypto.eApiEncrypt] 内部再把 `/eapi` 换回 `/api` 参与签名，两端才对得上。
     * - 为什么不能用 `CryptoMode.API` 明文：官方接口对 api 模式有额外校验。
     * - 为什么不能用 `callWeApi`：该接口不走 weapi。
     * - 为什么不能明文 POST `/eapi/...`：实测不加密直接 POST 只返回空 body，eapi 必须正确加密。
     *
     * 匿名请求返回 code=301，由解析层识别为「需要登录」，不视为错误。
     * 与 [getSongDownloadUrl] / [getLyricNew] 保持一致：已登录却拿到 301 时先预热会话再重试一次。
     */
    suspend fun getPlaymodeIntelligenceListCancellable(
        songId: Long,
        playlistId: Long,
        startMusicId: Long,
        count: Int = 1,
    ): String {
        require(songId > 0L) { "songId 必须为正数" }
        // 红线：只接受真实红心歌单 id；0 仅是匿名探测用的占位值，生产环境不得使用
        require(playlistId > 0L) { "playlistId 必须是真实红心歌单 id，不得用 0 占位" }
        require(count in 1..10) { "count 必须在 1..10 之间" }
        val params = mapOf(
            "songId" to songId.toString(),
            "type" to "fromPlayOne",
            "playlistId" to playlistId.toString(),
            "startMusicId" to startMusicId.toString(),
            "count" to count.toString(),
        )
        // 走可取消通道：阻塞版 `callEApi` 在调用方已经取消后仍会等到 IO 超时，
        // 心动模式切歌频繁，旧请求挂着会占住连接池。
        suspend fun call(usePersistedCookies: Boolean): String = requestCancellable(
            url = "https://interface.music.163.com/eapi/playmode/intelligence/list",
            params = params,
            mode = CryptoMode.EAPI,
            method = "POST",
            usePersistedCookies = usePersistedCookies,
            retryHttp1OnStreamReset = true,
        )

        val preferPersistedCookies = hasLogin()
        var resp = call(usePersistedCookies = preferPersistedCookies)
        return try {
            val code = JSONObject(resp).optInt("code", -1)
            if (code == 301 && hasLogin()) {
                // 预热是阻塞调用，放到 IO 调度器上：调用方取消时不会再让它把线程占到超时
                try {
                    withContext(Dispatchers.IO) { ensureWeapiSession() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) { NPLogger.fallback("NERI-NeteaseClient", "playmode list session preheat failed after code=301", e) }
                resp = call(usePersistedCookies = true)
            }
            resp
        } catch (cancelled: CancellationException) {
            // 取消必须继续向上传播，否则会被当成一次普通的官方失败，污染熔断状态
            throw cancelled
        } catch (e: Exception) {
            NPLogger.fallback("NERI-NeteaseClient", "playmode list retry failed, keep first response", e); resp
        }
    }
}
