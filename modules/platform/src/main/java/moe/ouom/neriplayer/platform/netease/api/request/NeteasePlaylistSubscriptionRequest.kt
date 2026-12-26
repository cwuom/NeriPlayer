package moe.ouom.neriplayer.platform.netease.api.request

import java.nio.charset.StandardCharsets
import java.util.Locale
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** 取校验令牌的网页和带着令牌的请求必须是同一个浏览器 */
internal const val NETEASE_WEB_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/149.0.0.0 Safari/537.36 Edg/149.0.0.0"

/** 收藏一张已经收藏过的歌单，和成功一样看待 */
internal const val NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE = 501

private const val NETEASE_PLAYLIST_URL = "https://music.163.com/weapi/playlist"
private const val NETEASE_WEB_REFERER = "https://music.163.com/"
private const val NETEASE_WEB_OS = "web"

/** 客户端才有的身份字段，网页请求里不能出现 */
private val CLIENT_IDENTITY_COOKIES = setOf(
    "os", "appver", "channel", "osver", "clientsign", "buildver",
    "mobilename", "versioncode", "resolution", "brand", "mode"
)

/**
 * 以网页播放器的身份收藏或取消收藏歌单。
 *
 * 会话里默认带的 os=pc 会让收藏固定回 405“操作过于频繁”，与实际次数无关；网页播放器还要求收藏时在正文和
 * 请求头里带上同一枚现取的易盾令牌，取消收藏不带。做法参照 campanula-music/hana-music-api#77 的真实账号对照。
 */
internal fun buildNeteasePlaylistSubscriptionRequest(
    playlistId: Long,
    subscribed: Boolean,
    sessionCookies: Map<String, String>,
    checkToken: String
): Request {
    require(playlistId > 0L) { "playlistId must be positive" }
    val csrf = sessionCookies["__csrf"].orEmpty()
    val token = checkToken.takeIf { subscribed && it.isNotBlank() }
    val params = buildNeteasePlaylistSubscriptionParams(playlistId, csrf, token)
    val form = FormBody.Builder(StandardCharsets.UTF_8).apply {
        NeteaseCrypto.weApiEncrypt(params).forEach { (name, value) -> add(name, value) }
    }.build()
    val url = "$NETEASE_PLAYLIST_URL/${if (subscribed) "subscribe" else "unsubscribe"}".toHttpUrl().newBuilder()
        .setQueryParameter("csrf_token", csrf)
        .build()
    return Request.Builder()
        .url(url)
        .header("User-Agent", NETEASE_WEB_USER_AGENT)
        .header("Referer", NETEASE_WEB_REFERER)
        .header("Cookie", webCookieHeader(sessionCookies))
        .apply { token?.let { header("X-antiCheatToken", it) } }
        .post(form)
        .build()
}

internal fun buildNeteasePlaylistSubscriptionParams(
    playlistId: Long,
    csrf: String,
    checkToken: String?
): Map<String, Any> = buildMap {
    put("id", playlistId.toString())
    put("csrf_token", csrf)
    checkToken?.let { put("checkToken", it) }
}

private fun webCookieHeader(sessionCookies: Map<String, String>): String =
    (sessionCookies.filterKeys { it.lowercase(Locale.ROOT) !in CLIENT_IDENTITY_COOKIES } + ("os" to NETEASE_WEB_OS))
        .entries.joinToString("; ") { (name, value) -> "$name=$value" }
