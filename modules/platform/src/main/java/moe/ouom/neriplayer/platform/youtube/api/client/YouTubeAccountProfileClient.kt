package moe.ouom.neriplayer.platform.youtube.api.client

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAccountProfile
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicBootstrapConfig
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicRequestLocale
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.youtube.api.auth.hasEffectiveAuth
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeMusicParser
import moe.ouom.neriplayer.platform.youtube.api.parser.parseYouTubeAccountProfile
import moe.ouom.neriplayer.platform.youtube.api.protocol.YouTubeMusicLocaleResolver
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_TEXT_RESPONSE_MAX_BYTES
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_WEB_ORIGIN
import moe.ouom.neriplayer.platform.youtube.api.transport.YouTubePageRedirectException
import moe.ouom.neriplayer.platform.youtube.api.transport.awaitYouTubePage
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeInnertubeRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubePageRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.effectiveCookieHeader
import moe.ouom.neriplayer.platform.youtube.api.transport.readTextWithLimit
import moe.ouom.neriplayer.platform.youtube.api.transport.resolveBootstrapUserAgent
import moe.ouom.neriplayer.platform.youtube.api.transport.resolveXGoogAuthUser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.TimeZone

/** 资料读取结果; 网络或解析失败仍以异常抛出, 由调用方决定是否重试 */
sealed interface YouTubeAccountProfileResult {
    data class Loaded(val profile: YouTubeAccountProfile) : YouTubeAccountProfileResult

    /** 页面明确按游客返回, 存档里的会话已被服务端判为失效 */
    data object SignedOut : YouTubeAccountProfileResult

    /** 没有可用授权, 或账号菜单里找不到当前账号 */
    data object Unavailable : YouTubeAccountProfileResult
}

class YouTubeAccountProfileClient(private val okHttpClient: OkHttpClient) {
    suspend fun getAccountProfile(auth: YouTubeAuthBundle): YouTubeAccountProfileResult {
        val snapshot = auth.normalized()
        if (!snapshot.hasEffectiveAuth()) return YouTubeAccountProfileResult.Unavailable
        val locale = YouTubeMusicLocaleResolver.preferred()
        val userAgent = snapshot.resolveBootstrapUserAgent()
        val headers = snapshot.buildYouTubePageRequestHeaders(
            original = mapOf("Accept-Language" to locale.acceptLanguage),
            userAgent = userAgent,
            includeAuthUser = true
        )
        var musicPageError: YouTubePageRedirectException? = null
        val html = try {
            fetchPage(YOUTUBE_MUSIC_ORIGIN, headers)
        } catch (error: YouTubePageRedirectException) {
            musicPageError = error
            NPLogger.w("YouTubeAccountProfile", "music page keeps redirecting, read the login state from YouTube", error)
            fetchPage(YOUTUBE_WEB_ORIGIN, headers)
        }
        currentCoroutineContext().ensureActive()
        val bootstrap = YouTubeMusicParser.parseBootstrapConfig(html, snapshot.effectiveCookieHeader(), userAgent)
        // 不完整的页面没有登录标志, 按读取失败交给调用方重试, 不能当成被登出
        val loggedIn = YouTubeMusicParser.parseBootstrapLoggedInFlag(html)
            ?: throw IOException("YouTube account profile bootstrap has no LOGGED_IN flag")
        if (!loggedIn) {
            // 音乐页没能给出答案时, 只凭 YouTube 首页的游客态不足以判定账号失效
            musicPageError?.let { throw it }
            NPLogger.w("YouTubeAccountProfile", "page answered as guest, saved session is no longer accepted: cookieKeys=${snapshot.cookies.keys}")
            return YouTubeAccountProfileResult.SignedOut
        }
        val root = JSONObject(executeText(accountMenuRequest(snapshot, bootstrap, locale)))
        currentCoroutineContext().ensureActive()
        return parseYouTubeAccountProfile(root)
            ?.let(YouTubeAccountProfileResult::Loaded)
            ?: YouTubeAccountProfileResult.Unavailable.also {
                NPLogger.w("YouTubeAccountProfile", "account menu has no active account")
            }
    }

    private suspend fun fetchPage(origin: String, headers: Map<String, String>): String =
        okHttpClient.awaitYouTubePage(
            Request.Builder()
                .url("$origin/")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build(),
            ::readText
        )

    private suspend fun executeText(request: Request): String =
        okHttpClient.newCall(request).awaitResponse(::readText)

    private fun readText(response: Response): String {
        if (!response.isSuccessful) {
            throw IOException("YouTube account profile request failed: HTTP ${response.code}")
        }
        return response.body.readTextWithLimit(YOUTUBE_TEXT_RESPONSE_MAX_BYTES)
    }
}

private fun accountMenuRequest(
    auth: YouTubeAuthBundle,
    bootstrap: YouTubeMusicBootstrapConfig,
    locale: YouTubeMusicRequestLocale
): Request {
    val sessionIndex = auth.resolveXGoogAuthUser(bootstrap.sessionIndex)
    val headers = auth.buildYouTubeInnertubeRequestHeaders(
        original = linkedMapOf(
            "User-Agent" to bootstrap.webUserAgent,
            "Accept-Language" to locale.acceptLanguage,
            "Content-Type" to "application/json",
            "Origin" to YOUTUBE_MUSIC_ORIGIN,
            "X-Origin" to YOUTUBE_MUSIC_ORIGIN,
            "Referer" to "$YOUTUBE_MUSIC_ORIGIN/",
            "X-Goog-AuthUser" to sessionIndex,
            "X-Goog-Visitor-Id" to bootstrap.visitorData,
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to bootstrap.webRemixClientVersion,
            "X-YouTube-Bootstrap-Logged-In" to "true"
        ),
        authorizationOrigin = YOUTUBE_MUSIC_ORIGIN,
        userSessionId = bootstrap.userSessionId
    )
    val context = JSONObject()
        .put("client", JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", bootstrap.webRemixClientVersion)
            .put("hl", locale.hl)
            .put("gl", locale.gl)
            .put("visitorData", bootstrap.visitorData)
            .put("platform", "DESKTOP")
            .put("userAgent", bootstrap.webUserAgent)
            .put("originalUrl", "$YOUTUBE_MUSIC_ORIGIN/")
            .put("utcOffsetMinutes", TimeZone.getDefault().getOffset(System.currentTimeMillis()) / (60 * 1000)))
        .put("request", JSONObject()
            .put("useSsl", true)
            .put("sessionIndex", sessionIndex)
            .put("internalExperimentFlags", JSONArray())
            .put("consistencyTokenJars", JSONArray()))
        .put("user", JSONObject().put("lockedSafetyMode", false))
    return Request.Builder()
        .url("$YOUTUBE_MUSIC_ORIGIN/youtubei/v1/account/account_menu?prettyPrint=false&key=${bootstrap.apiKey}")
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .post(JSONObject().put("context", context).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
}
