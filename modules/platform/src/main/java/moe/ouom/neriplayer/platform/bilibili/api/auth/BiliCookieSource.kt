package moe.ouom.neriplayer.platform.bilibili.api.auth

fun interface BiliCookieSource {
    fun getCookiesOnce(): Map<String, String>
}

/** 已登录账号的 mid; 只有 SESSDATA 的 Cookie 要等 nav 补齐 DedeUserID 后才有 */
fun biliLoginAccountMid(cookies: Map<String, String>): Long? {
    if (cookies["SESSDATA"].isNullOrBlank()) return null
    return cookies["DedeUserID"]?.toLongOrNull()?.takeIf { it > 0L }
}
