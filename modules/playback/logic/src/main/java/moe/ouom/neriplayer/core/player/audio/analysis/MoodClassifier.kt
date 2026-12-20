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
    private const val UNSUPPORTED_THEME = 0.85f

    /** 返回按占比降序的情绪，总和为 1；至少一种，至多 [MAX_MOODS] 种。 */
    fun classify(cues: MoodCues, lyricEvidence: Map<MusicMood, Float>): List<MoodShare> {
        // 近义的词可能分属多个情绪，共享一次偏移上限，零星的单词仍按原强度参与
        val strength = lyricEvidence.values.sum().coerceAtLeast(1f)
        val tone = lyricEvidence.entries.sumOf { (mood, weight) -> (mood.valence - 0.5) * weight }.toFloat() / strength
        val valence = cues.valence + LYRIC_TONE * tone
        val scored = MusicMood.entries
            .map { it to it.match(valence, cues.arousal, lyricEvidence[it]) }
            .sortedByDescending { it.second }
        val strongest = scored.first().second
        val kept = scored.take(MAX_MOODS).filter { it.second >= strongest * KEEP_RATIO }
        val total = kept.sumOf { it.second.toDouble() }.toFloat()
        return kept.map { (mood, score) -> MoodShare(mood, score / total) }
    }

    // 浪漫和自信靠近中性区域，单靠音色难以确认主题，给有歌词佐证的邻近情绪留出余地
    private fun MusicMood.textWeight(evidence: Float?): Float = when {
        evidence != null -> 1f + LYRIC_GAIN * evidence
        this == MusicMood.Romantic || this == MusicMood.Confident -> UNSUPPORTED_THEME
        else -> 1f
    }

    /** 距离封顶，平面之外的极端输入也总有最近的情绪可选。 */
    private fun MusicMood.match(valence: Float, arousal: Float, evidence: Float?): Float {
        // 歌词越明确，越不依赖音色猜测正负情绪，快慢和激烈程度仍需吻合
        val dv = (valence.coerceIn(0f, 1f) - this.valence) / SPREAD * (1f - (evidence ?: 0f))
        val da = (arousal.coerceIn(0f, 1f) - this.arousal) / SPREAD
        return exp(-0.5f * (dv * dv + da * da)) * textWeight(evidence)
    }
}
