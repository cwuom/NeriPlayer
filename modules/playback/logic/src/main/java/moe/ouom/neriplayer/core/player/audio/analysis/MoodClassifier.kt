package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.exp
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 把连续的声学线索映射成可以并存的多种情绪。
 *
 * 每种情绪是「效价 × 唤醒度」平面上的一个点（坐标见 [MusicMood]），离得越近占比越高，所以相邻的情绪会自然并存。
 * 歌词词义先整体拉动效价，再推高具体的情绪；两者都只作用在本来就说得通的邻域里，
 * 几个伤感的词不会把一首快歌判成悲伤。
 */
internal object MoodClassifier {
    private const val MAX_MOODS = 4
    private const val KEEP_RATIO = 0.5f
    private const val SPREAD = 0.2f
    private const val LYRIC_GAIN = 3f
    private const val LYRIC_TONE = 0.44f

    /** 返回按占比降序的情绪，总和为 1；至少一种，至多 [MAX_MOODS] 种。 */
    fun classify(cues: MoodCues, lyricEvidence: Map<MusicMood, Float>): List<MoodShare> {
        val tone = MusicMood.entries.sumOf { (it.valence - 0.5) * (lyricEvidence[it] ?: 0f) }.toFloat()
        val valence = cues.valence + LYRIC_TONE * tone
        val scored = MusicMood.entries
            .map { it to it.match(valence, cues.arousal) * (1f + LYRIC_GAIN * (lyricEvidence[it] ?: 0f)) }
            .sortedByDescending { it.second }
        val strongest = scored.first().second
        val kept = scored.take(MAX_MOODS).filter { it.second >= strongest * KEEP_RATIO }
        val total = kept.sumOf { it.second.toDouble() }.toFloat()
        return kept.map { (mood, score) -> MoodShare(mood, score / total) }
    }

    /** 距离封顶，平面之外的极端输入也总有最近的情绪可选。 */
    private fun MusicMood.match(valence: Float, arousal: Float): Float {
        val dv = (valence.coerceIn(0f, 1f) - this.valence) / SPREAD
        val da = (arousal.coerceIn(0f, 1f) - this.arousal) / SPREAD
        return exp(-0.5f * (dv * dv + da * da))
    }
}
