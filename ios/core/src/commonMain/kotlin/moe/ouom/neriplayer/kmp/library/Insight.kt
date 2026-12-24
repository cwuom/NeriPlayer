package moe.ouom.neriplayer.kmp.library

/** [mood] 是安卓那边落库用的英文名，例如 `sad`；一首歌各情绪的 [weight] 加起来是 1 */
data class MoodWeight(val mood: String, val weight: Float)

/** [peakMs] 是最响的那一刻，没有量到时是 -1 */
data class ChorusMark(val startMs: Long, val endMs: Long, val peakMs: Long = -1)

/** 列表里一行放得下的情绪：占比高的在前，最多三种，再加一个曲风 */
data class SongMoodLine(val moods: List<String>, val tag: String?)

/** 一首歌的高潮和情绪，平台标注与本机分析合成后的结果 */
data class SongInsight(
    /** 占比高的在前，最多四种 */
    val moods: List<MoodWeight>,
    /** 情绪之外的标签，例如曲风 */
    val tags: List<String>,
    /** 每分钟拍数，0 表示不知道 */
    val bpm: Int,
    /** 第一段是主高潮，其余按时间先后 */
    val chorus: List<ChorusMark>,
    /** 主高潮只是平台的粗略估计，还没有得到印证，界面不能当成结论 */
    val isChorusTentative: Boolean,
    val usesPlatform: Boolean,
    val usesAnalysis: Boolean
)

/** 一种情绪听了多久。有几种情绪的歌按占比拆分，所以各情绪加起来就是总时长 */
data class MoodTime(val mood: String, val heardMs: Long, val share: Float, val songs: List<ListenedSong>)

data class TagTime(val tag: String, val heardMs: Long, val songCount: Int)

data class MoodReport(
    val moods: List<MoodTime> = emptyList(),
    val tags: List<TagTime> = emptyList(),
    /** 听过的歌里已经认出情绪的有几首 */
    val analyzedSongs: Int = 0,
    val totalSongs: Int = 0
)
