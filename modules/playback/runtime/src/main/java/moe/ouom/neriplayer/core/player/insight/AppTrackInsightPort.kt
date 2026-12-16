@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

/** 识别任务需要从播放器读取的瞬时状态。 */
internal interface PlayingMediaPort {
    fun currentSong(): SongItem?
    fun mediaUrl(): String?

    /** 只能在主线程读取，播放器对象有线程约束 */
    fun cacheKey(): String?
    fun cache(): Cache?

    /** 播放器报告的时长，尚未就绪时不大于 0 */
    val durationMs: StateFlow<Long>
    val isPlaying: Flow<Boolean>

    /** 播放链路已经弃用、但还没删掉的缓存 */
    suspend fun isCacheUnsafe(cacheKey: String): Boolean

    /** 按用户设置的歌词来源读取，可能联网 */
    suspend fun lyrics(song: SongItem): List<LyricEntry>

    /** 只读本机已有的歌词 */
    suspend fun storedLyrics(song: SongItem): List<LyricEntry>
}

internal class AppTrackInsightPort(
    context: () -> Context,
    repository: () -> TrackInsightRepository,
    private val platform: () -> NeteaseTrackInsightSource,
    private val media: PlayingMediaPort
) : TrackInsightPort, LocalInsightPort by AppLocalInsightPort(
    context = context,
    repository = repository,
    durationMs = { media.durationMs.value.takeIf { it > 0L } },
    readLyrics = { song, allowNetwork ->
        media.storedLyrics(song).ifEmpty { if (allowNetwork) media.lyrics(song) else emptyList() }
    }
) {
    override fun platformSubject(song: SongItem): String? = NeteaseTrackInsightSource.subjectOf(song)?.toString()

    override suspend fun resolvePlatformSong(song: SongItem): Long? = platform().resolveSongId(song)

    override suspend fun platformChorus(songId: Long): TrackChorus? = platform().chorus(songId)

    override suspend fun platformMood(songId: Long): TrackMood? = platform().mood(songId)

    override val isPlaying: Flow<Boolean> get() = media.isPlaying

    override val recordingMs: Flow<Long> get() = media.durationMs

    override suspend fun currentAudio(song: SongItem): TrackAudio? {
        val (url, key) = withContext(Dispatchers.Main.immediate) {
            if (media.currentSong()?.stableKey() != song.stableKey()) return@withContext null
            media.mediaUrl() to media.cacheKey()
        } ?: return null
        if (url != null && isLocalMediaUrl(url)) return TrackAudio.Local(url)
        if (key.isNullOrBlank() || isPreviewCacheKey(key) || media.isCacheUnsafe(key)) return null
        return withContext(Dispatchers.IO) { completeCache(key) }
    }

    private fun completeCache(key: String): TrackAudio? {
        val cache = media.cache() ?: return null
        return runCatching {
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            TrackAudio.Cached(cache, key).takeIf { length > 0L && cache.isCached(key, 0L, length) }
            // 缓存可能正随播放器释放而关闭，下一轮再看
        }.getOrNull()
    }

    internal companion object {
        /** 试听片段的缓存键；只有几十秒，不能代表整首歌。 */
        private const val PREVIEW_KEY_PREFIX = "netease-preview-"

        fun isPreviewCacheKey(key: String): Boolean = key.startsWith(PREVIEW_KEY_PREFIX)

        fun isLocalMediaUrl(url: String): Boolean =
            url.startsWith("/") || url.startsWith("file://") || url.startsWith("content://")
    }
}
