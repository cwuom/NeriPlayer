package moe.ouom.neriplayer.ui.screen.history.stats.mood

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.stats.insight.MoodListening
import moe.ouom.neriplayer.ui.component.insight.MoodPalette
import moe.ouom.neriplayer.ui.component.insight.SwellCharacter
import moe.ouom.neriplayer.ui.component.insight.smoothStep
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 光谱里的一段；[mood] 为 null 表示归并的其余情绪。 */
internal data class SpectrumBand(val mood: MusicMood?, val start: Float, val end: Float) {
    val center: Float get() = (start + end) / 2f
}

/** 按占比降序的情绪里单独列出前多少种：太小的归并，只剩一种时不必归并。 */
internal fun listedMoodCount(moods: List<MoodListening>): Int {
    val listed = moods.count { it.share >= MIN_LISTED_SHARE }
    return if (moods.size - listed <= 1) moods.size else listed
}

/** 按占比铺满 0..1；只列出前 [limit] 种，其余并成一段，长度之和始终完整。 */
internal fun spectrumBands(moods: List<MoodListening>, limit: Int): List<SpectrumBand> {
    val total = moods.sumOf { it.share.toDouble() }.toFloat()
    if (total <= 0f) return emptyList()
    val shown = moods.take(limit)
    var cursor = 0f
    val bands = shown.map { entry ->
        val start = cursor
        cursor = (cursor + entry.share / total).coerceAtMost(1f)
        SpectrumBand(entry.mood, start, cursor)
    }
    return if (moods.size > limit && cursor < 1f) bands + SpectrumBand(null, cursor, 1f)
    else bands.dropLast(1) + bands.last().copy(end = 1f)
}

/** 光谱在 [fraction] 处的高度，0..1：每种情绪按自己的轮廓隆起，交界处收窄。 */
internal fun spectrumHeightAt(bands: List<SpectrumBand>, fraction: Float): Float {
    val band = bands.firstOrNull { fraction <= it.end } ?: return SPECTRUM_REST
    val width = band.end - band.start
    if (width <= 0f) return SPECTRUM_REST
    val character = SwellCharacter.of(band.mood)
    // 很窄的一段隆不高，否则会变成一根尖刺
    val room = smoothStep((width / SPECTRUM_FULL_WIDTH).coerceIn(0f, 1f))
    return SPECTRUM_REST + (1f - SPECTRUM_REST) * character.liftAt((fraction - band.start) / width) * room
}

/** 整个时段的情绪起伏：宽度是收听占比，轮廓与颜色和进度条上的高潮一致。 */
@Composable
internal fun MoodSpectrum(
    moods: List<MoodListening>,
    limit: Int,
    selected: MusicMood?,
    description: String,
    onSelect: (MusicMood) -> Unit,
    modifier: Modifier = Modifier
) {
    val bands = remember(moods, limit) { spectrumBands(moods, limit) }
    val onDark = MoodPalette.isOnDark(MaterialTheme.colorScheme.onSurface)
    val neutral = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    val focus by animateFloatAsState(if (selected == null) 0f else 1f, NeriMotion.smooth(), label = "mood_focus")
    val latestSelect by rememberUpdatedState(onSelect)
    val path = remember { Path() }
    Spacer(
        modifier
            .fillMaxWidth()
            .height(SpectrumHeight)
            .semantics { contentDescription = description }
            .pointerInput(bands) {
                detectTapGestures { offset ->
                    val fraction = offset.x / size.width.coerceAtLeast(1)
                    bands.firstOrNull { fraction <= it.end }?.mood?.let(latestSelect)
                }
            }
            .drawWithCache {
                val brush = spectrumBrush(bands, size.width) { mood ->
                    val color = mood?.let { MoodPalette.color(it, onDark) } ?: neutral
                    if (mood == selected) color else color.copy(alpha = color.alpha * (1f - 0.68f * focus))
                }
                buildSpectrumPath(path, bands, size.width, size.height, SpectrumStep.toPx())
                onDrawBehind { drawPath(path, brush) }
            }
    )
}

private fun buildSpectrumPath(path: Path, bands: List<SpectrumBand>, width: Float, height: Float, step: Float) {
    path.rewind()
    if (bands.isEmpty() || width <= 0f) return
    val centerY = height / 2f
    val count = (width / step).toInt().coerceAtLeast(2)
    // 两端各收成半个圆头，长度为静止高度
    val cap = height * SPECTRUM_REST / 2f
    fun halfAt(x: Float): Float {
        val half = spectrumHeightAt(bands, x / width) * height / 2f
        val edge = minOf(x, width - x)
        if (edge >= cap) return half
        val drop = cap - edge
        return half * kotlin.math.sqrt((1f - (drop * drop) / (cap * cap)).coerceAtLeast(0f))
    }
    path.moveTo(0f, centerY)
    for (index in 0..count) {
        val x = width * index / count
        path.lineTo(x, centerY - halfAt(x))
    }
    for (index in count downTo 0) {
        val x = width * index / count
        path.lineTo(x, centerY + halfAt(x))
    }
    path.close()
}

/** 相邻情绪在交界处晕开；混色在感知均匀的空间里取点，避免中途发灰。 */
private fun spectrumBrush(bands: List<SpectrumBand>, width: Float, colorOf: (MusicMood?) -> Color): Brush {
    if (bands.isEmpty()) return Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
    val stops = buildList {
        bands.forEachIndexed { index, band ->
            val color = colorOf(band.mood)
            val blend = (band.end - band.start) * SPECTRUM_BLEND
            add(band.start + (if (index == 0) 0f else blend) to color)
            val next = bands.getOrNull(index + 1)
            add(band.end - (if (next == null) 0f else blend) to color)
            if (next != null) {
                val target = colorOf(next.mood)
                val from = band.end - blend
                val to = next.start + (next.end - next.start) * SPECTRUM_BLEND
                for (step in 1..3) add(from + (to - from) * step / 4f to lerp(color, target, step / 4f))
            }
        }
    }
    return Brush.linearGradient(*stops.toTypedArray(), start = Offset.Zero, end = Offset(width, 0f))
}

/** 占比不到这么多的情绪在光谱上窄得看不清，归并成一段 */
private const val MIN_LISTED_SHARE = 0.01f
private const val SPECTRUM_REST = 0.30f
private const val SPECTRUM_FULL_WIDTH = 0.12f
private const val SPECTRUM_BLEND = 0.16f
private val SpectrumHeight = 56.dp
private val SpectrumStep = 1.dp
