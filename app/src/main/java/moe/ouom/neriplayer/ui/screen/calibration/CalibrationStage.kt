package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sin
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationCurve
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationEffect
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.PhoneEdge

/** 画面用到的颜色，全部来自主题 */
private class StageColors(val body: Color, val screen: Color, val line: Color, val accent: Color, val quiet: Color, val onAccent: Color)

@Composable
private fun stageColors(): StageColors = with(MaterialTheme.colorScheme) {
    StageColors(body = surfaceContainerHighest, screen = surfaceContainerLow, line = onSurface, accent = primary, quiet = onSurfaceVariant, onAccent = onPrimary)
}

/**
 * 从头到尾只有一幅画：耳机贴到 [place] 说的麦克风那里，声波传进去，屏幕上一行一行长出真正量到的曲线；
 * 量完以后手机的外框长成卡片，那些曲线合成一条，再被压平
 */
@Composable
internal fun CalibrationStage(motion: CalibrationMotion, progress: State<CalibrationProgress>, effect: CalibrationEffect?, place: MicrophonePlace, modifier: Modifier = Modifier) {
    val colors = stageColors()
    val text = rememberTextMeasurer()
    val paths = remember { StagePaths() }
    Canvas(modifier.clearAndSetSemantics {}.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val open = motion.open.value
        val geometry = CalibrationGeometry(size, open.coerceIn(0f, 1.1f), place)
        turned(geometry) {
            phone(geometry, colors, paths, open) {
                waves(geometry, colors, motion)
                ring(geometry, colors, paths, motion)
                upright(geometry) {
                    ridges(geometry, colors, paths, motion, progress.value)
                    if (effect != null) chart(geometry.plot, colors, paths, ((motion.open.value - 0.45f) / 0.55f).coerceIn(0f, 1f), motion.fix.value, effect, text)
                }
            }
            microphone(geometry, colors, motion)
        }
        fadeFar(place.edge, open)
        turned(geometry) { buds(geometry, colors, motion, text) }
    }
}

/** 麦克风那条边转到它真正的方向 */
private fun DrawScope.turned(geometry: CalibrationGeometry, block: DrawScope.() -> Unit) = withTransform({
    translate(geometry.shift.x, geometry.shift.y)
    rotate(geometry.turn)
}, block)

/** 在 [turned] 里面再转回来，曲线要一直横着 */
private fun DrawScope.upright(geometry: CalibrationGeometry, block: DrawScope.() -> Unit) = withTransform({
    rotate(-geometry.turn)
    translate(-geometry.shift.x, -geometry.shift.y)
}, block)

/** 每一帧都重新填，不重新创建 */
private class StagePaths {
    val body = Path()
    val screen = Path()
    val curve = Path()
    val area = Path()
}

private fun Path.round(rect: Rect, corner: Float) {
    reset()
    addRoundRect(RoundRect(rect, CornerRadius(corner.coerceAtLeast(0f))))
}

private fun DrawScope.phone(geometry: CalibrationGeometry, colors: StageColors, paths: StagePaths, open: Float, screen: DrawScope.() -> Unit) {
    val bezel = lerp(size.width * 0.018f, 1.dp.toPx(), open.coerceIn(0f, 1f))
    paths.body.round(geometry.phone, geometry.corner)
    drawPath(paths.body, colors.body)
    paths.screen.round(geometry.phone.deflate(bezel), geometry.corner - bezel)
    drawPath(paths.screen, colors.screen)
    clipPath(paths.screen) { screen() }
}

/** 手机离麦克风远的那半截看不见，往那边渐渐淡掉；长成卡片后整张都在画面里 */
private fun DrawScope.fadeFar(edge: PhoneEdge, open: Float) {
    val near = Offset(size.width / 2, size.height / 2)
    val (far, over) = when (edge) {
        PhoneEdge.BOTTOM -> Offset(near.x, 0f) to 0.4f
        PhoneEdge.TOP -> Offset(near.x, size.height) to 0.4f
        PhoneEdge.LEFT -> Offset(size.width, near.y) to 0.26f
        PhoneEdge.RIGHT -> Offset(0f, near.y) to 0.26f
    }
    val hidden = Color.Black.copy(alpha = open.coerceIn(0f, 1f))
    drawRect(Brush.linearGradient(0f to hidden, over to Color.Black, start = far, end = near), blendMode = BlendMode.DstIn)
}

private fun DrawScope.microphone(geometry: CalibrationGeometry, colors: StageColors, motion: CalibrationMotion) {
    val shown = (1 - motion.open.value * 2).coerceIn(0f, 1f)
    if (shown == 0f) return
    val lit = maxOf(motion.sounding.value, motion.near.floatValue * motion.ring.value)
    val half = size.width * lerp(0.022f, 0.03f, lit)
    val thick = size.width * 0.018f
    drawLine(
        lerp(colors.quiet, colors.accent, lit).copy(alpha = shown),
        geometry.microphone + Offset(-half, -thick / 2), geometry.microphone + Offset(half, -thick / 2), thick, StrokeCap.Round
    )
}

/** 离麦克风越近越满，从靠麦克风的那一头往两边长；找到了就变成一个对勾 */
private fun DrawScope.ring(geometry: CalibrationGeometry, colors: StageColors, paths: StagePaths, motion: CalibrationMotion) {
    val shown = motion.ring.value * (1 - motion.open.value * 2).coerceIn(0f, 1f)
    if (shown == 0f) return
    val near = motion.near.floatValue.coerceIn(0f, 1f)
    val found = motion.found.value.coerceAtLeast(0f)
    val radius = geometry.ringRadius * (1 + 0.06f * found)
    val corner = geometry.ring - Offset(radius, radius)
    val line = Stroke(size.width * 0.026f, cap = StrokeCap.Round)
    drawCircle(Brush.radialGradient(listOf(colors.accent.copy(alpha = 0.34f * near * shown), Color.Transparent), geometry.ring, radius * 1.9f), radius * 1.9f, geometry.ring)
    drawCircle(colors.quiet.copy(alpha = 0.2f * shown), radius, geometry.ring, style = line)
    drawArc(colors.accent.copy(alpha = shown), 90 - 180 * near, 360 * near, useCenter = false, corner, Size(radius * 2, radius * 2), style = line)
    if (found == 0f) return
    drawCircle(colors.accent.copy(alpha = shown), radius * found.coerceAtMost(1f), geometry.ring)
    paths.tick(geometry.ring, radius)
    withTransform({ rotate(-geometry.turn, geometry.ring) }) {
        drawPath(paths.curve, colors.onAccent.copy(alpha = shown * found.coerceAtMost(1f)), style = Stroke(size.width * 0.03f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun StagePaths.tick(at: Offset, radius: Float) {
    curve.reset()
    curve.moveTo(at.x - radius * 0.42f, at.y + radius * 0.02f)
    curve.lineTo(at.x - radius * 0.1f, at.y + radius * 0.34f)
    curve.lineTo(at.x + radius * 0.46f, at.y - radius * 0.3f)
}

private const val LONGEST_WAVE = 0.95

/** 圈从麦克风往里走，越走越淡；圈有多密跟着正在放的音高 */
private fun DrawScope.waves(geometry: CalibrationGeometry, colors: StageColors, motion: CalibrationMotion) {
    val strength = motion.sounding.value
    if (strength == 0f) return
    val length = STEP_SECONDS * CalibrationWaves.SOUNDING
    val step = motion.step.floatValue
    // 试音时还没有进度，圈自己一遍遍地走
    val seconds = if (step > 0f) (step % 1f) * STEP_SECONDS else motion.seconds.doubleValue % STEP_SECONDS
    for (age in CalibrationWaves.ages(seconds, length, LONGEST_WAVE)) {
        val way = (age / LONGEST_WAVE).toFloat()
        drawCircle(
            colors.accent.copy(alpha = strength * 0.42f * (1 - way) * (1 - way)),
            radius = size.width * (0.03f + 0.5f * way), center = geometry.microphone, style = Stroke(lerp(2.4f, 0.8f, way).dp.toPx())
        )
    }
}

private const val LOUDEST = 9f

/** 一行是一段：先随着声音从左到右画一条平线，算完就按量到的样子鼓起来 */
private fun DrawScope.ridges(geometry: CalibrationGeometry, colors: StageColors, paths: StagePaths, motion: CalibrationMotion, progress: CalibrationProgress) {
    val open = motion.open.value.coerceIn(0f, 1f)
    val shown = motion.rows.value * (1 - (open * 1.6f).coerceAtMost(1f))
    if (shown == 0f) return
    val pitch = geometry.plot.height / (progress.total + 1)
    val step = motion.step.floatValue
    for (row in 0 until progress.total) {
        val curve = progress.curves.getOrNull(row)
        val part = if (curve != null) 1f else ((step - row) / CalibrationWaves.SOUNDING.toFloat()).coerceIn(0f, 1f)
        if (part == 0f) return
        val grown = if (row == progress.curves.lastIndex) motion.drawn.value else 1f
        // 合成一条时，每一行都往中间收
        val y = lerp(geometry.plot.top + pitch * (row + 1), geometry.plot.center.y, open)
        val place = Rect(geometry.plot.left, y - pitch * 2.4f, geometry.plot.right, y + pitch * 2.4f)
        val end = curvePath(paths.curve, place, CalibrationCurve.POINTS, part) { point -> if (curve == null) 0f else heightOf(curve, point) * grown }
        val fresh = if (curve == null || row == progress.curves.lastIndex) 1f else 0.42f + 0.34f * row / progress.total
        ridge(paths, place, colors, end, fresh * shown)
        if (curve == null) drawCircle(colors.accent.copy(alpha = shown * motion.sounding.value), 2.6.dp.toPx(), end)
    }
}

/** 前面的一行挡住后面的，看起来有远近 */
private fun DrawScope.ridge(paths: StagePaths, place: Rect, colors: StageColors, end: Offset, alpha: Float) {
    paths.area.reset()
    paths.area.addPath(paths.curve)
    paths.area.lineTo(end.x, place.bottom)
    paths.area.lineTo(place.left, place.bottom)
    paths.area.close()
    drawPath(paths.area, colors.screen.copy(alpha = 0.72f * alpha))
    drawPath(paths.curve, colors.accent.copy(alpha = alpha), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** 只看起伏，整体响度去掉 */
private fun heightOf(curve: List<Float>, point: Int): Float = ((curve[point] - curve.average().toFloat()) / LOUDEST).coerceIn(-1f, 1f)

private val marks = listOf(2_000f to "2k", 4_000f to "4k", 8_000f to "8k")

/** 单独的一张曲线图：先是校准前的样子，再压平 */
@Composable
internal fun CalibrationChart(effect: CalibrationEffect, modifier: Modifier = Modifier) {
    val colors = stageColors()
    val text = rememberTextMeasurer()
    val paths = remember { StagePaths() }
    val fix = remember(effect) { Animatable(0f) }
    LaunchedEffect(fix) { fix.flatten() }
    Canvas(modifier.clearAndSetSemantics {}) {
        chart(Rect(0f, 0f, size.width, size.height - 24.dp.toPx()), colors, paths, shown = 1f, fix.value, effect, text)
    }
}

private fun DrawScope.chart(
    plot: Rect, colors: StageColors, paths: StagePaths, shown: Float, fix: Float, effect: CalibrationEffect, text: TextMeasurer
) {
    if (shown == 0f) return
    scale(plot, colors, text, shown)
    curvePath(paths.curve, plot, effect.before.size, 1f) { (effect.before[it] / LOUDEST).coerceIn(-1f, 1f) * shown }
    drawPath(
        paths.curve, colors.quiet.copy(alpha = 0.45f * shown),
        style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
    )
    val end = curvePath(paths.curve, plot, effect.before.size, 1f) { (lerp(effect.before[it], effect.after[it], fix) / LOUDEST).coerceIn(-1f, 1f) * shown }
    paths.area.reset()
    paths.area.addPath(paths.curve)
    paths.area.lineTo(end.x, plot.center.y)
    paths.area.lineTo(plot.left, plot.center.y)
    paths.area.close()
    drawPath(paths.area, colors.accent.copy(alpha = 0.16f * shown))
    drawPath(paths.curve, colors.accent.copy(alpha = shown), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.scale(plot: Rect, colors: StageColors, text: TextMeasurer, shown: Float) {
    val faint = colors.quiet.copy(alpha = 0.22f * shown)
    drawLine(faint, Offset(plot.left, plot.center.y), Offset(plot.right, plot.center.y), 1.dp.toPx())
    for ((hertz, name) in marks) {
        val x = lerp(plot.left, plot.right, ln(hertz / CalibrationCurve.LOWEST.toFloat()) / ln((CalibrationCurve.HIGHEST / CalibrationCurve.LOWEST).toFloat()))
        drawLine(faint, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
        val label = text.measure(name, TextStyle(fontSize = 11.sp))
        drawText(label, colors.quiet.copy(alpha = 0.8f * shown), Offset(x - label.size.width / 2f, plot.bottom + 5.dp.toPx()))
    }
}

/** 左耳机贴上去，右耳机用不到，放在一边 */
private fun DrawScope.buds(geometry: CalibrationGeometry, colors: StageColors, motion: CalibrationMotion, text: TextMeasurer) {
    val shown = (1 - motion.open.value * 1.7f).coerceIn(0f, 1f)
    if (shown == 0f) return
    val dock = motion.dock.value
    val away = (1 - dock).coerceIn(0f, 1f)
    val seconds = motion.seconds.doubleValue
    fun drift(rate: Double, shift: Double) = sin(seconds * 2 * PI / rate + shift).toFloat() * size.height * 0.012f
    // 沿弧线靠过去，不是直直地滑
    val straight = Offset(lerp(geometry.leftAway.x, geometry.microphone.x, dock), lerp(geometry.leftAway.y, geometry.microphone.y, dock))
    val arc = Offset(0f, size.height * 0.09f * sin(PI * dock.coerceIn(0f, 1f)).toFloat() + drift(3.6, 0.0) * away)
    val sliding = motion.sliding.value
    val (edge, turned) = geometry.edgeAt(motion.edge.value)
    bud(
        lerp(straight + arc, edge, sliding), geometry.bud * lerp(1f, 0.56f, sliding), tilt = lerp(lerp(-30f, 0f, dock), turned, sliding),
        mirrored = false, shade = colors.accent, letter = "L" to colors.onAccent, alpha = shown, text, geometry.turn
    )
    val right = geometry.rightAway + Offset(0f, drift(4.3, 1.7))
    bud(right, geometry.bud * 0.92f, tilt = 26f, mirrored = true, shade = colors.quiet.copy(alpha = 0.3f), letter = "R" to colors.screen, alpha = shown * (1 - sliding.coerceIn(0f, 1f)), text, geometry.turn)
}

private fun DrawScope.bud(
    at: Offset, long: Float, tilt: Float, mirrored: Boolean, shade: Color, letter: Pair<String, Color>, alpha: Float, text: TextMeasurer, turn: Float
) {
    val side = if (mirrored) -1f else 1f
    drawContext.canvas.saveLayer(Rect(at - Offset(long * 1.4f, long * 1.4f), Size(long * 2.8f, long * 2.8f)), Paint().apply { this.alpha = alpha * shade.alpha })
    withTransform({
        translate(at.x, at.y)
        rotate(tilt, Offset.Zero)
        scale(long * side, long, Offset.Zero)
    }) {
        val solid = shade.copy(alpha = 1f)
        drawPath(EarbudShape.neck, solid)
        drawPath(EarbudShape.tip, lerp(solid, Color.Black, 0.25f))
        withTransform({
            translate(EarbudShape.middle.x, EarbudShape.middle.y)
            rotate(EarbudShape.STEM_TILT, Offset.Zero)
        }) {
            drawPath(EarbudShape.body, solid)
            drawPath(EarbudShape.stem, solid)
            drawPath(EarbudShape.slit, letter.second.copy(alpha = 0.3f))
        }
    }
    val middle = EarbudShape.middle * long
    // 整幅画转过去以后，字还是朝上的
    withTransform({
        translate(at.x, at.y)
        rotate(tilt, Offset.Zero)
        rotate(-turn, middle)
    }) {
        val mark = text.measure(letter.first, TextStyle(fontSize = (long * 0.19f).toSp(), fontWeight = FontWeight.Bold))
        drawText(mark, letter.second, middle - Offset(mark.size.width / 2f, mark.size.height / 2f))
    }
    drawContext.canvas.restore()
}
