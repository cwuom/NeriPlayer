package moe.ouom.neriplayer.ui.component.playback.progress

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.ui.component.insight.LocalTrackInsight
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 进度条当前要呈现的高潮段，以及它涌现的进度。 */
internal class ChorusAccent(
    val swell: ChorusSwell,
    private val moodColors: List<Color>,
    private val reveal: () -> Float
) {
    fun ink(size: Size, density: Density, ink: SeekTrackInk): ChorusInk =
        ChorusInk(swell, ink, moodColors, size.width, with(density) { ChorusShoulder.toPx() }, reveal())

    /**
     * 点在隆起处就从高潮的第一拍开始。
     *
     * 已经在高潮里时不吸附，这时点按是想在段内微调。
     */
    fun resolveTap(fraction: Float, progress: Float): Float {
        val inside = fraction in swell.start..swell.end
        return if (inside && progress !in swell.start..swell.end) swell.start else fraction
    }
}

@Composable
internal fun rememberChorusAccent(
    trackKey: String?,
    durationMs: Long,
    accent: Color,
    contentColor: Color,
    enabled: Boolean,
    insight: TrackInsight? = LocalTrackInsight.current
): ChorusAccent? {
    val swell = remember(insight, durationMs) { ChorusSwell.from(insight, durationMs) }
    // 打开播放页时已有结论就直接呈现，播放途中才识别出来的从轨道里涌起
    val reveal = remember(trackKey) { Animatable(if (swell != null) 1f else 0f) }
    LaunchedEffect(reveal, swell != null) {
        if (swell != null) reveal.animateTo(1f, tween(REVEAL_MS, easing = NeriMotion.EmphasizedDecelerate))
        else reveal.snapTo(0f)
    }
    return remember(swell, accent, contentColor, enabled, reveal) {
        swell?.let { ChorusAccent(it, it.moodColors(accent, contentColor, enabled), reveal::value) }
    }
}

private const val REVEAL_MS = 900
