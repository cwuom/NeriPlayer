@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

internal object PlaybackCacheKeyFactory : CacheKeyFactory {
    override fun buildCacheKey(dataSpec: DataSpec): String {
        if (dataSpec.key != null || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) {
            return CacheKeyFactory.DEFAULT.buildCacheKey(dataSpec)
        }
        return reusablePlaybackResourceCacheKey(dataSpec.uri.toString())
            ?: CacheKeyFactory.DEFAULT.buildCacheKey(dataSpec)
    }
}

internal fun reusablePlaybackResourceCacheKey(url: String): String? = runCatching {
    val uri = URI(url)
    if (!uri.isYouTubeMediaEndpoint()) return null
    val fields = uri.youtubeMediaResourceFields() ?: return null
    if (!fields.identifyVersionedYouTubeMedia()) return null

    // 保留未知字段和所有分片、字节范围信息，只去掉明确的授权及传输参数
    val canonical = buildString {
        append(if (uri.rawPath == "/videoplayback") "query|" else "path|")
        fields.toSortedMap().forEach { (name, value) ->
            if (name !in youtubeTransportFields) {
                append(name.length).append(':').append(name)
                append(value.length).append(':').append(value)
            }
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    "youtube-resource-v1-" + digest.joinToString("") { "%02x".format(it) }
}.getOrNull()

private fun URI.isYouTubeMediaEndpoint(): Boolean {
    val host = host?.lowercase() ?: return false
    return scheme.equals("https", ignoreCase = true) &&
        host.endsWith(".googlevideo.com") &&
        !host.startsWith("manifest.") &&
        rawUserInfo == null &&
        (port == -1 || port == 443) &&
        (rawPath == "/videoplayback" || rawPath.startsWith("/videoplayback/"))
}

private fun URI.youtubeMediaResourceFields(): Map<String, String>? {
    val fields = mutableMapOf<String, String>()
    if (rawPath != "/videoplayback") {
        val segments = rawPath.removePrefix("/videoplayback/").split('/')
        if (segments.size % 2 != 0) return null
        segments.chunked(2).forEach { (name, value) ->
            if (!fields.addYouTubeResourceField(name, value, query = false)) return null
        }
    }
    rawQuery?.split('&')?.forEach { part ->
        val name = part.substringBefore('=')
        val value = part.substringAfter('=', "")
        if (!fields.addYouTubeResourceField(name, value, query = true)) return null
    }
    return fields
}

private fun MutableMap<String, String>.addYouTubeResourceField(
    rawName: String,
    rawValue: String,
    query: Boolean
): Boolean {
    fun decode(value: String): String = URLDecoder.decode(
        if (query) value else value.replace("+", "%2B"),
        Charsets.UTF_8.name()
    )
    val name = decode(rawName)
    if (name.isBlank() || containsKey(name)) return false
    put(name, decode(rawValue))
    return true
}

private fun Map<String, String>.identifyVersionedYouTubeMedia(): Boolean {
    if (get("source") != "youtube" || get("id").isNullOrBlank()) return false
    if ((get("itag")?.toLongOrNull() ?: 0L) <= 0L) return false
    // lmt 绑定媒体版本，无法从不透明 goap 字段确认版本时继续使用完整 URL
    if ((get("lmt")?.toLongOrNull() ?: 0L) <= 0L) return false
    if (get("live")?.let { it != "0" } == true) return false
    if (keys.any { it in youtubeKeyResourceFields }) return false
    val file = get("file")
    if (file != null && !youtubeMediaFilePattern.matches(file)) return false
    if (file == null && get("playlist")?.contains(".m3u8", ignoreCase = true) == true) return false
    val mime = get("mime")?.substringBefore(';')?.trim()?.lowercase()
    if (mime != null && !mime.startsWith("audio/") && !mime.startsWith("video/")) return false
    return mime != null || file != null
}

private val youtubeMediaFilePattern = Regex("[a-zA-Z0-9_.-]+\\.(?:ts|m4s|m4a|mp4|webm)")
private val youtubeKeyResourceFields = setOf("key", "keyid", "key_id", "license", "license_url")
private val youtubeTransportFields = setOf(
    "expire", "ei", "ip", "ipbits", "sig", "signature", "lsig", "sparams", "lsparams",
    "n", "pot", "cpn", "rn", "rbuf", "redirect_counter", "mm", "mn", "ms", "mv",
    "mvi", "mt", "pl", "initcwndbps"
)
