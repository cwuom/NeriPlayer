package moe.ouom.neriplayer.ui.component.focus

import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val KeyScrollMargin = 0.25f
private const val KeyScrollStep = 0.4f

/**
 * 用按键操作时，选中的那一项不贴着列表的头尾
 *
 * 系统默认只保证选中项进到列表范围里，而列表底部常常被迷你播放器盖着，选中的那行就看不见了。
 * 手指操作时照旧按系统的规则滚动
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberKeyScrollSpec(): BringIntoViewSpec {
    val input = LocalInputModeManager.current
    val system = LocalBringIntoViewSpec.current
    return remember(input, system) { KeyScrollSpec(input, system) }
}

@OptIn(ExperimentalFoundationApi::class)
private class KeyScrollSpec(private val input: InputModeManager, private val system: BringIntoViewSpec) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (input.inputMode != InputMode.Keyboard || size > containerSize) {
            system.calculateScrollDistance(offset, size, containerSize)
        } else {
            keyScrollDistance(offset, size, containerSize)
        }
}

/** 选中项留在列表中间这一段里；比这一段还大的就居中 */
internal fun keyScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
    val start = containerSize * KeyScrollMargin
    val end = containerSize - start
    return when {
        size > end - start -> offset - (containerSize - size) / 2
        offset < start -> offset - start
        offset + size > end -> offset + size - end
        else -> 0f
    }
}

/**
 * 方向键已经没有下一个控件可去时，改成滚动页面
 *
 * 大段文字上没有能停的控件，不这样做就永远翻不到那里。选中的那一段比整屏还长时，也先一屏屏看完再往下走。
 * [first] 抢在控件前面处理：滑条这类控件会把上下键也吃掉，焦点就出不来了
 */
@Composable
internal fun Modifier.keyScrollPastEnds(state: ScrollableState, first: Boolean = false): Modifier {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val host = LocalView.current
    val view = remember(host) { KeyScrollView(host) }
    val steps = remember(state, scope) { KeyScrollSteps(state, scope, view::height) }
    val onKey = onKey@{ event: KeyEvent ->
        val direction = when (event.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onKey false
        }
        if (event.type != KeyEventType.KeyDown) return@onKey false
        val down = direction == FocusDirection.Down
        if (view.hidesMore(down) || !focus.moveFocus(direction)) steps.scroll(if (down) KeyScrollStep else -KeyScrollStep)
        true
    }
    return onGloballyPositioned { view.container = it }.then(if (first) Modifier.onPreviewKeyEvent(onKey) else Modifier.onKeyEvent(onKey))
}

/**
 * 挂在页面上方那排按钮上，[page] 是下面的页面
 *
 * 页面里全是文字时没有能停的地方，焦点一直留在这排按钮上，也要能从这里把整页看完；往上先滚回开头，再离开
 */
@Composable
internal fun Modifier.keyScrollBelow(state: ScrollableState, page: FocusRequester): Modifier {
    val scope = rememberCoroutineScope()
    val window = LocalWindowInfo.current
    val steps = remember(state, scope) { KeyScrollSteps(state, scope) { window.containerSize.height } }
    fun step(can: Boolean, screens: Float): Boolean = can.also { if (it) steps.scroll(screens) }
    return onKeyEvent { event ->
        when {
            event.type != KeyEventType.KeyDown -> false
            event.key == Key.DirectionDown -> page.requestFocus() || step(state.canScrollForward, KeyScrollStep)
            event.key == Key.DirectionUp -> step(state.canScrollBackward, -KeyScrollStep)
            else -> false
        }
    }
}

/** 能看到的这一块 */
private class KeyScrollView(private val host: View) {
    var container: LayoutCoordinates? = null

    fun height(): Int = container?.size?.height ?: 0

    /** 里面选中的那一项一屏装不下，这个方向上还有没露出来的。按键能传到这里，里面就一定有选中的 */
    fun hidesMore(down: Boolean): Boolean {
        val bounds = host.focusedBoundsIn(container?.takeIf { it.isAttached } ?: return false)
        return bounds.height > height() && if (down) bounds.bottom > height() + 1f else bounds.top < -1f
    }
}

/**
 * 连按或按住时接着上一次没走完的往前算，不然新的一步会打断上一步，按得越快走得越慢
 *
 * 到头了就不再记着，往回按时马上能动
 */
private class KeyScrollSteps(private val state: ScrollableState, private val scope: CoroutineScope, private val viewport: () -> Int) {
    private var left = 0f
    private var scrolling: Job? = null

    fun scroll(screens: Float) {
        if (scrolling?.isActive != true) {
            // 内容还没加载出来的列表会让滚动一直等着，等内容出来就自己滚走了
            if (!(if (screens > 0) state.canScrollForward else state.canScrollBackward)) return
            left = 0f
        }
        left += viewport() * screens
        val goal = left
        scrolling = scope.launch {
            var done = 0f
            state.scroll {
                animate(0f, goal, animationSpec = NeriMotion.spring(stiffness = Spring.StiffnessMediumLow)) { at, _ ->
                    val step = at - done
                    done = at
                    left = if (abs(scrollBy(step)) < abs(step) - 0.5f) 0f else goal - done
                }
            }
        }
    }
}

/**
 * 给长的说明文字一个能停的位置
 *
 * 上下都有控件时，方向键会从文字上面跳过去，长到一屏看不全的就读不到了。
 * 按画出来的高度算，字少但行数多的也停得住；几行就看完的不用停，手指操作时也不用
 */
@Composable
internal fun Modifier.readingStop(): Modifier {
    if (LocalInputModeManager.current.inputMode != InputMode.Keyboard) return this
    val window = LocalWindowInfo.current
    var long by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shade by animateFloatAsState(if (focused) 0.08f else 0f, label = "reading-stop")
    val color = LocalContentColor.current
    return onSizeChanged { long = it.height > window.containerSize.run { minOf(width, height) } * LongText }.drawBehind {
        val out = 8.dp.toPx()
        if (shade > 0f) drawRoundRect(color.copy(alpha = shade), Offset(-out, -out / 2), Size(size.width + out * 2, size.height + out), CornerRadius(out))
    }
        // 刚滚进屏幕的那一刻就要停得住，不能等到下一帧
        .focusProperties { canFocus = long }.focusable(interactionSource = interactions)
}

/** 占到屏幕高度的这么多就算长，电视上大约三行 */
private const val LongText = 0.12f
