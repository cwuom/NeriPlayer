package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ScriptChange
import moe.ouom.neriplayer.mod.authoring.ScriptSearch
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 查找和替换 */
@Stable
internal class ModFindState {
    var open by mutableStateOf(false)
        private set
    var replacing by mutableStateOf(false)
        private set
    var query by mutableStateOf(TextFieldValue())
    var replacement by mutableStateOf(TextFieldValue())
    var matches by mutableStateOf(IntArray(0))
        private set
    var current by mutableIntStateOf(-1)
        private set

    /** 正在输入关键词 */
    var focused by mutableStateOf(false)

    /** 每次要求打开都加一，已经打开时也重新选中输入框 */
    var requests by mutableIntStateOf(0)
        private set
    val search: ScriptSearch get() = ScriptSearch(query.text)

    fun show(replacing: Boolean, query: String? = null) {
        if (query != null) this.query = TextFieldValue(query, TextRange(query.length))
        else this.query = this.query.copy(selection = TextRange(0, this.query.text.length))
        this.replacing = replacing
        open = true
        requests++
    }

    fun close() {
        open = false
        focused = false
        matches = IntArray(0)
        current = -1
    }

    fun toggleReplacing() {
        replacing = !replacing
    }

    /** 新的结果。停在光标后面的第一处，已经在看某一处时不跳走 */
    fun update(found: IntArray, caret: Int) {
        matches = found
        current = if (found.isEmpty()) -1 else found.indexOfFirst { it >= caret }.coerceAtLeast(0)
    }

    fun step(by: Int) {
        if (matches.isNotEmpty()) current = Math.floorMod(current + by, matches.size)
    }
}

/** 查找条。结果在后台找，代码改了或换了关键词都会重新找 */
@Composable
internal fun ModFindBar(page: ModEditorPageState) {
    val find = page.find
    if (!find.open) return
    val revision = page.viewModel.code.glance?.revision
    LaunchedEffect(find.query.text, revision) {
        val editor = page.view ?: return@LaunchedEffect
        val search = find.search
        search.line?.let(editor::showLine)
        val text = editor.source
        find.update(withContext(Dispatchers.Default) { search.find(text) }, editor.position.caret)
    }
    LaunchedEffect(find.matches, find.current) { page.view?.showMatches(find.matches, find.query.text.length, find.current) }
    Column(
        Modifier.fillMaxWidth().onFocusChanged { find.focused = it.hasFocus }.background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FindField(find.query, { find.query = it }, CoreCommonR.string.mod_find_hint, find.requests) { find.step(1) }
            FindCount(find)
            FindIcon(Icons.Outlined.ExpandLess, CoreCommonR.string.mod_find_previous) { find.step(-1) }
            FindIcon(Icons.Outlined.ExpandMore, CoreCommonR.string.mod_find_next) { find.step(1) }
            FindIcon(Icons.Outlined.FindReplace, CoreCommonR.string.mod_find_replace, find::toggleReplacing)
            FindIcon(Icons.Outlined.Close, CoreCommonR.string.action_close, page::closeFind)
        }
        if (find.replacing) ReplaceRow(page)
    }
}

@Composable
private fun ReplaceRow(page: ModEditorPageState) = Row(verticalAlignment = Alignment.CenterVertically) {
    val find = page.find
    val enabled = find.matches.isNotEmpty()
    FindField(find.replacement, { find.replacement = it }, CoreCommonR.string.mod_find_replacement) { page.replaceCurrent() }
    MiuixSettingsTextButton(page::replaceCurrent, enabled = enabled) { Text(stringResource(CoreCommonR.string.mod_find_replace_one)) }
    MiuixSettingsTextButton(page::replaceEverything, enabled = enabled) { Text(stringResource(CoreCommonR.string.mod_find_replace_all)) }
}

internal fun ModEditorPageState.replaceCurrent() {
    val at = find.matches.getOrNull(find.current) ?: return
    val replacement = find.replacement.text
    edit { _, _, _ -> ScriptChange(at, at + find.query.text.length, replacement, at + replacement.length) }
}

internal fun ModEditorPageState.replaceEverything() = edit { text, _, _ -> find.search.replaceAll(text.toString(), find.replacement.text) }

@Composable
private fun FindCount(find: ModFindState) {
    if (find.query.text.isEmpty() || find.search.line != null) return
    Text(
        if (find.matches.isEmpty()) "0" else "${find.current + 1}/${find.matches.size}",
        Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FindIcon(icon: ImageVector, description: Int, onClick: () -> Unit) =
    HapticIconButton(onClick, Modifier.size(36.dp)) { Icon(icon, stringResource(description), Modifier.size(20.dp)) }

@Composable
private fun RowScope.FindField(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, hint: Int, focusRequest: Int = 0, onDone: () -> Unit
) {
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(focusRequest) { if (focusRequest > 0) focus.requestFocus() }
    BasicTextField(
        value, onChange, Modifier.weight(1f).height(38.dp).focusRequester(focus), singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface, fontFamily = FontFamily.Monospace),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions { onDone() },
        decorationBox = { content ->
            Box(
                Modifier.background(colors.onSurface.copy(alpha = 0.07f), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.text.isEmpty()) Text(
                    stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1
                )
                content()
            }
        }
    )
}
