package moe.ouom.neriplayer.core.player.audio.analysis.mood

import kotlin.math.roundToInt
import moe.ouom.neriplayer.core.player.audio.analysis.IntensityAnalyzer
import moe.ouom.neriplayer.core.player.audio.analysis.MoodCueReader
import moe.ouom.neriplayer.core.player.audio.analysis.MoodCues
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures

/**
 * 判断一首歌的效价和唤醒度：手写的规则看整首，[MoodNetwork] 一段一段地听，两边各占一半。
 *
 * 规则在常见的歌上稳，但分不清“响而不快乐”和“静而不悲伤”；网络补上这一块，
 * 遇到没见过的声音时又有规则拉着，不会离谱
 */
internal object MoodListener {
    /** 网络是照着这么长的片段学的 */
    private const val PART_SECONDS = 30f
    private const val NETWORK_SHARE = 0.5f

    fun read(features: TrackFeatures, checkpoint: () -> Unit = {}): MoodCues? {
        val rules = MoodCueReader.read(features, checkpoint) ?: return null
        val heard = parts(features).mapNotNull { listen(features.part(it), checkpoint) }
        if (heard.isEmpty()) return rules
        return rules.copy(
            valence = mix(rules.valence, heard.map { it[0] }),
            arousal = mix(rules.arousal, heard.map { it[1] })
        )
    }

    /** 这一段声音证据不足或数据不完整时返回 null，前奏的一段静音不影响整首歌的结论 */
    fun listen(part: TrackFeatures, checkpoint: () -> Unit = {}): FloatArray? {
        val measured = MoodCueReader.measure(part, checkpoint) ?: return null
        val rules = MoodCueReader.judge(measured) ?: return null
        return MoodNetwork.listen(MoodNetwork.inputs(part, measured, rules)).takeIf { heard -> heard.all { it.isFinite() } }
    }

    private fun mix(rules: Float, heard: List<Float>): Float =
        (rules + NETWORK_SHARE * (heard.average().toFloat() - rules)).coerceIn(0f, 1f)

    /** 去掉首尾静音，平均分成约 [PART_SECONDS] 秒一段 */
    fun parts(features: TrackFeatures): List<IntRange> {
        val audible = IntensityAnalyzer.audibleRange(features)
        val cells = audible.last - audible.first + 1
        val count = (cells * features.cellSeconds / PART_SECONDS).roundToInt().coerceAtLeast(1)
        return List(count) { audible.first + cells * it / count until audible.first + cells * (it + 1) / count }
    }
}
