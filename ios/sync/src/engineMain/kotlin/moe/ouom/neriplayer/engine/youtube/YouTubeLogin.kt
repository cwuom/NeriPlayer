package moe.ouom.neriplayer.engine.youtube

import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.auth.fromJson
import moe.ouom.neriplayer.platform.youtube.api.auth.hasLoginCookies
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import moe.ouom.neriplayer.platform.youtube.api.auth.toJson
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeMusicParser
import moe.ouom.neriplayer.platform.youtube.api.parser.parseYouTubeAccountProfile
import moe.ouom.neriplayer.platform.youtube.api.transport.accountSessionIdentity
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeInnertubeRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubePageRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.effectiveCookieHeader
import moe.ouom.neriplayer.platform.youtube.api.transport.resolveBootstrapUserAgent
import org.json.JSONObject

/** 一份 YouTube 登录。请求头怎么签、哪些 Cookie 该留下，都是安卓的规则 */
class YouTubeLogin private constructor(private val auth: YouTubeAuthBundle, val visitorData: String, private val userSession: String) {
    constructor(cookies: Map<String, String>, authUser: String, userAgent: String, nowMs: Long) :
        this(YouTubeAuthBundle(cookies = cookies, xGoogAuthUser = authUser, userAgent = userAgent, savedAt = nowMs).normalized(nowMs), "", "")

    val hasAccount: Boolean get() = auth.hasLoginCookies()

    /** 同一次登录一直不变，续期也不变。由登录信息拼成，只能拿来比较，不能写进日志或交给别处 */
    val identity: String get() = auth.accountSessionIdentity()

    fun pageHeaders(): Map<String, String> = auth.buildYouTubePageRequestHeaders(
        original = linkedMapOf("Cache-Control" to "no-cache", "Pragma" to "no-cache"),
        userAgent = auth.resolveBootstrapUserAgent(), includeAuthUser = auth.xGoogAuthUser.isNotBlank()
    )

    fun musicHeaders(): Map<String, String> = auth.buildYouTubeInnertubeRequestHeaders(
        original = linkedMapOf("User-Agent" to auth.resolveBootstrapUserAgent(), "X-Origin" to YOUTUBE_MUSIC_ORIGIN),
        authorizationOrigin = YOUTUBE_MUSIC_ORIGIN, userSessionId = userSession
    )

    /** 续期只认会话本体和它的绑定项，少了会被当成未登录；凑不齐时返回 null */
    fun renewalHeaders(): Map<String, String>? {
        val cookies = auth.cookies
        fun has(vararg names: String) = names.any { !cookies[it].isNullOrBlank() }
        if (!has("__Secure-1PSID", "__Secure-3PSID") || !has("SAPISID", "APISID")) return null
        val sent = RENEWAL_COOKIES.mapNotNull { name -> cookies[name]?.takeIf { it.isNotBlank() }?.let { "$name=$it" } }
        return mapOf(
            "Content-Type" to "application/json", "Origin" to RENEWAL_ORIGIN, "Referer" to RENEWAL_ORIGIN,
            "User-Agent" to auth.resolveBootstrapUserAgent(), "Cookie" to sent.joinToString("; ")
        )
    }

    /** 收下响应里换新的 Cookie；没有变化时返回自己 */
    fun updated(fresh: Map<String, String>, nowMs: Long): YouTubeLogin {
        val next = auth.copy(cookies = auth.cookies + fresh.filterValues { it.isNotBlank() }).normalized(auth.savedAt)
        return if (next.cookies == auth.cookies) this else YouTubeLogin(next.copy(savedAt = nowMs), visitorData, userSession)
    }

    /** 网页认不认这份登录：认就返回补全了会话信息的一份，明确是游客返回 null，页面不完整时抛出 */
    fun confirmed(html: String): YouTubeLogin? {
        val isSignedIn = checkNotNull(YouTubeMusicParser.parseBootstrapLoggedInFlag(html)) { "page has no login flag" }
        if (!isSignedIn) return null
        val page = YouTubeMusicParser.parseBootstrapConfig(html, auth.effectiveCookieHeader(), auth.resolveBootstrapUserAgent())
        return YouTubeLogin(auth.copy(xGoogAuthUser = auth.xGoogAuthUser.ifBlank { page.sessionIndex }), page.visitorData, page.userSessionId)
    }

    fun save(): String = JSONObject().put("auth", JSONObject(auth.toJson())).put("visitor", visitorData).put("session", userSession).toString()

    companion object {
        const val RENEWAL_URL = "https://accounts.youtube.com/RotateCookies"
        private const val RENEWAL_ORIGIN = "https://accounts.youtube.com"

        /** 服务端只认这个占位内容，换成别的会直接报错 */
        const val RENEWAL_BODY = "[000,\"-0000000000000000000\"]"

        val pages = listOf("$YOUTUBE_MUSIC_ORIGIN/", "https://www.youtube.com/")

        private val RENEWAL_COOKIES = listOf(
            "SID", "HSID", "SSID", "APISID", "SAPISID", "LSID", "OSID", "__Secure-1PSID", "__Secure-3PSID", "__Secure-1PAPISID", "__Secure-3PAPISID",
            "__Secure-1PSIDTS", "__Secure-3PSIDTS", "SIDCC", "__Secure-1PSIDCC", "__Secure-3PSIDCC"
        )
        private val RENEWAL_INTERVAL = Regex("\"identity\\.hfcr\"\\s*,\\s*(\\d+)")

        fun read(text: String): YouTubeLogin? = runCatching {
            val root = JSONObject(text)
            val auth = YouTubeAuthBundle.fromJson(root.getJSONObject("auth").toString())
            YouTubeLogin(auth, root.optString("visitor"), root.optString("session")).takeIf { it.hasAccount }
        }.getOrNull()

        /** 服务端要求的下次续期间隔 */
        fun renewalSeconds(body: String): Long? = RENEWAL_INTERVAL.find(body)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }

        /** 账号菜单里的昵称和头像 */
        fun profile(json: String): Pair<String, String?>? = parseYouTubeAccountProfile(JSONObject(json))?.let { it.nickname to it.avatarUrl }
    }
}
