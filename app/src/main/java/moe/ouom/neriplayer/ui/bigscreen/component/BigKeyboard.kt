package moe.ouom.neriplayer.ui.bigscreen.component

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.round
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.util.ResizeWindowForImeEffect

/** 键盘收起后系统还会陆续放回底栏，等它稳定下来 */
private const val KeyboardSettleMillis = 900L

@Stable
internal class BigKeyboardState {
    private var fields by mutableIntStateOf(0)
    private var finishField: (() -> Unit)? = null

    /** 整个界面能画到的最下面，按窗口坐标算 */
    var screenBottom by mutableIntStateOf(Int.MAX_VALUE)

    /** 从点开输入框那一刻算起，比键盘真的弹出来要早 */
    val editing: Boolean get() = fields > 0

    /** [finish] 结束这一项的输入，[finishInput] 会用到 */
    @Composable
    fun TrackField(finish: () -> Unit) = DisposableEffect(this, finish) {
        fields++
        finishField = finish
        onDispose {
            fields--
            if (finishField === finish) finishField = null
        }
    }

    /** 播放页或面板盖上来时先结束输入，键盘不会跟到上面那一层 */
    fun finishInput() {
        finishField?.invoke()
    }
}

/**
 * 直接告诉系统收起键盘，已经看不见键盘时也要说一声
 *
 * Compose 结束输入时只告诉窗口，再由输入法转告系统，窗口以为早就收好时连这一步也没有。
 * 安卓 11 上系统还记着要显示，Compose 接着重新连接输入法，键盘就又弹出来，而这时焦点已经不在输入框上
 */
internal fun View.dismissKeyboard() {
    context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
}

internal val LocalBigKeyboard = staticCompositionLocalOf { BigKeyboardState() }

/**
 * 电视和车机界面的键盘处理，放在最外面
 *
 * 键盘弹出时窗口不缩放也不平移。屏幕矮的车机和盒子上，输入法默认会铺满全屏把界面整个盖掉，这里要求它只占下半边
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BigKeyboardHost(content: @Composable () -> Unit) {
    ResizeWindowForImeEffect(enabled = true)
    val state = remember { BigKeyboardState() }
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(PlatformTextInputMethodRequest { attributes ->
                request.createInputConnection(attributes).also {
                    attributes.imeOptions = attributes.imeOptions or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                }
            })
        }
    }
    CompositionLocalProvider(LocalBigKeyboard provides state) { InterceptPlatformTextInput(interceptor, content) }
}

/** 只让出被键盘盖住的那一段；自己离屏幕底边还有多远也算在内 */
@Composable
internal fun Modifier.bigKeyboardPadding(): Modifier {
    val state = LocalBigKeyboard.current
    val window = LocalView.current.rootView
    val ime = WindowInsets.ime
    var bottom by remember { mutableIntStateOf(0) }
    return this then Modifier
        .onPlaced { bottom = it.bottomInWindow() }
        .layout { measurable, constraints ->
            val covered = keyboardOverlap(bottom, state.screenBottom, window.height, ime.getBottom(this))
            val content = measurable.measure(constraints.offset(vertical = -covered))
            layout(content.width, constraints.constrainHeight(content.height + covered)) { content.place(IntOffset.Zero) }
        }
}

/** 有的系统直接把窗口内容缩短来让键盘，有的只报键盘多高，两种都要认 */
internal fun keyboardOverlap(bottom: Int, screenBottom: Int, windowHeight: Int, keyboardHeight: Int): Int =
    if (keyboardHeight <= 0 && screenBottom >= bottom) 0
    else (bottom - minOf(screenBottom, windowHeight - keyboardHeight)).coerceIn(0, bottom.coerceAtLeast(0))

private fun LayoutCoordinates.bottomInWindow(): Int = (positionInWindow().y + size.height).roundToInt()

/** 开始输入前界面在窗口里的位置 */
private class SteadyFrame {
    var origin = IntOffset.Zero
    var size: IntSize? = null
}

/**
 * 输入期间把界面钉在原来的位置和大小上
 *
 * 不少车机弹键盘时会收起底栏，窗口留白跟着变好几次，不管它的话整个界面会来回跳
 */
@Composable
internal fun BigSteadyFrame(modifier: Modifier, content: @Composable (IntSize) -> Unit) {
    val state = LocalBigKeyboard.current
    val frame = remember { SteadyFrame() }
    val steady = rememberSteady(state)
    BoxWithConstraints(modifier.onGloballyPositioned { state.screenBottom = it.bottomInWindow() }) {
        val now = IntSize(constraints.maxWidth, constraints.maxHeight)
        // 宽度变了说明是转屏或分屏，不是键盘引起的
        val held = frame.size?.takeIf { steady && it.width == now.width }
        val size = held ?: now
        Box(
            Modifier.layout { measurable, _ ->
                val body = measurable.measure(Constraints.fixed(size.width, size.height))
                layout(now.width, now.height) { placeSteady(body, frame, held != null) }
            }
        ) { content(size) }
    }
}

private fun Placeable.PlacementScope.placeSteady(body: Placeable, frame: SteadyFrame, held: Boolean) {
    val origin = coordinates?.positionInWindow()?.round() ?: return body.place(IntOffset.Zero)
    if (!held) {
        frame.origin = origin
        frame.size = IntSize(body.width, body.height)
    }
    body.place(frame.origin - origin)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun rememberSteady(state: BigKeyboardState): Boolean {
    val typing = state.editing || WindowInsets.isImeVisible
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(typing) {
        if (typing) {
            settling = true
        } else {
            delay(KeyboardSettleMillis)
            settling = false
        }
    }
    return typing || settling
}
