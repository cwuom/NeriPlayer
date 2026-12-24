package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.PressGestureScope
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.outlined.KeyboardTab
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits
import moe.ouom.neriplayer.mod.authoring.script.ScriptHint

/** 键盘上方的一排键：移动光标、选中和缩进，然后是手机键盘上要切换两三次才能找到的符号 */
@Composable
internal fun ModSymbolBar(page: ModEditorPageState, showUndo: Boolean) = Row(
    Modifier.fillMaxWidth().height(EDITOR_ROW_HEIGHT).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically
) {
    // 横屏打字时顶栏收起来了，撤销放到这里
    if (showUndo) ModTypingKey("", stringResource(CoreCommonR.string.mod_editor_undo), Icons.AutoMirrored.Outlined.Undo) { page.view?.undo() }
    ModTypingKey("", stringResource(CoreCommonR.string.mod_key_indent), Icons.AutoMirrored.Outlined.KeyboardTab) { page.edit(ScriptEdits::tab) }
    ModTypingKey("←", stringResource(CoreCommonR.string.mod_key_left)) { page.view?.moveCaret(-1) }
    ModTypingKey("↑", stringResource(CoreCommonR.string.mod_key_up)) { page.view?.moveLine(down = false) }
    ModTypingKey("↓", stringResource(CoreCommonR.string.mod_key_down)) { page.view?.moveLine(down = true) }
    ModTypingKey("→", stringResource(CoreCommonR.string.mod_key_right)) { page.view?.moveCaret(1) }
    ModTypingKey(stringResource(CoreCommonR.string.mod_key_select), stringResource(CoreCommonR.string.mod_key_select_about)) { page.view?.widenSelection() }
    SYMBOLS.forEach { symbol -> ModTypingKey(symbol, symbol) { page.view?.insert(symbol) } }
    ModTypingKey("", stringResource(CoreCommonR.string.mod_key_outdent), Icons.AutoMirrored.Outlined.FormatIndentDecrease) { page.edit(ScriptEdits::outdent) }
}

/** 按住会连续触发，和实体键盘一样。手指滑动是在滚动这一排，不算按下。等宽字体里的制表符太小，用 [icon] 代替 */
@Composable
private fun ModTypingKey(label: String, description: String, icon: ImageVector? = null, onPress: () -> Unit) {
    val action by rememberUpdatedState(onPress)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.height(36.dp).widthIn(min = 38.dp).clip(RoundedCornerShape(10.dp))
            .background(if (pressed) colors.primary.copy(alpha = 0.22f) else colors.onSurface.copy(alpha = 0.07f))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    pressAndHold(scope) { action() }
                    pressed = false
                })
            }
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    action()
                    true
                }
            }
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp))
        else Text(label, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

private suspend fun PressGestureScope.pressAndHold(scope: CoroutineScope, action: () -> Unit) {
    val released = withTimeoutOrNull(HOLD_MILLIS) { tryAwaitRelease() }
    if (released == true) action()
    if (released != null) return
    val repeating = scope.launch {
        while (true) {
            action()
            delay(REPEAT_MILLIS)
        }
    }
    try {
        tryAwaitRelease()
    } finally {
        repeating.cancel()
    }
}

/** 正在写的接口有哪些参数，现在写到第几个 */
@Composable
internal fun RowScope.ModHintSummary(hint: ScriptHint, chinese: Boolean) = Column(Modifier.weight(1f)) {
    val colors = MaterialTheme.colorScheme
    val signature = remember(hint, colors) {
        buildAnnotatedString {
            append(hint.signature)
            hint.current?.let { addStyle(SpanStyle(colors.primary, fontWeight = FontWeight.Bold), it.first, it.last + 1) }
        }
    }
    Text(signature, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    Text(
        hint.entry.about(chinese), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
        color = colors.onSurfaceVariant
    )
}

private const val HOLD_MILLIS = 350L
private const val REPEAT_MILLIS = 45L
internal val EDITOR_ROW_HEIGHT = 46.dp
private val SYMBOLS = "{ } ( ) [ ] = => ; : , . ' \" ` / * + - ! & | ? < > $ _ @ #".split(' ')
