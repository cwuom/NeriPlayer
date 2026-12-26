package moe.ouom.neriplayer.platform.netease.api.request

import java.nio.charset.StandardCharsets
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

private const val NETEASE_WEAPI_URL = "https://music.163.com/weapi"

/**
 * 以网页播放器的身份收藏或取消收藏歌单，做法参照 campanula-music/hana-music-api#77 的真实账号对照。
 *
 * [encrypt] 只在测试里换掉，用来看到真正送去加密的内容。
 */
internal fun buildNeteasePlaylistSubscriptionRequest(
    playlistId: Long,
    subscribed: Boolean,
    sessionCookies: Map<String, String>,
    checkToken: String,
    encrypt: (Map<String, Any>) -> Map<String, String> = NeteaseCrypto::weApiEncrypt
): Request {
    require(playlistId > 0L) { "playlistId must be positive" }
    val csrf = sessionCookies["__csrf"].orEmpty()
    val token = checkToken.takeIf { subscribed && it.isNotBlank() }
    val params = buildNeteasePlaylistSubscriptionParams(playlistId, csrf, token)
    val form = FormBody.Builder(StandardCharsets.UTF_8).apply {
        encrypt(params).forEach { (name, value) -> add(name, value) }
    }.build()
    val url = (NETEASE_WEAPI_URL + neteasePlaylistSubscriptionPath(subscribed)).toHttpUrl().newBuilder()
        .setQueryParameter("csrf_token", csrf)
        .build()
    val cookies = neteaseWebPlayerCookies(sessionCookies)
    return Request.Builder()
        .url(url)
        .header("User-Agent", NETEASE_WEB_USER_AGENT)
        .header("Referer", NETEASE_WEB_REFERER)
        .header("Cookie", cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
        .apply { token?.let { header(NETEASE_CHECK_TOKEN_HEADER, it) } }
        .post(form)
        .build()
}
