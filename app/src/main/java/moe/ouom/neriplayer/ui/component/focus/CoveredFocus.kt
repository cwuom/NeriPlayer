package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen

private const val FocusRequestFrames = 4
private const val OverlayFocusFrames = 12

/** 刚出现的控件要等布局完成才接得住焦点，前几帧没接住就再试 */
internal suspend fun FocusRequester.requestWhenLaidOut(frames: Int = FocusRequestFrames): Boolean {
    repeat(frames) {
        withFrameNanos { }
        if (runCatching { requestFocus() }.getOrDefault(false)) return true
    }
    return false
}

/**
 * 用手指或空中鼠标点过以后，没有哪一项拿着焦点。再按遥控器时由 [take] 挑一项接住
 *
 * 不接的话方向键会去找盖在下面的那一页，而那里又进不去，怎么按都没有反应
 */
@Composable
internal fun OnKeysReturn(take: suspend () -> Unit) {
    val input = LocalInputModeManager.current
    val latest by rememberUpdatedState(take)
    LaunchedEffect(input) {
        snapshotFlow { input.inputMode }.drop(1).collectLatest { if (it == InputMode.Keyboard) latest() }
    }
}

/**
 * 会被播放页整个盖住的页面
 *
 * 用车机旋钮、键盘或遥控器操作时，盖住期间焦点进不来，露出来时回到原来那一项。
 * 手指操作时什么都不做
 */
@Composable
internal fun Modifier.focusUnderlay(covered: () -> Boolean): Modifier {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    LaunchedEffect(requester, input) {
        snapshotFlow(covered).distinctUntilChanged().drop(1).collect { hidden ->
            if (hidden || input.inputMode != InputMode.Keyboard) return@collect
            withFrameNanos { }
            val restored = runCatching { requester.restoreFocusedChild() }.getOrDefault(false)
            if (!restored) requester.requestWhenLaidOut()
        }
    }
    return focusRequester(requester).focusProperties {
        onEnter = { if (covered() && input.inputMode == InputMode.Keyboard) cancelFocusChange() }
        onExit = { requester.saveFocusedChild() }
    }.focusGroup()
}

/** 盖在上面的整页：打开时接住焦点，方向键不会走到下面；收起后先准备好的内容也不会接住焦点 */
@Composable
internal fun Modifier.focusOverlay(shown: Boolean): Modifier {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val keyboard = input.inputMode == InputMode.Keyboard
    LaunchedEffect(shown, keyboard) { if (shown && keyboard) requester.requestWhenLaidOut(OverlayFocusFrames) }
    return focusRequester(requester).focusProperties {
        onEnter = { if (!shown && keyboard) cancelFocusChange() }
        onExit = { if (shown && requestedFocusDirection.isDirectional()) cancelFocusChange() }
    }.focusGroup()
}

/**
 * 留在内存里但看不见的页面用的输入状态
 *
 * 方向键按位置找下一个控件，不管它看不看得见。藏着的页面一直报告成触屏操作，
 * 里面的按钮就不参与查找，焦点会接着落到看得见的控件上
 */
@Composable
internal fun rememberPageInputMode(hidden: () -> Boolean): InputModeManager {
    val system = LocalInputModeManager.current
    val latestHidden by rememberUpdatedState(hidden)
    return remember(system) { PageInputMode(system) { latestHidden() } }
}

private class PageInputMode(private val system: InputModeManager, private val hidden: () -> Boolean) : InputModeManager {
    override val inputMode: InputMode get() = if (hidden()) InputMode.Touch else system.inputMode

    override fun requestInputMode(inputMode: InputMode): Boolean = system.requestInputMode(inputMode)
}

/**
 * 单行输入框的焦点规则
 *
 * 输入框在触屏操作时也接得住焦点，页面藏起来后要单独关掉。
 * 上下键在一行字里没有用处，用来走到上面或下面的控件，不然遥控器和车机旋钮进了输入框就出不来
 */
@Composable
internal fun Modifier.singleLineFieldFocus(): Modifier {
    val onScreen = LocalPageOnScreen.current
    val focus = LocalFocusManager.current
    return focusProperties { if (!onScreen) canFocus = false }.onPreviewKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onPreviewKeyEvent false
        }
        event.type == KeyEventType.KeyDown && !event.isShiftPressed && focus.moveFocus(direction)
    }
}

/**
 * 页面和浮在它底部的播放条
 *
 * 页面一直铺到播放条下面，按位置找不出“上方”的控件，会跳过整个列表落到顶栏。
 * 从播放条往上走时直接去页面里离它最近的那一项
 */
@Stable
internal class FloatingBarFocus {
    private val pageRequester = FocusRequester()

    val page: Modifier = Modifier.focusRequester(pageRequester).focusGroup()

    val bar: Modifier = Modifier.onKeyEvent {
        it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp && pageRequester.requestFocus(FocusDirection.Up)
    }
}

/** 浮层打开时方向键只在浮层里走，不会跑到下面被挡住的页面上 */
internal fun Modifier.focusTrap(): Modifier = focusProperties {
    onExit = { if (requestedFocusDirection.isDirectional()) cancelFocusChange() }
}.focusGroup()

private fun FocusDirection.isDirectional(): Boolean =
    this == FocusDirection.Left || this == FocusDirection.Right || this == FocusDirection.Up || this == FocusDirection.Down
