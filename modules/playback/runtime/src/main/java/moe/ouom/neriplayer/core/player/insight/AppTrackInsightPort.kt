@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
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
    private val audio = PlayingAudioLookup(media)

    override fun platformSubject(song: SongItem): String? = NeteaseTrackInsightSource.subjectOf(song)?.toString()

    override suspend fun resolvePlatformSong(song: SongItem): Long? = platform().resolveSongId(song)

    override suspend fun platformChorus(songId: Long): TrackChorus? = platform().chorus(songId)

    override suspend fun platformMood(songId: Long): TrackMood? = platform().mood(songId)

    override val isPlaying: Flow<Boolean> get() = media.isPlaying

    override val recordingMs: Flow<Long> get() = media.durationMs

    override suspend fun currentAudio(song: SongItem): TrackAudio? = audio.find(song)?.ready
}
