package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

/**
 * 正在输入的一行
 *
 * 出现时自己弹出键盘。按键盘上的完成、按上下键或确定键、收起键盘、点到别处、被播放页盖住，都算输完，
 * 交给 [onDone] 之后由调用方换回普通按钮，方向键就不会困在输入框里
 */
@Composable
internal fun BigTextInput(
    text: String,
    onDone: (String) -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = BigMetrics.rowShape,
    height: Dp = 52.dp,
    icon: ImageVector? = null,
    type: KeyboardType = KeyboardType.Text,
    action: ImeAction = ImeAction.Done,
    onChange: (String) -> Unit = {}
) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    val scheme = MaterialTheme.colorScheme
    var value by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val done by rememberUpdatedState(onDone)
    // 收起键盘、失去焦点和按键可能接连发生，只算一次
    val finish = remember(view) {
        FinishOnce {
            view.dismissKeyboard()
            done(value.text)
        }
    }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (requester.requestWhenLaidOut()) keyboard?.show() }
    LocalBigKeyboard.current.TrackField(finish::run)
    // 车机打开歌词时整页直接换掉，没有机会先输完
    DisposableEffect(view) { onDispose { view.dismissKeyboard() } }
    BigKeyboardClosedEffect(finish::run)
    BackHandler(enabled = !LocalBigLeaving.current) { finish.run() }
    BasicTextField(
        value = value,
        onValueChange = {
            value = it
            onChange(it.text)
        },
        singleLine = true,
        textStyle = BigText.title.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = action, autoCorrectEnabled = if (type == KeyboardType.Text) null else false),
        keyboardActions = KeyboardActions(onAny = { finish.run() }),
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .focusRequester(requester)
            .onFocusChanged {
                if (focused && !it.isFocused) finish.run()
                focused = it.isFocused
            }
            .onPreviewKeyEvent { event ->
                if (!event.key.endsBigInput()) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) finish.run()
                true
            },
        decorationBox = { input ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.surfaceContainerHighest, shape)
                    .border(2.5.dp, scheme.onSurface, shape)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (icon != null) Icon(icon, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.padding(end = 12.dp).size(24.dp))
                Box(Modifier.weight(1f)) { input() }
            }
        }
    )
}

private class FinishOnce(private val action: () -> Unit) {
    private var finished = false

    fun run() {
        if (finished) return
        finished = true
        action()
    }
}

/**
 * 键盘出现过又收起来，说明用户不输了；接着实体键盘的设备一直不出现，不会触发
 *
 * 电视键盘多半浮在屏幕上，不报自己有多高，所以看它在不在，而不是看它占了多少
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BigKeyboardClosedEffect(onClosed: () -> Unit) {
    val visible by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(Unit) {
        snapshotFlow { visible }.dropWhile { !it }.first { !it }
        onClosed()
    }
}

/** 输入法已经收起时，这几个键表示填完了 */
internal fun Key.endsBigInput(): Boolean =
    this == Key.DirectionUp || this == Key.DirectionDown || this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter
