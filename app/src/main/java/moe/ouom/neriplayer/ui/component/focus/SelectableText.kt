package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.semantics

/**
 * 可以选中复制的文字
 *
 * [SelectionContainer] 能停住焦点，但从 Compose 1.13 起停在上面时不说自己被选中，也不把自己滚进屏幕，
 * 遥控器和键盘走到这里就看不见停在哪了，这两件事在这里补上
 */
@Composable
internal fun SelectableText(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var stopped by remember { mutableStateOf(false) }
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(stopped) { if (stopped) place.bringIntoView() }
    SelectionContainer(
        modifier.bringIntoViewRequester(place).onFocusChanged { stopped = it.isFocused }.semantics { focused = stopped }, content
    )
}
