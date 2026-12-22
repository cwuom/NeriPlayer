package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.theme.NeriMotion

internal const val RulerMinMinutes = 1
internal const val RulerMaxMinutes = 180
internal const val LabelEveryMinutes = 10
private const val MiddleTickEveryMinutes = 5

private val TickSlot = 10.dp
private val RulerHeight = 72.dp
private val TickAreaHeight = 40.dp
private val PointerWidth = 3.dp

/** 横向刻度尺的位置：最靠近中间指针的那一格就是选中的分钟数。 */
@Stable
internal class MinuteRulerState(val list: LazyListState, val tickWidthPx: Float) {
    val minutes: Int by derivedStateOf {
        (RulerMinMinutes + (positionPx / tickWidthPx).roundToInt()).coerceIn(RulerMinMinutes, RulerMaxMinutes)
    }

    /** 松手后还在惯性滑行 */
    var gliding by mutableStateOf(false)

    private val positionPx: Float
        get() = list.firstVisibleItemIndex * tickWidthPx + list.firstVisibleItemScrollOffset

    fun canTravel(distance: Float): Boolean = positionPx + distance in 0f..indexOf(RulerMaxMinutes) * tickWidthPx

    /** 从现在的位置走过 [distance] 后，离那里最近的整分钟有多远。 */
    fun distanceToWholeMinute(distance: Float): Float =
        ((positionPx + distance) / tickWidthPx).roundToInt() * tickWidthPx - positionPx

    // 每格一样宽，直接按距离滚；按下标滚时隔得远会中途跳过去
    suspend fun animateTo(minutes: Int) {
        list.animateScrollBy(indexOf(minutes) * tickWidthPx - positionPx, NeriMotion.smooth())
    }

    companion object {
        fun indexOf(minutes: Int): Int = minutes.coerceIn(RulerMinMinutes, RulerMaxMinutes) - RulerMinMinutes
    }
}

@Composable
internal fun rememberMinuteRulerState(initialMinutes: Int): MinuteRulerState {
    val list = rememberLazyListState(MinuteRulerState.indexOf(initialMinutes))
    // 和每一格实际排出来的宽度一样取整，否则越往后偏得越多
    val tickWidth = with(LocalDensity.current) { TickSlot.roundToPx() }.toFloat()
    return remember(list, tickWidth) { MinuteRulerState(list, tickWidth) }
}

/** 左右拨动的刻度尺，指针固定在中间，一格一分钟，每过一格轻震、每到整十分钟重震。[valueText] 供读屏朗读。 */
@Composable
internal fun MinuteRuler(state: MinuteRulerState, valueText: String, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val description = stringResource(CoreCommonR.string.sleep_timer_countdown)
    val pointer = MaterialTheme.colorScheme.primary
    MinuteRulerHaptics(state)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(RulerHeight)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = state.minutes.toFloat(),
                    range = RulerMinMinutes.toFloat()..RulerMaxMinutes.toFloat()
                )
                setProgress { target ->
                    scope.launch { state.list.scrollToItem(MinuteRulerState.indexOf(target.roundToInt())) }
                    true
                }
            }
            .drawWithContent {
                drawContent()
                drawLine(
                    color = pointer,
                    start = Offset(size.width / 2f, PointerWidth.toPx() / 2f),
                    end = Offset(size.width / 2f, TickAreaHeight.toPx()),
                    strokeWidth = PointerWidth.toPx(),
                    cap = StrokeCap.Round
                )
            }
    ) {
        RulerTicks(state, PaddingValues(horizontal = (maxWidth - TickSlot) / 2))
    }
}

@Composable
private fun RulerTicks(state: MinuteRulerState, padding: PaddingValues) {
    val decay = rememberSplineBasedDecay<Float>()
    val measurer = rememberTextMeasurer(cacheSize = RulerMaxMinutes / LabelEveryMinutes)
    val style = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val tick = MaterialTheme.colorScheme.onSurface
    LazyRow(
        state = state.list,
        modifier = Modifier.fillMaxWidth().fillMaxHeight().fadeSides(),
        contentPadding = padding,
        flingBehavior = remember(state, decay) { MinuteRulerFling(state, decay) }
    ) {
        items(RulerMaxMinutes - RulerMinMinutes + 1, contentType = { "tick" }) { index ->
            val minutes = RulerMinMinutes + index
            Spacer(
                Modifier.width(TickSlot).fillMaxHeight().drawWithContent {
                    drawTick(minutes, tick)
                    if (minutes % LabelEveryMinutes == 0) drawTickLabel(minutes, measurer, style)
                }
            )
        }
    }
}

private fun DrawScope.drawTick(minutes: Int, color: Color) {
    val (length, alpha) = when {
        minutes % LabelEveryMinutes == 0 -> 26.dp to 0.42f
        minutes % MiddleTickEveryMinutes == 0 -> 20.dp to 0.3f
        else -> 12.dp to 0.18f
    }
    val bottom = TickAreaHeight.toPx()
    drawLine(
        color = color.copy(alpha = alpha),
        start = Offset(size.width / 2f, bottom - length.toPx()),
        end = Offset(size.width / 2f, bottom),
        strokeWidth = 1.5.dp.toPx(),
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawTickLabel(minutes: Int, measurer: TextMeasurer, style: TextStyle) {
    val text = measurer.measure(minutes.toString(), style)
    drawText(
        text,
        topLeft = Offset((size.width - text.size.width) / 2f, size.height - text.size.height)
    )
}

private fun Modifier.fadeSides(): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(
            Brush.horizontalGradient(
                0f to Color.Transparent, 0.22f to Color.Black, 0.78f to Color.Black, 1f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }
