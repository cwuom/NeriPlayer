package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChartKind
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 折线、面积和环形图，放在一张卡片里 */
@Composable
internal fun PageChart(block: ChartBlock) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) { contentDescription = chartWords(block) },
    verticalArrangement = Arrangement.spacedBy(12.dp)
) { if (block.kind == ChartKind.Donut) DonutChart(block) else LineChart(block) }

/** 没写颜色时依次用主题里的几种，不同的线看得出是哪一条 */
@Composable
@ReadOnlyComposable
private fun chartInk(color: PageColor?, index: Int): Color = with(MaterialTheme.colorScheme) {
    color?.let(::inkOf) ?: when (index % 4) {
        0 -> primary
        1 -> tertiary
        2 -> secondary
        else -> primary.copy(alpha = 0.45f)
    }.let { if (index < 4) it else it.copy(alpha = it.alpha * 0.6f) }
}

/** 整数不带小数点 */
internal fun chartNumber(value: Float): String = if (value % 1f == 0f && abs(value) < 1e9f) value.toLong().toString() else "%.1f".format(Locale.ROOT, value)

internal fun chartWords(block: ChartBlock): String = if (block.kind == ChartKind.Donut) {
    block.slices.joinToString { "${it.title} ${it.label.ifEmpty { chartNumber(it.value) + block.unit }}" }
} else block.series.joinToString { line -> "${line.title} ${line.values.minOrNull()?.let(::chartNumber).orEmpty()}–${line.values.maxOrNull()?.let(::chartNumber).orEmpty()}${block.unit}" }

@Composable
private fun LineChart(block: ChartBlock) {
    val scheme = MaterialTheme.colorScheme
    val inks = block.series.mapIndexed { index, line -> chartInk(line.color, index) }
    val rise = remember(block.key) { Animatable(0f) }
    LaunchedEffect(block.key) { rise.animateTo(1f, NeriMotion.smooth()) }
    val range = block.range()
    val grid = scheme.onSurface.copy(alpha = 0.08f)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(block.height.dp)) {
                for (step in 0..GRID_LINES) (size.height * step / GRID_LINES).let { y -> drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                block.series.forEachIndexed { index, line -> drawSeries(line.values, range, inks[index], block.kind == ChartKind.Area, rise.value) }
            }
            if (block.labels.isNotEmpty()) ChartLabels(block.labels)
        }
        Column(Modifier.height(block.height.dp), Arrangement.SpaceBetween) {
            ChartNote(chartNumber(range.endInclusive) + block.unit)
            ChartNote(chartNumber(range.start) + block.unit)
        }
    }
    if (block.legend && block.series.any { it.title.isNotEmpty() }) FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        block.series.forEachIndexed { index, line -> if (line.title.isNotEmpty()) ChartLegend(line.title, "", inks[index]) }
    }
}

@Composable
private fun ChartNote(text: String) =
    Text(text, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)

/** 每个字写在自己那个点的正下方，头尾的稍微伸出去一点。放不下时隔几个写一个，最后一个一定在 */
@Composable
private fun ChartLabels(labels: List<String>) = Layout({ labels.forEach { ChartNote(it) } }, Modifier.fillMaxWidth()) { notes, constraints ->
    val placed = notes.map { it.measure(Constraints(maxWidth = constraints.maxWidth)) }
    val width = constraints.maxWidth
    val out = LabelOut.roundToPx()
    val widest = placed.maxOf { it.width }
    val step = labelStep(placed.size, widest + (widest / 2 - out).coerceAtLeast(0) + LabelGap.roundToPx(), width)
    layout(width, placed.maxOf { it.height }) {
        placed.forEachIndexed { index, note ->
            val x = pointX(index, placed.size, width.toFloat()) - note.width / 2f
            if ((placed.lastIndex - index) % step == 0) note.placeRelative(x.toInt().coerceIn(-out, maxOf(width - note.width, 0) + out), 0)
        }
    }
}

/** 每隔几个写一个才不会叠在一起。[each] 是一个字连同空隙要占的宽度 */
internal fun labelStep(count: Int, each: Int, width: Int): Int = if (count < 2) 1 else ceil(each.toFloat() * (count - 1) / width.coerceAtLeast(1)).toInt().coerceAtLeast(1)

/** 只有一个点时在正中间 */
private fun pointX(index: Int, count: Int, width: Float): Float = if (count == 1) width / 2 else width * index / (count - 1)

private fun DrawScope.drawSeries(values: List<Float>, range: ClosedFloatingPointRange<Float>, ink: Color, filled: Boolean, rise: Float) {
    val points = chartPoints(values, range, size, rise)
    if (points.isEmpty()) return
    val path = smoothPath(points)
    if (filled) {
        val area = Path().apply {
            addPath(path)
            lineTo(points.last().x, size.height)
            lineTo(points.first().x, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(ink.copy(alpha = ink.alpha * 0.36f), ink.copy(alpha = 0f))))
    }
    drawPath(path, ink, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (points.size <= MAX_DOTS) points.forEach { drawCircle(ink, 3.dp.toPx(), it) }
}

/** 只有一个点时画在正中间。[rise] 从 0 到 1 时线从底下升上来 */
internal fun chartPoints(values: List<Float>, range: ClosedFloatingPointRange<Float>, size: Size, rise: Float): List<Offset> {
    val tall = range.endInclusive - range.start
    return values.mapIndexed { index, value ->
        Offset(pointX(index, values.size, size.width), size.height * (1f - ((value - range.start) / tall).coerceIn(0f, 1f) * rise))
    }
}

/** 在两个点中间水平地转弯，曲线不会冲过数据的最高和最低 */
private fun smoothPath(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    points.zipWithNext { from, to -> ((from.x + to.x) / 2).let { middle -> cubicTo(middle, from.y, middle, to.y, to.x, to.y) } }
}

@Composable
private fun DonutChart(block: ChartBlock) = Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
    val inks = block.slices.mapIndexed { index, slice -> chartInk(slice.color, index) }
    val shares = remember(block.slices) { block.shares() }
    val turn = remember(block.key) { Animatable(0f) }
    LaunchedEffect(block.key) { turn.animateTo(1f, NeriMotion.smooth()) }
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val side = minOf(block.height, MAX_DONUT).dp
    Box(Modifier.size(side), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { drawDonut(shares, inks, track, turn.value) }
        if (block.center.isNotEmpty()) Text(
            block.center, Modifier.padding(side * 0.2f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
    if (block.legend) Column(Modifier.weight(1f, fill = false).widthIn(max = MAX_LEGEND_WIDTH), Arrangement.spacedBy(8.dp)) {
        block.slices.take(MAX_LEGEND).forEachIndexed { index, slice ->
            ChartLegend(slice.title, slice.label.ifEmpty { chartNumber(slice.value) + block.unit }, inks[index], Modifier.fillMaxWidth())
        }
    }
}

private fun DrawScope.drawDonut(shares: List<Float>, inks: List<Color>, track: Color, turn: Float) {
    val thick = size.minDimension * 0.14f
    val stroke = Stroke(thick)
    val corner = Offset(thick / 2, thick / 2)
    val arc = Size(size.width - thick, size.height - thick)
    drawArc(track, 0f, 360f, false, corner, arc, style = stroke)
    var from = -90f
    shares.forEachIndexed { index, share ->
        val sweep = share * 360f * turn
        // 每块之间留一条细缝，只有一块时不用留
        val gap = if (share in 0.02f..0.98f) DONUT_GAP else 0f
        if (sweep > gap) drawArc(inks[index], from + gap / 2, sweep - gap, false, corner, arc, style = stroke)
        from += sweep
    }
}

@Composable
private fun ChartLegend(title: String, value: String, ink: Color, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(ink, CircleShape))
        Text(title, if (value.isEmpty()) Modifier else Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (value.isNotEmpty()) ChartNote(value)
    }

private const val GRID_LINES = 3
private val LabelGap = 8.dp
private val LabelOut = 8.dp
private const val MAX_DOTS = 14
private const val MAX_LEGEND = 8
private val MAX_LEGEND_WIDTH = 280.dp
private const val MAX_DONUT = 168f
private const val DONUT_GAP = 2.5f
