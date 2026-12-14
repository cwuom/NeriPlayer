package moe.ouom.neriplayer.core.player.download.runtime

import moe.ouom.neriplayer.platform.bilibili.api.stream.isBiliStreamHost
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal fun buildBiliAudioDownloadRequest(url: String, cookies: Map<String, String>): Request {
    val target = url.toHttpUrl()
    val cookieHeader = cookies.entries.joinToString("; ") { (key, value) -> "$key=$value" }
    val trustedStreamHost = isBiliStreamHost(target.host)
    return Request.Builder()
        .url(target)
        .header("User-Agent", BILI_UA)
        .header("Referer", BILI_REFERER)
        .apply {
            // 海外 CDN 节点会拒绝不带 Range 的全量 GET（HTTP 567），首包也显式请求开区间；
            // 续传请求会由续传逻辑覆盖此头，服务端忽略 Range 时仍走整包响应分支。
            if (trustedStreamHost) {
                header("Range", "bytes=0-")
            }
            if (target.isHttps && trustedStreamHost && cookieHeader.isNotBlank()) {
                header("Cookie", cookieHeader)
            }
        }
        .build()
}

internal const val BILI_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

internal const val BILI_REFERER = "https://www.bilibili.com"
