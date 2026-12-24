package moe.ouom.neriplayer.data.model.lan

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack

private val artworkDomains = mapOf(
    "netease" to listOf("music.126.net"),
    "bilibili" to listOf("hdslb.com", "biliimg.com"),
    "youtubeMusic" to listOf("ytimg.com", "googleusercontent.com", "ggpht.com")
)
private val imagePath = Regex(""".*\.(jpg|jpeg|png|webp|gif|avif)(@[a-z0-9_.-]+)?""", RegexOption.IGNORE_CASE)
private val googleImagePath = Regex("""/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+(?:=[a-zA-Z0-9_-]+)?""")
private val neteaseThumbnailQuery = Regex("""param=[1-9][0-9]{0,3}y[1-9][0-9]{0,3}""")

fun lanSharedCoverUrl(track: ListenTogetherTrack): String? {
    val domains = artworkDomains[track.channelId] ?: return null
    val reference = track.coverUrl?.takeIf { it.length in 1..2048 } ?: return null
    val url = when {
        reference.startsWith("//") -> "https:$reference"
        reference.startsWith("http://", ignoreCase = true) -> "https://${reference.substring(7)}"
        else -> reference
    }
    if (url.length > 2048) return null
    val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.rawFragment != null ||
        (uri.port != -1 && uri.port != 443)) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (domains.none { host.isArtworkHost(it) }) return null
    val path = uri.rawPath ?: return null
    val googleImage = track.channelId == "youtubeMusic" &&
        (host.isArtworkHost("googleusercontent.com") || host.isArtworkHost("ggpht.com"))
    if (!imagePath.matches(path) && !(googleImage && googleImagePath.matches(path))) return null
    // 只保留公开图片的尺寸参数，鉴权和签名查询不能进入房间队列
    val query = uri.rawQuery
    if (query != null && (track.channelId != "netease" || !neteaseThumbnailQuery.matches(query))) return null
    return url
}

private fun String.isArtworkHost(domain: String): Boolean = this == domain || endsWith(".$domain")
