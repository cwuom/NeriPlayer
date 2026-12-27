package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.semantics

/**
 * 可以选中复制的文字
 *
 * [SelectionContainer] 能停住焦点，但从 Compose 1.13 起停在上面时不说自己被选中、不把自己滚进屏幕，
 * 滚远了还会被列表收走，遥控器和键盘走到这里就看不见停在哪了，这三件事在这里补上。
 *
 * 单独占一层：[modifier] 里可能也有能停的位置，放在同一层会盖掉这里说的“被选中”
 */
@Composable
internal fun SelectableText(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var stopped by remember { mutableStateOf(false) }
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(stopped) { if (stopped) place.bringIntoView() }
    KeepInList(stopped)
    Box(modifier, propagateMinConstraints = true) {
        SelectionContainer(
            Modifier.bringIntoViewRequester(place).onFocusChanged { stopped = it.isFocused }.semantics { focused = stopped }, content
        )
    }
}

@Composable
private fun KeepInList(keep: Boolean) {
    val item = LocalPinnableContainer.current
    DisposableEffect(item, keep) {
        val pin = if (keep) item?.pin() else null
        onDispose { pin?.release() }
    }
}
