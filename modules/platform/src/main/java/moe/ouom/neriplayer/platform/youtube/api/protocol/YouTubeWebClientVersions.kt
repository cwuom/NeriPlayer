package moe.ouom.neriplayer.platform.youtube.api.protocol

private const val WEB_CLIENT_VERSION_PREFIX = "2."

/** 只用来标明客户端身份, 服务端接受多年前的版本号, 不需要跟着网页更新 */
internal const val YOUTUBE_WEB_SEARCH_CLIENT_VERSION = "2.20261216.00.00"

/**
 * www.youtube.com 首页给出的是 WEB 客户端版本, 拿去当 WEB_REMIX 用会让
 * music.youtube.com 的全部接口回 404, 因此只沿用 YouTube Music 自己的版本号
 */
internal fun resolveWebRemixClientVersion(pageVersion: String): String =
    if (pageVersion.startsWith(WEB_CLIENT_VERSION_PREFIX)) YOUTUBE_PLAYER_WEB_REMIX_CLIENT_VERSION else pageVersion
