package moe.ouom.neriplayer.ui.component.insight

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 情绪的颜色。
 *
 * 只规定色相与浓度，明度由所在背景决定：同一种情绪在深浅主题、进度条与统计里都是同一个颜色身份。
 * 唤起度越高颜色越浓，低落的情绪偏冷偏灰。颜色区分不了全部情绪，出现的地方必须同时有文字。
 */
internal object MoodPalette {
    private const val LIGHTNESS_ON_DARK = 0.80f
    private const val LIGHTNESS_ON_LIGHT = 0.65f
    private const val MAX_HUE_SHIFT = 14f

    /** [harmonizeWith] 给出时，色相向它靠拢一小步，避免和封面取色撞在一起。 */
    fun color(mood: MusicMood, onDark: Boolean, harmonizeWith: Color? = null): Color {
        val tone = tone(mood)
        val hue = harmonizeWith?.let { harmonizedHue(tone.hue, it) } ?: tone.hue
        val lightness = (if (onDark) LIGHTNESS_ON_DARK else LIGHTNESS_ON_LIGHT) + tone.lightnessShift
        return oklch(lightness, tone.chroma, hue)
    }

    /** 内容色偏亮说明它画在深色背景上；进度条的背景可能是封面，只能这样反推。 */
    fun isOnDark(contentColor: Color): Boolean = contentColor.copy(alpha = 1f).luminance() > 0.45f

    private fun harmonizedHue(hue: Float, anchor: Color): Float {
        val lab = anchor.copy(alpha = 1f).convert(ColorSpaces.Oklab)
        // 近灰的取色没有可靠的色相
        if (hypot(lab.component2(), lab.component3()) < 0.03f) return hue
        val target = Math.toDegrees(atan2(lab.component3(), lab.component2()).toDouble()).toFloat()
        val gap = ((target - hue + 540f) % 360f) - 180f
        return hue + gap.coerceIn(-MAX_HUE_SHIFT, MAX_HUE_SHIFT) * (1f - abs(gap) / 360f)
    }

    private fun oklch(lightness: Float, chroma: Float, hue: Float): Color {
        val radians = Math.toRadians(hue.toDouble()).toFloat()
        return Color(
            red = lightness,
            green = chroma * cos(radians),
            blue = chroma * sin(radians),
            colorSpace = ColorSpaces.Oklab
        ).convert(ColorSpaces.Srgb)
    }

    private class Tone(val hue: Float, val chroma: Float, val lightnessShift: Float = 0f)

    private val tones = mapOf(
        MusicMood.Happy to Tone(88f, 0.155f, 0.05f),
        MusicMood.Energetic to Tone(55f, 0.165f),
        MusicMood.Euphoric to Tone(338f, 0.185f),
        MusicMood.Passionate to Tone(28f, 0.180f, -0.04f),
        MusicMood.Confident to Tone(303f, 0.170f),
        MusicMood.Sweet to Tone(2f, 0.120f, 0.03f),
        MusicMood.Romantic to Tone(12f, 0.160f),
        MusicMood.Healing to Tone(150f, 0.125f),
        MusicMood.Relaxed to Tone(180f, 0.105f),
        MusicMood.Calm to Tone(215f, 0.090f),
        MusicMood.Dreamy to Tone(292f, 0.120f, 0.02f),
        MusicMood.Longing to Tone(320f, 0.105f),
        MusicMood.Lonely to Tone(268f, 0.105f),
        MusicMood.Sad to Tone(248f, 0.125f),
        MusicMood.Heartbroken to Tone(356f, 0.135f, -0.06f),
        MusicMood.Melancholy to Tone(276f, 0.060f),
        MusicMood.Tense to Tone(112f, 0.135f)
    )

    private fun tone(mood: MusicMood): Tone = tones.getValue(mood)
}
