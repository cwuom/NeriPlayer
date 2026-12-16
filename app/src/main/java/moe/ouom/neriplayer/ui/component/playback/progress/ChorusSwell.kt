package moe.ouom.neriplayer.ui.component.playback.progress

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.ui.component.insight.SwellCharacter
import moe.ouom.neriplayer.ui.component.insight.smoothStep

/** 进度条上的高潮段，位置都是 0..1 的比例。 */
internal data class ChorusSwell(
    val start: Float,
    val end: Float,
    val peak: Float,
    val character: SwellCharacter,
    /** 按占比降序，最多取三种 */
    val moods: List<MusicMood>,
    val others: List<ClosedFloatingPointRange<Float>> = emptyList()
) {
    /**
     * 轨道在 [fraction] 处的隆起程度，0..1。
     *
     * [shoulder] 是段外用来过渡的宽度，轨道由此平滑地离开和回到原来的粗细，没有折角。
     */
    fun liftAt(fraction: Float, shoulder: Float): Float {
        val left = start - shoulder
        val right = end + shoulder
        if (fraction <= left || fraction >= right) return 0f
        val width = right - left
        return character.liftAt((fraction - left) / width, (peak - left) / width) * edgeFade(fraction, shoulder)
    }

    /** 播放位置离高潮段有多近：段内为 1，段外在 [shoulder] 内淡到 0。 */
    fun presenceAt(progress: Float, shoulder: Float): Float {
        val distance = when {
            progress < start -> start - progress
            progress > end -> progress - end
            else -> 0f
        }
        return if (shoulder <= 0f) (if (distance == 0f) 1f else 0f) else 1f - smoothStep((distance / shoulder).coerceIn(0f, 1f))
    }

    /** 起伏沿轨道向前传，一段里只容得下一个多波长，窄段也不会碎。 */
    fun rippleAt(fraction: Float, phase: Float): Float {
        val span = (end - start).coerceAtLeast(MIN_SPAN)
        val travel = (fraction - start) / span * RIPPLES_PER_SPAN * 2f * PI.toFloat()
        return 1f + character.ripple * sin(phase * character.cycles - travel)
    }

    /** 高潮贴着进度条两端时，隆起在端点前收住，保住轨道的圆头。 */
    private fun edgeFade(fraction: Float, shoulder: Float): Float {
        if (shoulder <= 0f) return 1f
        return smoothStep((minOf(fraction, 1f - fraction) / shoulder).coerceIn(0f, 1f))
    }

    companion object {
        private const val MIN_SPAN = 0.01f
        private const val RIPPLES_PER_SPAN = 1.2f
        private const val MAX_MOODS = 3

        /** 起止颠倒、超出曲长或占了大半首歌的结果没有指示意义，不画。 */
        private const val MAX_SPAN = 0.6f

        fun from(insight: TrackInsight?, durationMs: Long): ChorusSwell? {
            val chorus = insight?.chorus ?: return null
            if (durationMs <= 0L) return null
            val range = chorus.main.fractions(durationMs) ?: return null
            val moods = insight.mood?.moods.orEmpty().take(MAX_MOODS).map { it.mood }
            val character = SwellCharacter.of(moods.firstOrNull())
            val span = range.endInclusive - range.start
            val measured = chorus.main.peakMs?.let { it.toFloat() / durationMs }
            val peak = (measured ?: (range.start + span * character.rise))
                .coerceIn(range.start + span * 0.15f, range.endInclusive - span * 0.15f)
            return ChorusSwell(
                range.start, range.endInclusive, peak, character, moods,
                chorus.others.mapNotNull { it.fractions(durationMs) }
            )
        }

        private fun ChorusSpan.fractions(durationMs: Long): ClosedFloatingPointRange<Float>? {
            val start = (startMs.toFloat() / durationMs).coerceIn(0f, 1f)
            val end = (endMs.toFloat() / durationMs).coerceIn(0f, 1f)
            return (start..end).takeIf { abs(end - start) in MIN_SPAN..MAX_SPAN && end > start }
        }
    }
}
