package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 手指走过这么远换一个词，大约就是大字让位的距离 */
private val WordStep = 84.dp
private val WordGap = 16.dp
internal const val SMALL_WORD = 0.53f
private const val DIMMED_WORD = 0.62f

/** 松手时按这么久的惯性估计要停在哪个词上 */
private const val GLIDE_SECONDS = 0.14f

/**
 * 心情转到了哪里。[position] 是连续的，字的大小、音柱的颜色和轮廓都从它算，所以手指停在两个词中间时一切也停在中间。
 *
 * 到头以后不再吃掉滑动，外面的分区就能接着翻页
 */
@Stable
internal class MoodWheelState(initial: Int, private val count: Int, private val stepPx: Float) {
    var position by mutableFloatStateOf(initial.toFloat())
        private set

    /** 松手或点按以后要停的那个，没在动时就是当前这个 */
    var target by mutableFloatStateOf(initial.toFloat())
        private set

    internal val scrolling = ScrollableState { delta ->
        val before = position
        position = (before - delta / stepPx).coerceIn(0f, count - 1f)
        (before - position) * stepPx
    }

    suspend fun glideTo(index: Int) {
        target = index.toFloat()
        scrolling.scroll { glide(0f) }
    }

    /** 选中的由 [onSettle] 马上报出去，不等动画停稳 */
    internal fun fling(onSettle: (Int) -> Unit) = object : FlingBehavior {
        override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
            val speed = -initialVelocity / stepPx
            val outward = if (speed < 0f) 0f else count - 1f
            // 已经到头还往外甩，是想翻外面的页
            if (speed != 0f && position == outward) return initialVelocity
            val chosen = (position + speed * GLIDE_SECONDS).roundToInt().coerceIn(0, count - 1)
            target = chosen.toFloat()
            onSettle(chosen)
            glide(speed)
            return 0f
        }
    }

    private suspend fun ScrollScope.glide(speed: Float) {
        animate(position, target, speed, NeriMotion.smooth()) { value, _ -> scrollBy((position - value) * stepPx) }
    }
}

@Composable
internal fun rememberMoodWheelState(chosen: Int, count: Int): MoodWheelState {
    val step = with(LocalDensity.current) { WordStep.toPx() }
    val state = remember(count, step) { MoodWheelState(chosen, count, step) }
    LaunchedEffect(state, chosen) { if (state.target.roundToInt() != chosen) state.glideTo(chosen) }
    return state
}

/** 一排心情，选中的那个是大字。左右滑，或者直接点旁边的小字 */
@Composable
internal fun MoodWheel(
    state: MoodWheelState, words: List<String>, ink: Color, inset: Dp, onChoose: (Int) -> Unit, modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val choose by rememberUpdatedState(onChoose)
    val spots = remember(words.size) { WordSpots(words.size) }
    LaunchedEffect(state) {
        snapshotFlow { state.position.roundToInt() }.distinctUntilChanged().drop(1)
            .collect { context.performHapticFeedback(HapticFeedbackEffect.Tick) }
    }
    // 和页面大标题用同一种字，两套主题各有自己的粗细
    val style = MaterialTheme.typography.headlineLarge
    Layout(
        content = {
            words.forEachIndexed { index, word ->
                BasicText(
                    word, style = style, color = { ink }, maxLines = 1, softWrap = false,
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = state.target.roundToInt() == index
                        onClick { choose(index); true }
                    }
                )
            }
        },
        modifier = modifier
            .clipToBounds()
            .fadingEnd(inset)
            .turnsWheel(state, onChoose)
            // 小字缩小以后不好点，整条都能点，点在谁的地盘就选谁
            .pointerInput(state) { detectTapGestures { choose(spots.at(it.x)) } }
    ) { measurables, constraints ->
        val placed = measurables.map { it.measure(Constraints()) }
        val start = inset.roundToPx()
        val limit = (constraints.maxWidth - start * 2).toFloat()
        layout(constraints.maxWidth, placed.maxOf(Placeable::height)) {
            spots.arrange(state.position, placed.map(Placeable::width), limit, start.toFloat(), WordGap.toPx())
            placed.forEachIndexed { index, word ->
                val baseline = word[FirstBaseline].toFloat() / word.height
                word.placeWithLayer(spots.left(index).roundToInt(), 0) {
                    scaleX = spots.scale(index)
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(0f, baseline)
                    alpha = strengthOf(index, state.position)
                }
            }
        }
    }
}

/** 大字最亮。前面只留一个词，再往前的淡出去，不然左边总剩半个字 */
internal fun strengthOf(index: Int, position: Float): Float =
    (DIMMED_WORD + (1f - DIMMED_WORD) * closeness(index, position)) * (index - position + 2f).coerceIn(0f, 1f)

/** 在这一块左右滑也会转动转盘 */
@Composable
internal fun Modifier.turnsWheel(state: MoodWheelState, onChoose: (Int) -> Unit): Modifier {
    val choose by rememberUpdatedState(onChoose)
    return scrollable(state.scrolling, Orientation.Horizontal, flingBehavior = remember(state) { state.fling { choose(it) } })
}

/** 右边放不下的字渐隐，不在卡片边上硬切一刀 */
private fun Modifier.fadingEnd(width: Dp): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
    val fade = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - width.toPx(), size.width)
    onDrawWithContent {
        drawContent()
        drawRect(fade, blendMode = BlendMode.DstIn)
    }
}

private fun closeness(index: Int, position: Float): Float = (1f - abs(index - position)).coerceIn(0f, 1f)

/** 每个词摆在哪、缩到多大 */
internal class WordSpots(private val count: Int) {
    private val lefts = FloatArray(count)
    private val scales = FloatArray(count)

    fun left(index: Int): Float = lefts[index]
    fun scale(index: Int): Float = scales[index]

    /** 大字左边留一个小字的位置，好让人知道往回还有；很长的词缩到 [limit] 以内 */
    fun arrange(position: Float, widths: List<Int>, limit: Float, start: Float, gap: Float) {
        var total = 0f
        for (index in 0 until count) {
            val full = (limit / widths[index]).coerceAtMost(1f)
            scales[index] = SMALL_WORD + (full - SMALL_WORD) * closeness(index, position)
            lefts[index] = total
            total += widths[index] * scales[index] + gap
        }
        fun anchor(index: Int): Float {
            val before = if (index == 0) 0f else widths[index - 1] * SMALL_WORD + gap
            return before.coerceAtMost((limit - widths[index] * scales[index]).coerceAtLeast(0f)) - lefts[index]
        }
        val from = position.toInt().coerceIn(0, count - 1)
        val to = (from + 1).coerceAtMost(count - 1)
        val shift = start + anchor(from) + (anchor(to) - anchor(from)) * (position - from)
        for (index in 0 until count) lefts[index] += shift
    }

    fun at(x: Float): Int = (0 until count).lastOrNull { lefts[it] <= x } ?: 0
}
