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

    /** 播放头划过高潮时跟着换色，离开后恢复。 */
    fun thumbColorAt(fraction: Float): Color =
        lerp(ink.thumb, moodColors.first(), swell.presenceAt(fraction, shoulder) * reveal)

    val activeBrush: Brush = activeStops.toBrush(width)
    val inactiveBrush: Brush = inactiveStops.toBrush(width)

    /** 轨道在 [fraction] 处的隆起；播放头在段内时带着律动。 */
    fun liftAt(fraction: Float, progress: Float, phase: Float): Float {
        val lift = swell.liftAt(fraction, shoulder) * reveal
        if (lift <= 0f) return 0f
        val presence = swell.presenceAt(progress, shoulder)
        return lift * (1f + (swell.rippleAt(fraction, phase) - 1f) * presence)
    }

    /** 隆起所在的范围；范围之外轨道就是两条直线，不必逐点采样。 */
    val liftRange: ClosedFloatingPointRange<Float>
        get() = (swell.start - shoulder).coerceAtLeast(0f)..(swell.end + shoulder).coerceAtMost(1f)

    private fun stops(base: Color, strength: Float): List<Pair<Float, Color>> {
        fun tint(color: Color, amount: Float) =
            lerp(base, color.copy(alpha = color.alpha * strength), amount * reveal)

        val apex = moodColors.first()
        val entry = moodColors.getOrElse(1) { apex }
        val exit = moodColors.getOrElse(2) { apex }
        val echo = tint(apex, ECHO_STRENGTH)
        val span = swell.end - swell.start
        val inset = span * COLOR_INSET
        // 实测峰值可能紧挨着开头，颜色仍在中段过渡，否则次要情绪会被挤成一条窄边
        val heart = swell.peak.coerceIn(swell.start + span * 0.42f, swell.end - span * 0.42f)
        val sections = swell.others.map { range ->
            val soft = minOf(shoulder, (range.endInclusive - range.start) / 2f)
            listOf(range.start + soft to echo, range.endInclusive - soft to echo)
        } + listOf(
            listOf(
                swell.start + inset to tint(entry, 1f),
                heart to tint(apex, 1f),
                swell.end - inset to tint(exit, 1f)
            )
        )
        return buildList {
            add(0f to base)
            sections.sortedBy { it.first().first }.forEach { section ->
                val fade = shoulder + inset
                add(section.first().first - fade to base)
                addAll(section)
                add(section.last().first + fade to base)
            }
            add(1f to base)
        }.ascending()
    }

    private companion object {
        /** 未播放段的着色强度，低到仍然读作“还没播到” */
        const val INACTIVE_STRENGTH = 0.56f

        /** 同一副歌在别处的复现只着淡色，不隆起 */
        const val ECHO_STRENGTH = 0.34f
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
