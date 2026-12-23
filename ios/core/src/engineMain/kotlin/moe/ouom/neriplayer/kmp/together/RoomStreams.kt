package moe.ouom.neriplayer.kmp.together

import kotlin.time.Clock
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.ltw.mapping.trustedListenTogetherStreamUrls
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song

/**
 * 房主把自己的播放地址分给听众。
 *
 * 音质写在地址的 # 后面，格式和安卓一致，真正请求前要去掉
 */
internal object RoomStreams {
    /** 能给别人用的地址；试听片段、本地文件和分段清单都不行 */
    fun shareable(song: Song, stream: ResolvedStream): List<String> {
        if (stream.isLocalFile || stream.isPreview || stream.replacement != null || !stream.url.startsWith("http") || "/manifest/" in stream.url) return emptyList()
        return trustedListenTogetherStreamUrls(channel(song.platform) ?: return emptyList(), listOf(stream.roomUrl ?: decorate(song.platform, stream)))
    }

    /** 听众用房主的地址来放 */
    fun fromHost(song: Song, urls: List<String>): ResolvedStream? {
        val shared = trustedListenTogetherStreamUrls(channel(song.platform) ?: return null, urls).firstOrNull() ?: return null
        val url = strip(shared)
        val extension = if (song.platform == Platform.NETEASE) url.substringBefore('?').substringAfterLast('.').lowercase().takeIf { it in KNOWN } ?: "mp3" else "m4a"
        return ResolvedStream(
            url = url,
            headers = if (song.platform == Platform.BILIBILI) BiliApi.STREAM_HEADERS else emptyMap(),
            mimeType = if (song.platform == Platform.NETEASE) null else "audio/mp4",
            fileExtension = extension,
            // 别人的音质和自己的不一定一样，不和自己的缓存混在一起
            cacheKey = "room-${song.key}-${qualityKey(shared) ?: "any"}",
            quality = quality(song.platform, shared),
            resolvedAtMs = Clock.System.now().toEpochMilliseconds(),
            roomUrl = shared
        )
    }

    fun decorate(platform: Platform, stream: ResolvedStream): String {
        val quality = stream.quality ?: return stream.url
        if (AudioQuality.options(platform).isEmpty()) return stream.url
        val key = quality.key(platform)
        return "${stream.url.substringBefore('#')}#$MARK${source(platform)}:$key"
    }

    private fun strip(url: String): String {
        val rest = url.substringAfter('#', "").split('&').filter { it.isNotBlank() && !it.startsWith(MARK) }
        return url.substringBefore('#') + if (rest.isEmpty()) "" else rest.joinToString("&", prefix = "#")
    }

    private fun qualityKey(url: String): String? =
        url.substringAfter('#', "").split('&').firstOrNull { it.startsWith(MARK) }?.substringAfter(':')

    /** 新版本多出来的档位认不得就不标 */
    private fun quality(platform: Platform, url: String): AudioQuality? = qualityKey(url)?.let { AudioQuality.fromKey(platform, it) }

    private fun channel(platform: Platform): String? = when (platform) {
        Platform.NETEASE -> ListenTogetherChannels.NETEASE
        Platform.BILIBILI -> ListenTogetherChannels.BILIBILI
        Platform.YOUTUBE -> ListenTogetherChannels.YOUTUBE_MUSIC
        Platform.LOCAL, Platform.SUBSONIC, Platform.MOD -> null
    }

    private fun source(platform: Platform): String = when (platform) {
        Platform.BILIBILI -> "bili"
        Platform.YOUTUBE -> "youtube"
        else -> "netease"
    }

    private const val MARK = "neriplayer-ltw-quality="
    private val KNOWN = setOf("mp3", "flac", "m4a", "aac", "ogg", "wav")
}
