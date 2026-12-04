package moe.ouom.neriplayer.core.player.download.runtime

import moe.ouom.neriplayer.platform.bilibili.api.stream.isBiliStreamHost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal fun buildBiliAudioDownloadRequest(url: String, cookies: Map<String, String>): Request {
    val target = url.toHttpUrl()
    val cookieHeader = cookies.entries.joinToString("; ") { (key, value) -> "$key=$value" }
    return Request.Builder()
        .url(target)
        .header("User-Agent", BILI_UA)
        .header("Referer", BILI_REFERER)
        .apply {
            if (target.isHttps && isBiliStreamHost(target.host) && cookieHeader.isNotBlank()) {
                header("Cookie", cookieHeader)
            }
        }
        .build()
}

internal const val BILI_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

internal const val BILI_REFERER = "https://www.bilibili.com"
