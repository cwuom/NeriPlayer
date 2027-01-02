@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import androidx.core.net.toUri
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.url.resolve.isModPreviewCacheKey
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import java.io.File

/** 播放器正在放的那一份音频；[ready] 为空表示还没有缓存完整 */
internal class PlayingAudio(
    /** 区分同一首歌的不同录音，缓存完整之前就有 */
    val identity: String,
    val ready: TrackAudio?
)

/** 找到正在播放的音频，绝不为此联网。 */
internal class PlayingAudioLookup(private val media: PlayingMediaPort) {

    /** [song] 已经不是当前歌曲，或者这份音频不能代表整首歌时返回 null */
    suspend fun find(song: SongItem): PlayingAudio? {
        val (url, key) = withContext(Dispatchers.Main.immediate) {
            if (media.currentSong()?.stableKey() != song.stableKey()) return@withContext null
            media.mediaUrl() to media.cacheKey()
        } ?: return null
        if (url != null && isLocalMediaUrl(url)) return PlayingAudio(localAudioIdentity(url), TrackAudio.Local(url))
        if (key.isNullOrBlank() || isPreviewCacheKey(key) || media.isCacheUnsafe(key)) return null
        return PlayingAudio(key, withContext(Dispatchers.IO) { completeCache(key) })
    }

    private fun completeCache(key: String): TrackAudio? = media.cache()?.completeAudio(key)

    internal companion object {
        /** 试听片段的缓存键；只有几十秒，不能代表整首歌 */
        private const val PREVIEW_KEY_PREFIX = "netease-preview-"

        fun isPreviewCacheKey(key: String): Boolean = key.startsWith(PREVIEW_KEY_PREFIX) || isModPreviewCacheKey(key)

        fun isLocalMediaUrl(url: String): Boolean =
            url.startsWith("/") || url.startsWith("file://") || url.startsWith("content://")
    }
}

/** 同一个路径可能换成了另一版录音，所以带上大小和修改时间；content 地址看不到这些，只用地址 */
internal suspend fun localAudioIdentity(url: String): String = withContext(Dispatchers.IO) {
    val file = File(if (url.startsWith("file://")) url.toUri().path.orEmpty() else url)
    if (file.isFile) "$url|${file.length()}|${file.lastModified()}" else url
}

/** 整首都缓存好了才有 */
internal fun Cache.completeAudio(key: String): TrackAudio? = runCatching {
    val length = ContentMetadata.getContentLength(getContentMetadata(key))
    TrackAudio.Cached(this, key).takeIf { length > 0L && isCached(key, 0L, length) }
    // 缓存可能正随播放器释放而关闭，下一轮再看
}.getOrNull()
