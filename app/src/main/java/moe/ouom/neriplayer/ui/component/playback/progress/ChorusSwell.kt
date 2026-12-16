package moe.ouom.neriplayer.ui.component.playback.progress

import kotlin.math.PI
import kotlin.math.sin
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.ui.component.insight.SwellCharacter
import moe.ouom.neriplayer.ui.component.insight.smoothStep

/**
 * 一处高潮，位置都是 0..1 的比例。
 *
 * @property prominence 隆起与着色相对主高潮的分量，主高潮为 1；[isSecondary] 的各处矮一些、淡一些
 */
internal data class ChorusMark(val start: Float, val end: Float, val peak: Float, val prominence: Float = 1f) {
    val span: Float get() = end - start
    val isSecondary: Boolean get() = prominence < 1f

    operator fun contains(fraction: Float): Boolean = fraction in start..end

    /** 播放位置离这一处有多近：段内为 1，段外在 [shoulder] 内淡到 0。 */
    fun presenceAt(progress: Float, shoulder: Float): Float {
        val distance = maxOf(start - progress, progress - end, 0f)
        return if (shoulder <= 0f) (if (distance == 0f) 1f else 0f) else 1f - smoothStep((distance / shoulder).coerceIn(0f, 1f))
    }

    /** 起伏沿轨道向前传，一段里只容得下一个多波长，窄段也不会碎。 */
    fun rippleAt(fraction: Float, phase: Float, character: SwellCharacter): Float {
        val travel = (fraction - start) / span * RIPPLES_PER_SPAN * 2f * PI.toFloat()
        return 1f + character.ripple * sin(phase * character.cycles - travel)
    }

    private companion object {
        const val RIPPLES_PER_SPAN = 1.2f
    }
}

/** 进度条上的全部高潮：[main] 隆起最高，[others] 是矮一些的小丘；[main] 只是粗略估计时与小丘同高。 */
internal data class ChorusSwell(
    val main: ChorusMark,
    val character: SwellCharacter,
    /** 按占比降序，最多取三种 */
    val moods: List<MusicMood>,
    val others: List<ChorusMark> = emptyList()
) {
    val marks: List<ChorusMark> = others + main

    fun markAt(fraction: Float): ChorusMark? = marks.lastOrNull { fraction in it }

    /**
     * 轨道在 [fraction] 处的隆起程度，0..1。
     *
     * [shoulder] 是段外用来过渡的宽度，轨道由此平滑地离开和回到原来的粗细，没有折角；
     * 相邻两处的肩部交叠时取较高者，轮廓仍然连续。
     */
    fun liftAt(fraction: Float, shoulder: Float): Float {
        var lift = 0f
        for (mark in marks) lift = maxOf(lift, liftOf(mark, fraction, shoulder))
        return lift
    }

    fun liftOf(mark: ChorusMark, fraction: Float, shoulder: Float): Float {
        val left = mark.start - shoulder
        val right = mark.end + shoulder
        if (fraction <= left || fraction >= right) return 0f
        val width = right - left
        return character.liftAt((fraction - left) / width, (mark.peak - left) / width) *
            edgeFade(fraction, shoulder) * mark.prominence
    }

    /** 高潮贴着进度条两端时，隆起在端点前收住，保住轨道的圆头。 */
    private fun edgeFade(fraction: Float, shoulder: Float): Float {
        if (shoulder <= 0f) return 1f
        return smoothStep((minOf(fraction, 1f - fraction) / shoulder).coerceIn(0f, 1f))
    }

    companion object {
        private const val MIN_SPAN = 0.01f
        private const val MAX_MOODS = 3
        private const val OTHER_PROMINENCE = 0.5f
        private const val PEAK_INSET = 0.15f

        /** 起止颠倒、超出曲长或占了大半首歌的结果没有指示意义，不画。 */
        private const val MAX_SPAN = 0.6f

        fun from(insight: TrackInsight?, durationMs: Long): ChorusSwell? {
            val chorus = insight?.chorus ?: return null
            if (durationMs <= 0L) return null
            val moods = insight.mood?.moods.orEmpty().take(MAX_MOODS).map { it.mood }
            val character = SwellCharacter.of(moods.firstOrNull())
            val main = chorus.main.toMark(durationMs, character, if (chorus.tentative) OTHER_PROMINENCE else 1f) ?: return null
            return ChorusSwell(
                main, character, moods,
                chorus.others.mapNotNull { it.toMark(durationMs, character, OTHER_PROMINENCE)?.clearOf(main) }
                    .sortedBy { it.start }
                    .fold(emptyList()) { placed, mark -> placed + listOfNotNull(mark.after(placed.lastOrNull()?.end ?: 0f)) }
            )
        }

        /** 首尾略有重叠的两处在画面上各占一段，点按时才分得清是哪一处。 */
        private fun ChorusMark.clearOf(main: ChorusMark): ChorusMark? = when {
            start < main.start -> trimmed(start, minOf(end, main.start))
            else -> after(main.end)
        }

        private fun ChorusMark.after(bound: Float): ChorusMark? = trimmed(maxOf(start, bound), end)

        private fun ChorusMark.trimmed(from: Float, to: Float): ChorusMark? {
            if (from == start && to == end) return this
            if (to - from < MIN_SPAN) return null
            val inset = (to - from) * PEAK_INSET
            return copy(start = from, end = to, peak = peak.coerceIn(from + inset, to - inset))
        }

        private fun ChorusSpan.toMark(durationMs: Long, character: SwellCharacter, prominence: Float): ChorusMark? {
            val start = (startMs.toFloat() / durationMs).coerceIn(0f, 1f)
            val end = (endMs.toFloat() / durationMs).coerceIn(0f, 1f)
            val span = end - start
            if (span !in MIN_SPAN..MAX_SPAN) return null
            val measured = peakMs?.let { it.toFloat() / durationMs }
            val peak = (measured ?: (start + span * character.rise)).coerceIn(start + span * PEAK_INSET, end - span * PEAK_INSET)
            return ChorusMark(start, end, peak, prominence)
        }
    }
}
