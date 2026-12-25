package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.animation.core.Spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import kotlin.math.roundToInt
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
 * 大段文字上没有能停的控件，不这样做就永远翻不到那里
 */
@Composable
internal fun Modifier.keyScrollPastEnds(state: ScrollState): Modifier {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val steps = remember(state, scope) { KeyScrollSteps(state, scope) }
    return onKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onKeyEvent false
        }
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        if (focus.moveFocus(direction)) return@onKeyEvent true
        steps.scroll(if (direction == FocusDirection.Up) -KeyScrollStep else KeyScrollStep)
        true
    }
}

/**
 * 连按或按住时从上一次的目标接着往前算，不然新的一步会打断上一步，按得越快走得越慢
 *
 * 只接自己滚的那一次。页面也会为了露出选中项自己滚，那时旧的目标早就不对了
 */
private class KeyScrollSteps(private val state: ScrollState, private val scope: CoroutineScope) {
    private var target = 0
    private var scrolling: Job? = null

    fun scroll(screens: Float) {
        val from = if (scrolling?.isActive == true) target else state.value
        target = (from + state.viewportSize * screens).roundToInt().coerceIn(0, state.maxValue)
        scrolling = scope.launch { state.animateScrollTo(target, NeriMotion.spring(stiffness = Spring.StiffnessMediumLow)) }
    }
}
