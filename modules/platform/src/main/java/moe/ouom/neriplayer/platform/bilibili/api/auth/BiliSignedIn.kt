package moe.ouom.neriplayer.platform.bilibili.api.auth

import moe.ouom.neriplayer.platform.bilibili.api.http.BILI_WEB_REFERER
import moe.ouom.neriplayer.platform.bilibili.api.http.BILI_WEB_USER_AGENT
import moe.ouom.neriplayer.platform.bilibili.api.http.biliCookie
import moe.ouom.neriplayer.platform.bilibili.api.http.toBiliCookieHeader
import okhttp3.Request

/** 用登录账号写东西时的 Cookie，[csrf] 要一起写进表单 */
internal class BiliSignedIn(private val cookies: Map<String, String>, val csrf: String) {
    fun request(url: String): Request.Builder = Request.Builder()
        .url(url)
        .header("User-Agent", BILI_WEB_USER_AGENT)
        .header("Referer", BILI_WEB_REFERER)
        .biliCookie(cookies.toBiliCookieHeader())
}

/** 没有登录，或者 Cookie 不完整时是 null */
internal fun BiliCookieSource.signedIn(): BiliSignedIn? {
    val cookies = getCookiesOnce()
    val csrf = cookies["bili_jct"].orEmpty()
    return if (cookies["SESSDATA"].isNullOrBlank() || csrf.isBlank()) null else BiliSignedIn(cookies, csrf)
}
