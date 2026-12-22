package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.lyrics.offset.LYRIC_DEFAULT_OFFSET_STEP_MS
import moe.ouom.neriplayer.ui.component.common.RollingNumber
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private val TickGap = 9.dp
private val TickWidth = 2.dp
private val MinorTick = 10.dp
private val MajorTick = 18.dp
private val NeedleWidth = 3.dp
private val NeedleHeight = 30.dp
private val PressedNeedleHeight = 36.dp
private val RulerHeight = 46.dp
private const val MAJOR_EVERY = 10

/** 指针附近的刻度会长高一点，这是影响到的格数 */
private const val LENS_TICKS = 3.5f
private const val LENS_LIFT = 0.45f

/** 惯性的快慢，单位是每秒；越大停得越快 */
private const val GLIDE_RATE = 6f
private const val MIN_HAPTIC_INTERVAL_MS = 28L

/**
 * 指针固定在中间，手指拖动的是尺子
 *
 * 指针每越过一格，歌词偏移变一次；松手后靠惯性再滑一段，总是停在整格上
 */
@Stable
internal class LyricOffsetRulerState(private val offset: LyricBehaviorSheetState) {
    // 只会变长；原来存的值可能在常用范围之外，滑走以后还要能滑回去
    var range: LyricOffsetSliderRange by mutableStateOf(offset.sliderRange)
        private set
    var positionMs by mutableFloatStateOf(offset.currentOffset.toFloat())
        private set
    private var gliding: Job? = null

    /** 当场生效，正在滑的尺子立刻被按住；排队执行的话，最后几下会把松手后的惯性取消掉 */
    fun drag(deltaMs: Float) {
        gliding?.cancel()
        moveTo(positionMs + deltaMs)
        offset.setSliderValue(positionMs)
    }

    suspend fun release(velocityMsPerSecond: Float) {
        val target = nearestMark(positionMs + velocityMsPerSecond / GLIDE_RATE)
        // 临界阻尼的弹簧从这个初速度出发，走的正好是指数减速；终点挪到整格上也不会顿一下
        val glide = spring<Float>(Spring.DampingRatioNoBouncy, GLIDE_RATE * GLIDE_RATE)
        val settle = if (abs(target - positionMs) > LYRIC_DEFAULT_OFFSET_STEP_MS) glide else NeriMotion.snappy()
        glideTo(target, settle, velocityMsPerSecond) { offset.setSliderValue(it) }
    }

    /** 数值立刻变，尺子随后滑过去；先停下正在滑的，免得它把新的值盖回去 */
    fun select(offsetMs: Float) {
        gliding?.cancel()
        offset.setSliderValue(inRange(offsetMs))
    }

    /** 歌词整体错开很多时，校准的结果在常用范围之外，尺子跟着变长 */
    fun calibrate(offsetMs: Long) {
        gliding?.cancel()
        offset.setSliderValue(offsetMs.toFloat())
        range = range.reaching(offset.currentOffset)
    }

    suspend fun catchUp() = glideTo(offset.currentOffset.toFloat(), NeriMotion.smooth(), 0f) {}

    private suspend fun glideTo(target: Float, spec: AnimationSpec<Float>, velocity: Float, onMove: (Float) -> Unit) =
        coroutineScope {
            gliding?.cancel()
            gliding = coroutineContext.job
            animate(positionMs, target, velocity, spec) { value, _ ->
                moveTo(value)
                onMove(positionMs)
            }
        }

    private fun moveTo(offsetMs: Float) {
        positionMs = inRange(offsetMs)
    }

    private fun inRange(offsetMs: Float): Float = offsetMs.coerceIn(range.min.toFloat(), range.max.toFloat())

    private fun nearestMark(offsetMs: Float): Float =
        snapLyricOffset(inRange(offsetMs)).toFloat()
}

/** 每过一格轻震一下，回到零时重一点；滑得快时隔几格才震，不会连成一片 */
internal class LyricOffsetHaptics(
    private var last: Long,
    private val now: () -> Long = SystemClock::uptimeMillis,
    private val perform: (HapticFeedbackEffect) -> Unit
) {
    private var performedAt = Long.MIN_VALUE / 2

    constructor(context: Context, initial: Long) : this(initial, perform = context::performHapticFeedback)

    fun onOffset(offset: Long) {
        if (offset == last) return
        val home = offset == 0L
        last = offset
        val time = now()
        if (!home && time - performedAt < MIN_HAPTIC_INTERVAL_MS) return
        performedAt = time
        perform(if (home) HapticFeedbackEffect.Click else HapticFeedbackEffect.Tick)
    }
}

/** 歌词偏移：左边说明方向，右边是数值，下面是尺子；[calibration] 在最下面，算出来的偏移交给它的参数 */
@Composable
internal fun LyricOffsetControls(
    state: LyricBehaviorSheetState,
    onCommit: () -> Unit,
    calibration: @Composable (onCalibrated: (Long) -> Unit) -> Unit = {}
) {
    val ruler = remember(state) { LyricOffsetRulerState(state) }
    val scope = rememberCoroutineScope()
    val commit by rememberUpdatedState(onCommit)
    val settle: () -> Unit = {
        commit()
        scope.launch { ruler.catchUp() }
    }
    val select: (Float) -> Unit = { target ->
        ruler.select(target)
        settle()
    }
    LyricSettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = LyricRowPadding, end = LyricRowPadding, top = 10.dp)
                // 归零按钮出现时不把这一行撑高
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(CoreCommonR.string.lyrics_adjust_offset), style = MaterialTheme.typography.titleMedium)
                LyricRowHint(stringResource(lyricOffsetHint(state.currentOffset)))
            }
            LyricOffsetReset(visible = state.currentOffset != 0L) { select(0f) }
            LyricOffsetValue(state.currentOffset)
        }
        LyricOffsetRuler(ruler, state, select, onSettled = { commit() })
        calibration { target ->
            ruler.calibrate(target)
            settle()
        }
    }
}

internal fun lyricOffsetHint(offset: Long): Int = when {
    offset > 0 -> CoreCommonR.string.lyrics_offset_ahead
    offset < 0 -> CoreCommonR.string.lyrics_offset_behind
    else -> CoreCommonR.string.lyrics_offset_hint
}

@Composable
private fun LyricOffsetReset(visible: Boolean, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(160)) + scaleIn(NeriMotion.bouncy(), initialScale = 0.6f),
        exit = fadeOut(tween(110)) + scaleOut(NeriMotion.snappy(), targetScale = 0.6f)
    ) {
        // 归零时尺子自己会震一下
        IconButton(onClick = onClick) {
            Icon(
                imageVector = Icons.Outlined.RestartAlt,
                contentDescription = stringResource(CoreCommonR.string.action_reset),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun LyricOffsetValue(offset: Long) {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(if (offset == 0L) colors.onSurface else colors.primary, tween(220), "lyric-offset-value")
    val style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val spoken = formatLyricOffset(offset)
    Row(
        modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(spoken) },
        horizontalArrangement = Arrangement.End
    ) {
        AnimatedContent(
            targetState = lyricOffsetSign(offset),
            modifier = Modifier.alignByBaseline(),
            transitionSpec = {
                (fadeIn(tween(160)) togetherWith fadeOut(tween(110)))
                    .using(SizeTransform(clip = false) { _, _ -> NeriMotion.snappy() })
            },
            label = "lyric-offset-sign"
        ) { sign -> Text(sign, style = style, color = color) }
        RollingNumber(abs(offset).toInt(), style, color, Modifier.alignByBaseline())
        Text(
            text = " ms",
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.alignByBaseline()
        )
    }
}

/** 减号用数学符号，和加号一样宽 */
internal fun lyricOffsetSign(offset: Long): String = when {
    offset > 0 -> "+"
    offset < 0 -> "\u2212"
    else -> ""
}

@Composable
private fun LyricOffsetRuler(
    ruler: LyricOffsetRulerState,
    state: LyricBehaviorSheetState,
    onSelect: (Float) -> Unit,
    onSettled: () -> Unit
) {
    LyricOffsetHapticsEffect(state)
    val msPerPx = LYRIC_DEFAULT_OFFSET_STEP_MS / with(LocalDensity.current) { TickGap.toPx() }
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val grip by animateFloatAsState(if (dragged) 1f else 0f, NeriMotion.snappy(), label = "lyric-offset-grip")
    val colors = MaterialTheme.colorScheme
    Canvas(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp)
            .height(RulerHeight)
            .pointerInput(ruler, msPerPx) {
                detectTapGestures { onSelect(ruler.positionMs + (it.x - size.width / 2f) * msPerPx) }
            }
            .draggable(
                state = rememberDraggableState { delta -> ruler.drag(-delta * msPerPx) },
                orientation = Orientation.Horizontal,
                interactionSource = interactions,
                onDragStopped = { velocity ->
                    ruler.release(-velocity * msPerPx)
                    onSettled()
                }
            )
            .lyricOffsetSemantics(stringResource(CoreCommonR.string.lyrics_adjust_offset), state.currentOffset, ruler.range, onSelect)
    ) {
        drawTicks(ruler, colors.onSurface, colors.primary)
        drawNeedle(colors.primary, lerp(NeedleHeight.toPx(), PressedNeedleHeight.toPx(), grip))
    }
}

/** 跟着数值震，拖动、惯性和归零都算 */
@Composable
@NonRestartableComposable
private fun LyricOffsetHapticsEffect(state: LyricBehaviorSheetState) {
    val context = LocalContext.current
    LaunchedEffect(state, context) {
        val haptics = LyricOffsetHaptics(context, state.currentOffset)
        snapshotFlow { state.currentOffset }.collect(haptics::onOffset)
    }
}

/** 读屏里它是一个可以上下调的滑块 */
private fun Modifier.lyricOffsetSemantics(
    label: String,
    offset: Long,
    range: LyricOffsetSliderRange,
    onSelect: (Float) -> Unit
): Modifier = clearAndSetSemantics {
    contentDescription = label
    stateDescription = formatLyricOffset(offset)
    progressBarRangeInfo = ProgressBarRangeInfo(offset.toFloat(), range.min.toFloat()..range.max.toFloat(), range.steps)
    setProgress {
        onSelect(it)
        true
    }
}

private fun DrawScope.drawTicks(ruler: LyricOffsetRulerState, idle: Color, passed: Color) {
    val gap = TickGap.toPx()
    val current = ruler.positionMs / LYRIC_DEFAULT_OFFSET_STEP_MS
    val visible = size.width / 2f / gap
    val first = maxOf(ceil(current - visible).toLong(), ruler.range.min / LYRIC_DEFAULT_OFFSET_STEP_MS)
    val last = minOf(floor(current + visible).toLong(), ruler.range.max / LYRIC_DEFAULT_OFFSET_STEP_MS)
    for (mark in first..last) {
        val distance = mark - current
        val x = size.width / 2f + distance * gap
        val fade = edgeFade(distance / visible)
        val color = tickColor(current, mark, idle, passed)
        drawMark(x, tickHeight(mark).toPx() * (1f + LENS_LIFT * lens(distance)), TickWidth.toPx(), color.copy(alpha = color.alpha * fade))
        if (mark == 0L) drawCircle(idle.copy(alpha = 0.7f * fade), 2.dp.toPx(), Offset(x, 3.dp.toPx()))
    }
}

private fun isMajor(mark: Long) = mark % MAJOR_EVERY == 0L

private fun tickHeight(mark: Long): Dp = if (isMajor(mark)) MajorTick else MinorTick

private fun tickColor(current: Float, mark: Long, idle: Color, passed: Color): Color = when {
    isBetweenZeroAnd(current, mark) -> passed.copy(alpha = 0.9f)
    isMajor(mark) -> idle.copy(alpha = 0.5f)
    else -> idle.copy(alpha = 0.24f)
}

/** 从零到指针之间的刻度用强调色，一眼看出偏了多少、往哪边偏 */
internal fun isBetweenZeroAnd(current: Float, mark: Long): Boolean =
    if (current >= 0f) mark > 0 && mark <= current else mark < 0 && mark >= current

private fun lens(distance: Float): Float {
    val near = (1f - abs(distance) / LENS_TICKS).coerceAtLeast(0f)
    return near * near * (3f - 2f * near)
}

/** 越靠两边越淡，尺子看起来是弯过去的 */
private fun edgeFade(fraction: Float): Float = (1f - fraction * fraction).coerceIn(0f, 1f)

private fun DrawScope.drawNeedle(color: Color, height: Float) =
    drawMark(size.width / 2f, height, NeedleWidth.toPx(), color)

private fun DrawScope.drawMark(x: Float, height: Float, width: Float, color: Color) {
    // 圆头会比线段两端各多出半个线宽
    val half = (height - width) / 2f
    drawLine(color, Offset(x, center.y - half), Offset(x, center.y + half), width, StrokeCap.Round)
}
