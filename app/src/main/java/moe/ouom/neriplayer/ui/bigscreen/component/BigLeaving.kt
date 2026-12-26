package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

/** 这部分内容是不是已经关掉、只是还没滑出去。[BigBackHandler] 看它决定还接不接返回键 */
internal val LocalBigLeaving = compositionLocalOf { false }

/** 返回键要留给下面那一层，声音和播放键本来就不归界面管 */
private val HeldKeys = setOf(
    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.Menu
)

@Composable
internal fun BigLeavingContent(leaving: Boolean, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalBigLeaving provides (leaving || LocalBigLeaving.current), content = content)

/** 关掉以后只剩画面：确定键、手指和读屏都碰不到它，焦点也进不来，免得同一件事做两遍 */
@Composable
internal fun Modifier.inertWhile(leaving: Boolean): Modifier {
    val gone by rememberUpdatedState(leaving)
    return focusProperties { onEnter = { if (gone) cancelFocusChange() } }
        .focusGroup()
        .onPreviewKeyEvent { gone && it.key in HeldKeys }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).let { event -> if (gone) event.changes.forEach { it.consume() } }
            }
        }
        .then(if (leaving) Modifier.clearAndSetSemantics {} else Modifier)
}
