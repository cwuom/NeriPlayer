package moe.ouom.neriplayer.ui.component.playback.progress

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import moe.ouom.neriplayer.ui.component.insight.MoodPalette

/** 进度条本来的三种颜色。 */
internal data class SeekTrackInk(val active: Color, val inactive: Color, val thumb: Color)

/**
 * 高潮段怎样给轨道上色。
 *
 * 主情绪落在最高点，其余情绪在两侧晕开；颜色在段外的肩部回到轨道本色，看不到边界。
 *
 * @property reveal 隆起与着色的程度，识别结果到达时由 0 涨到 1
 */
internal class ChorusInk(
    val swell: ChorusSwell,
    private val ink: SeekTrackInk,
    private val moodColors: List<Color>,
    width: Float,
    shoulderWidth: Float,
    private val reveal: Float
) {
    private val shoulder = if (width > 0f) shoulderWidth / width else 0f
    private val activeStops = stops(ink.active, 1f)
    private val inactiveStops = stops(ink.inactive, INACTIVE_STRENGTH)

    fun activeColorAt(fraction: Float): Color = activeStops.colorAt(fraction)

    fun inactiveColorAt(fraction: Float): Color = inactiveStops.colorAt(fraction)

    /** 播放头划过任何一处高潮时跟着换色，离开后恢复。 */
    fun thumbColorAt(fraction: Float): Color =
        lerp(ink.thumb, moodColors.first(), swell.marks.maxOf { it.presenceAt(fraction, shoulder) } * reveal)

    val activeBrush: Brush = activeStops.toBrush(width)
    val inactiveBrush: Brush = inactiveStops.toBrush(width)

    /** 轨道在 [fraction] 处的隆起；只有播放头所在的那一处带着律动。 */
    fun liftAt(fraction: Float, progress: Float, phase: Float): Float {
        var lift = 0f
        for (mark in swell.marks) {
            val still = swell.liftOf(mark, fraction, shoulder)
            if (still <= lift) continue
            val presence = mark.presenceAt(progress, shoulder)
            val ripple = if (presence > 0f) mark.rippleAt(fraction, phase, swell.character) - 1f else 0f
            lift = maxOf(lift, still * (1f + ripple * presence))
        }
        return lift * reveal
    }

    /** 播放头不在任何一处高潮附近，轮廓静止不动。 */
    fun isStillAt(progress: Float): Boolean = swell.marks.all { it.presenceAt(progress, shoulder) == 0f }

    /** 各处隆起的范围，从左到右、互不相交；范围之外轨道就是两条直线，不必逐点采样。 */
    val liftRanges: List<ClosedFloatingPointRange<Float>> = buildList {
        for (mark in swell.marks.sortedBy { it.start }) {
            val from = (mark.start - shoulder).coerceAtLeast(0f)
            val to = (mark.end + shoulder).coerceAtMost(1f)
            val last = lastOrNull()
            if (last != null && from <= last.endInclusive) set(lastIndex, last.start..maxOf(last.endInclusive, to))
            else add(from..to)
        }
    }

    private fun stops(base: Color, strength: Float): List<Pair<Float, Color>> {
        fun tint(color: Color, amount: Float) =
            lerp(base, color.copy(alpha = color.alpha * strength), amount * reveal)

        val apex = moodColors.first()
        val entry = moodColors.getOrElse(1) { apex }
        val exit = moodColors.getOrElse(2) { apex }
        val echo = tint(apex, ECHO_STRENGTH)
        val main = swell.main
        val strength = if (main.isSecondary) ECHO_STRENGTH else 1f
        val inset = main.span * COLOR_INSET
        // 实测峰值可能紧挨着开头，颜色仍在中段过渡，否则次要情绪会被挤成一条窄边
        val heart = main.peak.coerceIn(main.start + main.span * 0.42f, main.end - main.span * 0.42f)
        val sections = swell.others.map { mark ->
            val soft = minOf(shoulder, mark.span / 2f)
            listOf(mark.start + soft to echo, mark.end - soft to echo)
        } + listOf(
            listOf(
                main.start + inset to tint(entry, strength),
                heart to tint(apex, strength),
                main.end - inset to tint(exit, strength)
            )
        )
        val ordered = sections.sortedBy { it.first().first }
        val fade = shoulder + inset
        return buildList {
            add(0f to base)
            add(ordered.first().first().first - fade to base)
            ordered.forEachIndexed { index, section ->
                addAll(section)
                addAll(between(section.last(), ordered.getOrNull(index + 1)?.first(), fade, base))
            }
            add(1f to base)
        }.ascending()
    }

    /** 两处之间褪回轨道本色；靠得太近来不及褪尽时，只在中点淡下去一些，不留硬边。 */
    private fun between(
        from: Pair<Float, Color>, to: Pair<Float, Color>?, fade: Float, base: Color
    ): List<Pair<Float, Color>> {
        if (to == null) return listOf(from.first + fade to base)
        val gap = to.first - from.first
        if (gap >= fade * 2f) return listOf(from.first + fade to base, to.first - fade to base)
        val faded = (gap / (fade * 2f)).coerceIn(0f, 1f)
        return listOf(from.first + gap / 2f to lerp(lerp(from.second, to.second, 0.5f), base, faded))
    }

    private companion object {
        /** 未播放段的着色强度，低到仍然读作“还没播到” */
        const val INACTIVE_STRENGTH = 0.56f

        /** 主高潮之外的各处着色减半，一眼分得出主次 */
        const val ECHO_STRENGTH = 0.55f
        const val COLOR_INSET = 0.14f

        /** 相邻两段的肩部可能交叠；渐变要求位置不减。 */
        fun List<Pair<Float, Color>>.ascending(): List<Pair<Float, Color>> {
            var last = 0f
            return map { (position, color) ->
                last = position.coerceIn(last, 1f)
                last to color
            }
        }

        fun List<Pair<Float, Color>>.toBrush(width: Float): Brush =
            if (width <= 0f) SolidColor(first().second)
            else Brush.linearGradient(*toTypedArray(), start = Offset.Zero, end = Offset(width, 0f))

        fun List<Pair<Float, Color>>.colorAt(fraction: Float): Color {
            val next = indexOfFirst { it.first >= fraction }
            if (next <= 0) return if (next == 0) first().second else last().second
            val (from, start) = this[next - 1]
            val (to, end) = this[next]
            return if (to <= from) end else lerp(start, end, (fraction - from) / (to - from))
        }
    }
}

/** 高潮段的情绪色；没有识别到情绪时用播放页自己的强调色。 */
internal fun ChorusSwell.moodColors(accent: Color, contentColor: Color, enabled: Boolean): List<Color> {
    val onDark = MoodPalette.isOnDark(contentColor)
    val colors = moods.map { MoodPalette.color(it, onDark, harmonizeWith = accent) }.ifEmpty { listOf(accent) }
    return if (enabled) colors else colors.map { it.copy(alpha = DISABLED_ALPHA) }
}

private const val DISABLED_ALPHA = 0.38f
