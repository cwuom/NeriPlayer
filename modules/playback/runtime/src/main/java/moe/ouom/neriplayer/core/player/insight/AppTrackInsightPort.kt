@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.lyrics.parser.withoutLyricCredits
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource

/** 识别任务需要从播放器读取的瞬时状态。 */
internal interface PlayingMediaPort {
    fun currentSong(): SongItem?
    fun mediaUrl(): String?

    /** 只能在主线程读取，播放器对象有线程约束 */
    fun cacheKey(): String?
    fun cache(): Cache?

    /** 播放器报告的时长，尚未就绪时不大于 0 */
    fun durationMs(): Long
    val isPlaying: Flow<Boolean>

    /** 播放链路已经弃用、但还没删掉的缓存 */
    suspend fun isCacheUnsafe(cacheKey: String): Boolean

    /** 按用户设置的歌词来源读取，可能联网 */
    suspend fun lyrics(song: SongItem): List<LyricEntry>

    /** 只读本机已有的歌词 */
    suspend fun storedLyrics(song: SongItem): List<LyricEntry>
}

internal class AppTrackInsightPort(
    private val context: () -> Context,
    private val repository: () -> TrackInsightRepository,
    private val platform: () -> NeteaseTrackInsightSource,
    private val media: PlayingMediaPort
) : TrackInsightPort {
    override suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? =
        repository().find(identityKey, source)

    override suspend fun save(identityKey: String, record: TrackInsightRecord) = repository().save(identityKey, record)

    override suspend fun forget(identityKey: String, source: InsightSource) = repository().forget(identityKey, source)

    override fun platformSubject(song: SongItem): String? = NeteaseTrackInsightSource.subjectOf(song)?.toString()

    override suspend fun resolvePlatformSong(song: SongItem): Long? = platform().resolveSongId(song)

    override suspend fun platformChorus(songId: Long): TrackChorus? = platform().chorus(songId)

    override suspend fun platformMood(songId: Long): TrackMood? = platform().mood(songId)

    override val isPlaying: Flow<Boolean> get() = media.isPlaying

    override fun playingDurationMs(): Long? = media.durationMs().takeIf { it > 0L }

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
            if (length > 0L && cache.isCached(key, 0L, length)) {
                TrackAudio.Cached(CachedMediaDataSource(cache, key, length))
            } else {
                null
            }
            // 缓存可能正随播放器释放而关闭，下一轮再看
        }.getOrNull()
    }

    override suspend fun decode(audio: TrackAudio): TrackFeatures? {
        val job = currentCoroutineContext()
        var nextPowerCheck = 0L
        return TrackFeatureDecoder(context()).decode(audio) {
            job.ensureActive()
            val now = SystemClock.elapsedRealtime()
            // 查询省电状态要跨进程，不必每一帧都问
            val due = now >= nextPowerCheck
            if (due) nextPowerCheck = now + POWER_CHECK_MS
            !due || !shouldDeferAnalysis()
        }
    }

    override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> =
        (if (allowNetwork) media.lyrics(song) else media.storedLyrics(song)).withoutLyricCredits()
            .filter { it.text.isNotBlank() }
            .map { TimedLyric(it.startTimeMs, it.text) }

    override fun shouldDeferAnalysis(): Boolean =
        (context().getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true

    override fun nowMs(): Long = System.currentTimeMillis()

    internal companion object {
        /** 试听片段的缓存键；只有几十秒，不能代表整首歌。 */
        private const val PREVIEW_KEY_PREFIX = "netease-preview-"
        private const val POWER_CHECK_MS = 1_000L

        fun isPreviewCacheKey(key: String): Boolean = key.startsWith(PREVIEW_KEY_PREFIX)

        fun isLocalMediaUrl(url: String): Boolean =
            url.startsWith("/") || url.startsWith("file://") || url.startsWith("content://")

        /** 单线程且低优先级：解码和分析让路给音频线程与界面。 */
        val analysisDispatcher: CoroutineDispatcher by lazy {
            Executors.newSingleThreadExecutor { task ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    task.run()
                }, "track-insight").apply { isDaemon = true }
            }.asCoroutineDispatcher()
        }
    }
}
