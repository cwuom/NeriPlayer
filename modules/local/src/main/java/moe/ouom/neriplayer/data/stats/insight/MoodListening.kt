package moe.ouom.neriplayer.data.stats.insight

import moe.ouom.neriplayer.data.local.database.dao.TrackMoodListeningRow
import moe.ouom.neriplayer.data.model.insight.InsightFusion
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood

/** 一种情绪在统计时段里的份量；[share] 以已识别情绪的收听时长为分母。 */
data class MoodListening(
    val mood: MusicMood,
    val listenMs: Long,
    val share: Float,
    /** 这种情绪占比最高的歌，按收听量降序 */
    val tracks: List<MoodTrackListening>
)

/** 一首歌在统计时段内听了多久，不按情绪拆分。 */
data class MoodTrackListening(val identityKey: String, val listenMs: Long)

data class TagListening(val tag: String, val listenMs: Long, val trackCount: Int)

/**
 * @property analyzedTracks 时段内已有情绪记录的歌曲数
 * @property totalTracks 时段内有收听记录的歌曲数
 */
data class MoodListeningInsights(
    val moods: List<MoodListening> = emptyList(),
    val tags: List<TagListening> = emptyList(),
    val analyzedTracks: Int = 0,
    val totalTracks: Int = 0
)

/**
 * 按情绪汇总收听时长。
 *
 * 一首歌有多种情绪时按占比拆分时长，因此各情绪之和等于总时长，不会重复计算。
 */
internal fun summarizeMoodListening(
    rows: List<TrackMoodListeningRow>,
    preferred: InsightSource,
    totalTracks: Int,
    trackLimit: Int
): MoodListeningInsights {
    val perMood = HashMap<MusicMood, MutableList<Pair<MoodTrackListening, Double>>>()
    val perTag = HashMap<String, TagListening>()
    var analyzed = 0
    for ((key, candidates) in rows.groupBy(TrackMoodListeningRow::identityKey)) {
        val listenMs = candidates.first().listenMs.coerceAtLeast(0L)
        val mood = InsightFusion.mood(candidates.mapNotNull(TrackMoodListeningRow::moodOrNull), preferred) ?: continue
        if (mood.moods.isNotEmpty()) analyzed++
        mood.moods.forEach { perMood.getOrPut(it.mood, ::mutableListOf) += MoodTrackListening(key, listenMs) to listenMs.toDouble() * it.weight }
        mood.tags.forEach { tag ->
            val known = perTag[tag]
            perTag[tag] = TagListening(tag, (known?.listenMs ?: 0L) + listenMs, (known?.trackCount ?: 0) + 1)
        }
    }
    val total = perMood.values.sumOf { tracks -> tracks.sumOf { it.second } }
    return MoodListeningInsights(
        moods = perMood.map { (mood, tracks) ->
            val sum = tracks.sumOf { it.second }
            MoodListening(
                mood = mood,
                listenMs = sum.toLong(),
                share = if (total > 0.0) (sum / total).toFloat() else 0f,
                tracks = tracks.sortedByDescending { it.second }.take(trackLimit).map { it.first }
            )
        }.filter { it.share > 0f }.sortedWith(compareByDescending(MoodListening::share).thenBy { it.mood.ordinal }),
        tags = perTag.values.sortedWith(compareByDescending(TagListening::listenMs).thenBy(TagListening::tag)),
        analyzedTracks = analyzed,
        totalTracks = totalTracks
    )
}

private fun TrackMoodListeningRow.moodOrNull(): TrackMood? = InsightSource.fromStorageKey(source)?.let { origin ->
    TrackMood(TrackInsightCodec.decodeMoods(moods), TrackInsightCodec.decodeTags(tags), source = origin)
}
