package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import moe.ouom.neriplayer.core.player.spatial.fit.FitResult
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitState

/** 一圈声波从耳边散开要多久，同时有这么多圈 */
private const val RING_SECONDS = 2.4
private const val RINGS = 3

/** 头有多宽，占画面的多少 */
private const val HEAD = 0.185f

/** 差 1% 也要看得出来，画的时候放大 */
private const val SHOWN_BIGGER = 2.2f

private class FitColors(val head: Color, val line: Color, val accent: Color)

/**
 * 从头顶往下看的一个人，两边一起冒声波，看不出声音其实在哪边、多靠外
 *
 * 答了哪边，哪边亮一下；调好以后，两侧的声音从普通的位置挪到新的位置
 */
@Composable
internal fun HeadFitStage(state: HeadFitState, modifier: Modifier = Modifier) {
    val colors = with(MaterialTheme.colorScheme) { FitColors(surfaceContainerHighest, outline, primary) }
    val sounding by animateFloatAsState(if (state.round != null) 1f else 0f, tween(420), label = "head-fit-sounding")
    val fitted = (state.result as? FitResult.Fitted)?.head
    val placed = remember { Animatable(0f) }
    LaunchedEffect(fitted) { if (fitted == null) placed.snapTo(0f) else placed.animateTo(1f, NeriMotion.smooth()) }
    val seconds = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(state.round != null) {
        if (state.round == null) return@LaunchedEffect
        val begun = withInfiniteAnimationFrameNanos { it }
        while (true) withInfiniteAnimationFrameNanos { seconds.doubleValue = (it - begun) / 1e9 }
    }
    val answered = remember { Animatable(1f) }
    LaunchedEffect(state.answers.size) {
        if (state.answers.isEmpty()) return@LaunchedEffect
        answered.snapTo(0f)
        answered.animateTo(1f, tween(900, easing = NeriMotion.SmoothInOut))
    }
    val nose = remember { Path() }
    Canvas(modifier.clearAndSetSemantics {}) {
        val half = size.width * HEAD
        for (left in listOf(true, false)) {
            if (sounding > 0f) rings(ear(left, half), half, seconds.doubleValue, colors.accent, sounding)
            if (answered.value < 1f && state.answers.lastOrNull() == left) glow(ear(left, half), half, answered.value, colors.accent)
            if (fitted != null) sound(left, half, fitted, placed.value, colors)
        }
        person(half, nose, colors)
    }
}

private fun DrawScope.ear(left: Boolean, half: Float) = Offset(center.x + (if (left) -1 else 1) * half * 1.08f, center.y)

/** 头、鼻子和戴着耳机的两只耳朵 */
private fun DrawScope.person(half: Float, nose: Path, colors: FitColors) {
    val (wide, tall) = half to half * 1.2f
    val line = Stroke(1.5.dp.toPx())
    nose.reset()
    nose.moveTo(center.x - wide * 0.24f, center.y - tall * 0.94f)
    nose.quadraticTo(center.x, center.y - tall * 1.34f, center.x + wide * 0.24f, center.y - tall * 0.94f)
    nose.close()
    drawPath(nose, colors.head)
    drawPath(nose, colors.line, style = line)
    for (left in listOf(true, false)) {
        val bud = Size(wide * 0.26f, tall * 0.46f)
        val at = ear(left, half)
        drawRoundRect(colors.accent, Offset(at.x - bud.width / 2, at.y - bud.height / 2), bud, CornerRadius(bud.width / 2))
    }
    val corner = Offset(center.x - wide, center.y - tall)
    drawOval(colors.head, corner, Size(wide * 2, tall * 2))
    drawOval(colors.line, corner, Size(wide * 2, tall * 2), style = line)
}

/** 两只耳朵同时冒出一样的声波 */
private fun DrawScope.rings(from: Offset, half: Float, seconds: Double, colour: Color, strength: Float) = repeat(RINGS) { ring ->
    val out = ((seconds / RING_SECONDS + ring.toDouble() / RINGS) % 1).toFloat()
    drawCircle(colour.copy(alpha = 0.42f * (1 - out) * strength), half * lerp(0.3f, 1.5f, out), from, style = Stroke(lerp(3f, 1f, out).dp.toPx()))
}

private fun DrawScope.glow(at: Offset, half: Float, out: Float, colour: Color) {
    val radius = half * lerp(0.7f, 1.9f, out)
    drawCircle(Brush.radialGradient(listOf(colour.copy(alpha = 0.55f * (1 - out)), Color.Transparent), at, radius), radius, at)
}

/** 虚线是普通大小时的位置，实心的是调好以后的 */
private fun DrawScope.sound(left: Boolean, half: Float, head: Float, placed: Float, colors: FitColors) {
    val side = if (left) -1 else 1
    val usual = half * 1.95f
    val radius = half * 0.24f
    val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
    drawCircle(colors.line.copy(alpha = placed.coerceIn(0f, 1f)), radius, Offset(center.x + side * usual, center.y), style = Stroke(1.5.dp.toPx(), pathEffect = dashes))
    val at = Offset(center.x + side * usual * (1 + (head - 1) * SHOWN_BIGGER * placed), center.y)
    drawCircle(Brush.radialGradient(listOf(colors.accent.copy(alpha = 0.28f), Color.Transparent), at, radius * 2.4f), radius * 2.4f, at, alpha = placed.coerceIn(0f, 1f))
    drawCircle(colors.accent, radius * 0.72f * placed.coerceIn(0f, 1f), at)
}
