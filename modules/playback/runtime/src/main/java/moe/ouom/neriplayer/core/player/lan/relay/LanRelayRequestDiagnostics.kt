package moe.ouom.neriplayer.core.player.lan.relay

import java.util.Locale
import moe.ouom.neriplayer.platform.youtube.api.transport.isYouTubeGoogleVideoHost
import okhttp3.Request

private val youtubeClients = setOf("WEB", "WEB_REMIX", "ANDROID", "ANDROID_MUSIC", "ANDROID_VR",
    "IOS", "VISIONOS", "TVHTML5", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")

internal fun relayRequestContext(request: Request): String {
    val range = request.header("Range")
    val rangeMode = when {
        range == null -> "none"
        range.endsWith('-') -> "open"
        else -> "bounded"
    }
    if (!isYouTubeGoogleVideoHost(request.url.host)) return "provider=other range=$rangeMode"
    val client = request.url.queryParameter("c")?.uppercase(Locale.ROOT)?.takeIf(youtubeClients::contains) ?: "OTHER"
    val hasPoToken = !request.url.queryParameter("pot").isNullOrBlank()
    return "provider=youtube client=$client hasPoToken=$hasPoToken range=$rangeMode"
}
