package moe.ouom.neriplayer.platform.netease.api.request

// 以网页播放器的身份发请求时两端共用的部分，iOS 也编译这一份，只能用 Kotlin 自带的东西

/** 取校验令牌的网页和带着令牌的请求必须是同一个浏览器 */
internal const val NETEASE_WEB_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/149.0.0.0 Safari/537.36 Edg/149.0.0.0"

internal const val NETEASE_WEB_REFERER = "https://music.163.com/"
internal const val NETEASE_CHECK_TOKEN_HEADER = "X-antiCheatToken"

/** 收藏一张已经收藏过的歌单，和成功一样看待 */
internal const val NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE = 501

/** 客户端才有的身份字段，网页请求里不能出现 */
private val CLIENT_IDENTITY_COOKIES = setOf(
    "os", "appver", "channel", "osver", "clientsign", "buildver", "deviceid", "requestid",
    "mobilename", "versioncode", "resolution", "brand", "mode"
)

/** 会话里默认带的 os=pc 会让收藏歌单固定回 405“操作过于频繁”，与实际次数无关 */
internal fun neteaseWebPlayerCookies(sessionCookies: Map<String, String>): Map<String, String> =
    sessionCookies.filterKeys { it.lowercase() !in CLIENT_IDENTITY_COOKIES } + ("os" to "web")

internal fun neteasePlaylistSubscriptionPath(subscribed: Boolean): String =
    if (subscribed) "/playlist/subscribe" else "/playlist/unsubscribe"

/** 网页播放器收藏时要在正文和请求头里带同一枚现取的易盾令牌，取消收藏不带 */
internal fun buildNeteasePlaylistSubscriptionParams(
    playlistId: Long,
    csrf: String,
    checkToken: String?
): Map<String, String> = buildMap {
    put("id", playlistId.toString())
    put("csrf_token", csrf)
    checkToken?.let { put("checkToken", it) }
}
