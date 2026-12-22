package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.CircularProgressIndicator as MaterialCircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator as MaterialLinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val CleanSpinnerSize = 30.dp
private val CleanSpinnerStroke = 3.dp
private val CleanBarWidth = 240.dp
private val CleanBarHeight = 4.dp
private const val SpinnerTurnMs = 900
private const val SpinnerSweep = 300f
/** Matches the Material ring, so swapping it out while its page is hidden never moves the layout. */
private val MaterialSpinnerSize = 40.dp
private const val BarCycleMs = 1500
private const val ProgressTrackAlpha = 0.10f

/** Indeterminate ring. Clean: one arc that fades towards its tail, turned as a finished layer. */
@Composable
internal fun CircularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp = Dp.Unspecified
) {
    if (!LocalPageOnScreen.current) {
        Spacer(modifier.size(if (NeriDesign.isClean) CleanSpinnerSize else MaterialSpinnerSize))
        return
    }
    if (!NeriDesign.isClean) {
        MaterialCircularProgressIndicator(
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth.orElse(ProgressIndicatorDefaults.CircularStrokeWidth)
        )
        return
    }
    val turn = rememberInfiniteTransition(label = "clean_spinner").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(SpinnerTurnMs, easing = LinearEasing)),
        label = "clean_spinner_turn"
    )
    val stroke = strokeWidth.orElse(CleanSpinnerStroke)
    Spacer(
        modifier = modifier
            .progressSemantics()
            .size(CleanSpinnerSize)
            // 弧线只录制一次，之后每帧只改图层旋转角，不再重画
            .graphicsLayer { rotationZ = turn.value }
            .drawWithCache {
                val width = stroke.toPx()
                val diameter = size.minDimension - width
                val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                // 圆头端帽会伸到 0 度之前，那里已经是渐变的末端色，起点要让出半个线宽
                val capAngle = if (diameter > 0f) (width / diameter * 180f / PI).toFloat() else 0f
                val head = (capAngle + SpinnerSweep) / 360f
                val brush = Brush.sweepGradient(
                    0f to color.copy(alpha = 0f),
                    head to color,
                    1f to color
                )
                onDrawBehind {
                    drawArc(
                        brush = brush,
                        startAngle = capAngle,
                        sweepAngle = SpinnerSweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = Size(diameter, diameter),
                        style = Stroke(width, cap = StrokeCap.Round)
                    )
                }
            }
    )
}

/** Determinate ring; [progress] is read while drawing in both styles. */
@Composable
internal fun CircularProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp = Dp.Unspecified
) {
    if (!NeriDesign.isClean) {
        MaterialCircularProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            strokeWidth = strokeWidth.orElse(ProgressIndicatorDefaults.CircularStrokeWidth)
        )
        return
    }
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = ProgressTrackAlpha)
    val stroke = strokeWidth.orElse(CleanSpinnerStroke)
    Spacer(
        modifier = modifier
            .progressRange(progress)
            .size(CleanSpinnerSize)
            .drawBehind {
                val width = stroke.toPx()
                val diameter = size.minDimension - width
                val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                val arc = Size(diameter, diameter)
                val style = Stroke(width, cap = StrokeCap.Round)
                val sweep = 360f * progress().coerceIn(0f, 1f)
                drawArc(track, 0f, 360f, false, topLeft, arc, style = style)
                if (sweep > 0f) drawArc(color, -90f, sweep, false, topLeft, arc, style = style)
            }
    )
}

/** Indeterminate bar. Clean: a capsule that stretches off one end and is caught up by its tail. */
@Composable
internal fun LinearProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.LinearStrokeCap
) {
    if (!LocalPageOnScreen.current) {
        Spacer(modifier.size(CleanBarWidth, CleanBarHeight))
        return
    }
    if (!NeriDesign.isClean) {
        MaterialLinearProgressIndicator(
            modifier = modifier,
            color = color,
            trackColor = trackColor.orElse(ProgressIndicatorDefaults.linearTrackColor),
            strokeCap = strokeCap
        )
        return
    }
    val cycle = rememberInfiniteTransition(label = "clean_bar").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BarCycleMs, easing = LinearEasing)),
        label = "clean_bar_cycle"
    )
    val track = trackColor.orElse(cleanBarTrack())
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Spacer(
        modifier = modifier
            .progressSemantics()
            .size(CleanBarWidth, CleanBarHeight)
            .drawBehind {
                drawBar(track, 0f, 1f, rtl)
                val segment = indeterminateBarSegment(cycle.value)
                if (segment.endInclusive > segment.start) {
                    drawBar(color, segment.start, segment.endInclusive, rtl)
                }
            }
    )
}

/** Determinate bar. Clean: one continuous capsule, without the Material gap and stop dot. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LinearProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = ProgressIndicatorDefaults.LinearStrokeCap,
    gapSize: Dp = ProgressIndicatorDefaults.LinearIndicatorTrackGapSize,
    drawStopIndicator: (DrawScope.() -> Unit)? = null
) {
    val materialTrack = trackColor.orElse(ProgressIndicatorDefaults.linearTrackColor)
    if (!NeriDesign.isClean) {
        MaterialLinearProgressIndicator(
            progress = progress,
            modifier = modifier,
            color = color,
            trackColor = materialTrack,
            strokeCap = strokeCap,
            gapSize = gapSize,
            drawStopIndicator = drawStopIndicator ?: {
                ProgressIndicatorDefaults.drawStopIndicator(
                    drawScope = this,
                    stopSize = ProgressIndicatorDefaults.LinearTrackStopIndicatorSize,
                    color = color,
                    strokeCap = strokeCap
                )
            }
        )
        return
    }
    val track = trackColor.orElse(cleanBarTrack())
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Spacer(
        modifier = modifier
            .progressRange(progress)
            .size(CleanBarWidth, CleanBarHeight)
            .drawBehind {
                drawBar(track, 0f, 1f, rtl)
                val fraction = progress().coerceIn(0f, 1f)
                if (fraction > 0f) drawBar(color, 0f, fraction, rtl)
            }
    )
}

/** Read inside the semantics pass: a moving value must not recompose the indicator. */
private fun Modifier.progressRange(progress: () -> Float): Modifier = semantics(mergeDescendants = true) {
    progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f)
}

@Composable
private fun cleanBarTrack(): Color =
    MaterialTheme.colorScheme.onSurface.copy(alpha = ProgressTrackAlpha)

/** Head leaves first and the tail follows on the same curve, so the capsule stretches then closes. */
internal fun indeterminateBarSegment(cycle: Float): ClosedFloatingPointRange<Float> {
    val head = NeriMotion.SmoothInOut.transform((cycle / 0.72f).coerceIn(0f, 1f))
    val tail = NeriMotion.SmoothInOut.transform(((cycle - 0.26f) / 0.74f).coerceIn(0f, 1f))
    return tail..maxOf(tail, head)
}

private fun DrawScope.drawBar(color: Color, start: Float, end: Float, rtl: Boolean) {
    val width = ((end - start) * size.width).coerceAtLeast(size.height).coerceAtMost(size.width)
    val left = (start * size.width).coerceAtMost(size.width - width)
    drawRoundRect(
        color = color,
        topLeft = Offset(if (rtl) size.width - left - width else left, 0f),
        size = Size(width, size.height),
        cornerRadius = CornerRadius(size.height / 2f)
    )
}

private fun Dp.orElse(fallback: Dp): Dp = if (this == Dp.Unspecified) fallback else this

private fun Color.orElse(fallback: Color): Color = if (this == Color.Unspecified) fallback else this
