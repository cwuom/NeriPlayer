package moe.ouom.neriplayer.data.insight

import moe.ouom.neriplayer.data.local.database.dao.TrackMoodListeningRow
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.insight.MoodListeningInsights
import moe.ouom.neriplayer.data.stats.insight.TrackInsightCodec
import moe.ouom.neriplayer.data.stats.insight.summarizeMoodListening
import moe.ouom.neriplayer.platform.netease.insight.NeteaseMoodTags

/** 安卓的情绪识别里只在模块内可见、曲库又要用到的几个入口 */
object TrackInsights {
    /** 本地分析算法的版本，与安卓相同；算法改了旧结论就要重算 */
    const val LOCAL_REVISION = 6

    /** 平台可能只给曲风不给情绪，那时标签仍然有用 */
    fun platformMood(tags: List<String>, genres: List<String>, bpm: Int?): TrackMood = TrackMood(
        moods = NeteaseMoodTags.moodsOf(tags),
        tags = genres + NeteaseMoodTags.nonMoodTags(tags),
        bpm = bpm,
        source = InsightSource.Netease
    )

    fun encodeChorus(chorus: TrackChorus?): String = TrackInsightCodec.encodeChorus(chorus)
    fun decodeChorus(text: String, source: InsightSource): TrackChorus? = TrackInsightCodec.decodeChorus(text, source)
    fun encodeMoods(moods: List<MoodShare>): String = TrackInsightCodec.encodeMoods(moods)
    fun decodeMoods(text: String): List<MoodShare> = TrackInsightCodec.decodeMoods(text)
    fun encodeTags(tags: List<String>): String = TrackInsightCodec.encodeTags(tags)
    fun decodeTags(text: String): List<String> = TrackInsightCodec.decodeTags(text)

    fun summarize(rows: List<TrackMoodListeningRow>, preferred: InsightSource, totalTracks: Int, trackLimit: Int): MoodListeningInsights =
        summarizeMoodListening(rows, preferred, totalTracks, trackLimit)
}
