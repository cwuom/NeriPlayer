package moe.ouom.neriplayer.ui.component.playback.progress

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt
import moe.ouom.neriplayer.ui.component.playback.MAX_WAVE_SEGMENTS
import moe.ouom.neriplayer.ui.component.playback.resolveWaitingPulseSegmentCount
import moe.ouom.neriplayer.ui.component.playback.resolveWaitingPulseStrength
import moe.ouom.neriplayer.ui.component.playback.resolveWaveSegmentCount

// Material: M3 Expressive 波浪进度, 波浪只画已播放段, 未播放段是平直轨道并在末端留停止点
private val WaveAmplitude = 3.dp
private val WaveLength = 40.dp
private val WaveTrackThickness = 4.dp
private val WaveThumbWidth = 4.dp
private val WaveThumbHeight = 20.dp
private val WaveThumbDragHeight = 28.dp
private val WaveThumbGap = 4.dp
private val WaveStopIndicatorSize = 4.dp

// Clean: 无拇指的扁平胶囊, 按住时加粗给出可拖动反馈
private val FlatTrackThickness = 6.dp
private val FlatTrackDragThickness = 12.dp

// 高潮段: 轨道半高增加多少, 以及波浪振幅放大多少
private val FlatSwellHalfHeight = 3.2.dp
private val WaveSwellHalfHeight = 2.4.dp
private const val WAVE_SWELL_AMPLITUDE = 1.1f
private val SwellSampleSpacing = 1.dp

/** 高潮段两侧用来过渡的宽度。 */
internal val ChorusShoulder = 9.dp

/**
 * 一帧进度条的状态。
 *
 * @property progress 0..1
 * @property amplitude 波浪振幅的倍率，暂停时收到 0
 * @property dragEmphasis 0..1，按住时加粗
 */
internal class SeekTrackFrame(
    val progress: Float,
    val phase: Float,
    val amplitude: Float,
    val dragEmphasis: Float,
    val waiting: Boolean
)

/** 反复使用的路径。播放时每帧都要重画，底轨的形状多半没变，留着上一帧的就不必重新计算和栅格化。 */
internal class SeekTrackPaths {
    val moving = Path()
    val waveBottom = FloatArray(MAX_WAVE_SEGMENTS + 1)
    private val resting = Path()
    private var restingShape: Any? = null

    /** [shape] 为 null 表示形状还在变，每次都重建。 */
    inline fun resting(shape: Any?, build: (Path) -> Unit): Path {
        if (shape == null || shape != restingShape) build(resting)
        restingShape = shape
        return resting
    }
}

internal fun DrawScope.drawSeekTrack(
    flat: Boolean,
    frame: SeekTrackFrame,
    ink: SeekTrackInk,
    chorus: ChorusInk?,
    paths: SeekTrackPaths
) {
    when {
        flat -> drawFlatTrack(frame, ink, chorus, paths)
        frame.waiting -> drawWaitingPulse(frame, ink, chorus)
        else -> drawWaveTrack(frame, ink, chorus, paths)
    }
}

private fun DrawScope.drawFlatTrack(frame: SeekTrackFrame, ink: SeekTrackInk, chorus: ChorusInk?, paths: SeekTrackPaths) {
    val centerY = size.height / 2
    val progressPx = frame.progress * size.width
    val half = lerp(FlatTrackThickness, FlatTrackDragThickness, frame.dragEmphasis).toPx() / 2f
    val lift = FlatSwellHalfHeight.toPx()
    val halfAt = { x: Float -> half + lift * chorus.liftAt(x / size.width, frame) }
    val shape = if (chorus == null || chorus.isStillAt(frame.progress)) Triple(size, half, chorus) else null
    val base = paths.resting(shape) { buildSlab(it, 0f, size.width, chorus, halfAt) }
    drawPath(base, chorus?.inactiveBrush ?: SolidColor(ink.inactive))
    if (frame.waiting) drawWaitingSheen(frame.phase, half, ink.active)
    if (progressPx > 0f) {
        // 矩形裁剪按整像素对齐, 慢速推进时边缘会跳格; 直接画到小数坐标让抗锯齿负责亚像素移动
        val end = progressPx.coerceAtLeast(half * 2f).coerceAtMost(size.width)
        buildSlab(paths.moving, 0f, end, chorus, halfAt)
        drawPath(paths.moving, chorus?.activeBrush ?: SolidColor(ink.active))
    }
}

/** 缓冲时一道柔光沿轨道扫过, 比跳动的竖条安静。 */
private fun DrawScope.drawWaitingSheen(phase: Float, half: Float, color: Color) {
    val centerY = size.height / 2
    val turn = phase / TWO_PI
    val band = size.width * 0.28f
    val center = (turn - kotlin.math.floor(turn)) * (size.width + band) - band / 2f
    clipRect(top = centerY - half, bottom = centerY + half) {
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, color.copy(alpha = 0.32f), Color.Transparent),
                startX = center - band / 2f,
                endX = center + band / 2f
            ),
            start = Offset(half, centerY),
            end = Offset(size.width - half, centerY),
            strokeWidth = half * 2f,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawWaitingPulse(frame: SeekTrackFrame, ink: SeekTrackInk, chorus: ChorusInk?) {
    val centerY = size.height / 2
    val progressPx = frame.progress * size.width
    val segmentCount = resolveWaitingPulseSegmentCount(size.width, 8.dp.toPx())
    val segmentWidth = size.width / segmentCount
    val strokeWidth = (segmentWidth * 0.42f).coerceIn(1.5.dp.toPx(), 3.dp.toPx())
    val minHalfHeight = 2.dp.toPx()
    val maxHalfHeight = 7.dp.toPx()
    repeat(segmentCount) { index ->
        val x = (index + 0.5f) * segmentWidth
        val strength = resolveWaitingPulseStrength(index, segmentCount, frame.phase)
        val halfHeight = minHalfHeight + (maxHalfHeight - minHalfHeight) * strength
        val baseColor = if (x <= progressPx) {
            chorus?.activeColorAt(x / size.width) ?: ink.active
        } else {
            chorus?.inactiveColorAt(x / size.width) ?: ink.inactive
        }
        drawLine(
            color = baseColor.copy(alpha = (baseColor.alpha * (0.55f + 0.45f * strength)).coerceIn(0f, 1f)),
            start = Offset(x, centerY - halfHeight),
            end = Offset(x, centerY + halfHeight),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
    }
    drawWaveThumb(progressPx, WaveThumbHeight.toPx(), chorus?.thumbColorAt(frame.progress) ?: ink.thumb)
}

private fun DrawScope.drawWaveTrack(frame: SeekTrackFrame, ink: SeekTrackInk, chorus: ChorusInk?, paths: SeekTrackPaths) {
    val path = paths.moving
    val progressPx = frame.progress * size.width
    val margin = WaveThumbWidth.toPx() / 2f + WaveThumbGap.toPx()
    val half = WaveTrackThickness.toPx() / 2f
    val lift = WaveSwellHalfHeight.toPx()
    val activeEnd = progressPx - margin
    if (activeEnd > 0f) {
        val brush = chorus?.activeBrush ?: SolidColor(ink.active)
        drawPlayedWave(frame, chorus, paths, activeEnd, brush)
    }

    val stopRadius = WaveStopIndicatorSize.toPx() / 2f
    val inactiveStart = progressPx + margin
    val inactiveEnd = size.width - stopRadius
    if (inactiveEnd > inactiveStart + half * 2f) {
        buildSlab(path, inactiveStart, inactiveEnd, chorus) { x -> half + lift * chorus.liftAt(x / size.width, frame) }
        drawPath(path, chorus?.inactiveBrush ?: SolidColor(ink.inactive))
        drawCircle(ink.active, stopRadius, Offset(inactiveEnd, size.height / 2))
    }
    drawWaveThumb(
        progressPx,
        lerp(WaveThumbHeight, WaveThumbDragHeight, frame.dragEmphasis).toPx(),
        chorus?.thumbColorAt(frame.progress) ?: ink.thumb
    )
}

/** 已播放段的波浪；经过高潮时振幅涨起来，颜色随渐变流过。 */
private fun DrawScope.drawPlayedWave(
    frame: SeekTrackFrame,
    chorus: ChorusInk?,
    paths: SeekTrackPaths,
    activeEnd: Float,
    brush: Brush
) {
    val path = paths.moving
    val centerY = size.height / 2
    val amplitudePx = WaveAmplitude.toPx() * frame.amplitude
    val waveNumber = TWO_PI / WaveLength.toPx()
    val half = WaveTrackThickness.toPx() / 2f
    val lift = WaveSwellHalfHeight.toPx() * (1f - frame.amplitude)
    val widening = chorus != null && lift > 0f && chorus.liftRanges.first().start * size.width < activeEnd
    // 圆头变粗时向轨道内侧收，保持和滑块之间的间隙
    val endRadius = if (widening) capRadius(activeEnd + half) { radius ->
        half + lift * chorus.liftAt((activeEnd + half - radius) / size.width, frame)
    } else half
    val segmentCount = resolveWaveSegmentCount(activeEnd)
    val segmentWidth = (activeEnd + half - endRadius) / segmentCount
    path.rewind()
    for (index in 0..segmentCount) {
        val x = index * segmentWidth
        val swell = chorus.liftAt(x / size.width, frame)
        val amplitude = amplitudePx * (1f + WAVE_SWELL_AMPLITUDE * swell)
        val wave = sin(x * waveNumber + frame.phase)
        val y = centerY + wave * amplitude
        if (!widening) {
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            continue
        }
        when (index) {
            0 -> path.arcTo(Rect(Offset(x, y), half), 90f, 180f, forceMoveTo = true)
            segmentCount -> path.arcTo(Rect(Offset(x, y), endRadius), 270f, 180f, forceMoveTo = false)
            else -> {
                // 收波时沿同一条波形加粗，斜坡处换算成竖直厚度，避免和等宽描边切换时跳变
                val maxSlope = amplitude * waveNumber
                val radius = half * sqrt(1f + maxSlope * maxSlope * (1f - wave * wave)) + lift * swell
                path.lineTo(x, y - radius)
                paths.waveBottom[index] = y + radius
            }
        }
    }
    if (widening) {
        for (index in segmentCount - 1 downTo 1) path.lineTo(index * segmentWidth, paths.waveBottom[index])
        path.close()
        drawPath(path, brush)
    } else {
        drawPath(path, brush, style = Stroke(width = half * 2f, cap = StrokeCap.Round))
    }
}

/**
 * 一段圆头轨道，半高由 [halfAt] 逐点给出。
 *
 * 没有高潮或不在隆起范围内时只有两条直边，和普通圆头线段一致。
 */
private fun DrawScope.buildSlab(path: Path, start: Float, end: Float, chorus: ChorusInk?, halfAt: (Float) -> Float) {
    val centerY = size.height / 2
    val longest = (end - start) / 2f
    val startHalf = capRadius(longest) { radius -> halfAt(start + radius) }
    val endHalf = capRadius(longest) { radius -> halfAt(end - radius) }
    val from = start + startHalf
    val to = end - endHalf
    val swells = chorus?.liftRanges.orEmpty().mapNotNull { range ->
        val left = maxOf(range.start * size.width, from)
        val right = minOf(range.endInclusive * size.width, to)
        (left..right).takeIf { right > left }
    }
    path.rewind()
    path.arcTo(Rect(Offset(from, centerY), startHalf), 90f, 180f, forceMoveTo = true)
    for (swell in swells) sampleAlong(swell) { x -> path.lineTo(x, centerY - halfAt(x)) }
    path.arcTo(Rect(Offset(to, centerY), endHalf), 270f, 180f, forceMoveTo = false)
    for (swell in swells.asReversed()) sampleAlong(swell, backwards = true) { x -> path.lineTo(x, centerY + halfAt(x)) }
    path.close()
}

private inline fun DrawScope.sampleAlong(
    range: ClosedFloatingPointRange<Float>,
    backwards: Boolean = false,
    visit: (Float) -> Unit
) {
    val width = range.endInclusive - range.start
    val samples = ceil(width / SwellSampleSpacing.toPx()).toInt()
    for (index in 0..samples) {
        val travelled = width * index / samples
        visit(if (backwards) range.endInclusive - travelled else range.start + travelled)
    }
}

/** 圆头半径要等于它与轨道相接处的半高；隆起段里两者互相牵动，迭代几次即收敛。 */
private inline fun capRadius(longest: Float, halfAtJoint: (Float) -> Float): Float {
    var radius = 0f
    repeat(4) { radius = halfAtJoint(radius).coerceAtMost(longest) }
    return radius
}

private fun DrawScope.drawWaveThumb(progressPx: Float, heightPx: Float, color: Color) {
    val widthPx = WaveThumbWidth.toPx()
    // 过渡动画里进度条可能只剩几个像素宽，放不下拖动条
    if (size.width <= widthPx) return
    val x = progressPx.coerceIn(widthPx / 2f, size.width - widthPx / 2f)
    drawRoundRect(
        color = color,
        topLeft = Offset(x - widthPx / 2f, (size.height - heightPx) / 2f),
        size = Size(widthPx, heightPx),
        cornerRadius = CornerRadius(widthPx / 2f)
    )
}

private fun ChorusInk?.liftAt(fraction: Float, frame: SeekTrackFrame): Float =
    this?.liftAt(fraction, frame.progress, frame.phase) ?: 0f

private const val TWO_PI = 2f * PI.toFloat()
