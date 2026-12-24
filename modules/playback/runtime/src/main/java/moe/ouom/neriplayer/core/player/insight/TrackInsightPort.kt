package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord

/** 识别任务对外界的全部依赖，测试用假实现替换。 */
internal interface TrackInsightPort : PlatformInsightPort, LocalInsightPort, PlayingAudioPort

internal interface TrackInsightStorePort {
    suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord?
    /** 为 null 的那一项保留已有的答案；[overwrite] 为 false 时不替换另一版录音的结论 */
    suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean = true)
    /** 作废旧曲目的平台结论，并记下现在对应的 [subject] */
    suspend fun rematch(identityKey: String, subject: String?)
    fun nowMs(): Long
}

/** 带 suspend 的查询都会联网，请求失败抛异常。 */
internal interface PlatformInsightPort : TrackInsightStorePort {
    /** 这首歌对应的平台曲目编号，只看已有信息；null 表示没有对应曲目 */
    fun platformSubject(song: SongItem): String?

    /** 核对录音版本后给出可用的曲目编号；null 表示版本不符 */
    suspend fun resolvePlatformSong(song: SongItem): Long?
    suspend fun platformChorus(songId: Long): TrackChorus?
    suspend fun platformMood(songId: Long): TrackMood?
}

internal interface LocalInsightPort : TrackInsightStorePort {
    /** 这首歌的实际时长；换过音源时与歌曲资料里的时长不同，未知时为 null */
    fun playingDurationMs(): Long?

    /** 返回 null 表示此刻不便解码，歌曲本身没有问题 */
    suspend fun decode(audio: TrackAudio): TrackFeatures?

    /** [allowNetwork] 为 false 时只读本机已有的歌词 */
    suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric>

    /** 省电模式等不适合占用处理器的时刻；可以频繁查询 */
    fun shouldDeferAnalysis(): Boolean
}

internal interface PlayingAudioPort {
    val isPlaying: Flow<Boolean>

    /** 正在播放的录音有多长，单位毫秒；尚未就绪时不大于 0 */
    val recordingMs: Flow<Long>

    /** 当前正在播放的音频；尚未缓存完整时返回 null，绝不为此联网 */
    suspend fun currentAudio(song: SongItem): TrackAudio?
}
