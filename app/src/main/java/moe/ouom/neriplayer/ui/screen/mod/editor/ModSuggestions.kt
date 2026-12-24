package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.script.SuggestionKind

/** 一眼看出补全出来的是函数、对象的一项还是一段代码 */
@Composable
internal fun SuggestionMark(kind: SuggestionKind) {
    val colors = MaterialTheme.colorScheme
    val (mark, tint) = when (kind) {
        SuggestionKind.Call -> "ƒ" to colors.primary
        SuggestionKind.Value -> "v" to colors.primary
        SuggestionKind.Key -> ":" to colors.tertiary
        SuggestionKind.Word -> "\"" to colors.tertiary
        SuggestionKind.Local -> "x" to colors.onSurfaceVariant
        SuggestionKind.Keyword -> "k" to colors.onSurfaceVariant
        SuggestionKind.Snippet -> "≡" to colors.secondary
        SuggestionKind.Import -> "↳" to colors.primary
    }
    Box(Modifier.size(20.dp).background(tint.copy(alpha = 0.14f), RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
        Text(mark, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = tint)
    }
}

/** 跟着光标的补全列表。下面放不下就放到上面，右边放不下就往左挪 */
@Composable
internal fun ModSuggestionPopup(page: ModEditorPageState) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val suggestions = page.viewModel.code.suggestions
    val caret = remember(suggestions) { if (suggestions.isEmpty()) null else page.view?.caretBox() } ?: return@BoxWithConstraints
    val density = LocalDensity.current
    val width = minOf(POPUP_WIDTH, maxWidth)
    val height = ROW * minOf(suggestions.size, VISIBLE_ROWS) + ABOUT
    val offset = with(density) {
        popupOffset(caret.left, caret.top, caret.bottom, constraints.maxWidth, constraints.maxHeight, width.roundToPx(), height.roundToPx())
    }
    Surface(
        Modifier.offset { offset }.width(width), RoundedCornerShape(12.dp), MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp
    ) { SuggestionList(suggestions, page.chosen.coerceIn(suggestions.indices), page::accept) }
}

internal fun popupOffset(x: Int, top: Int, bottom: Int, areaWidth: Int, areaHeight: Int, width: Int, height: Int): IntOffset {
    val below = bottom + height <= areaHeight
    val y = if (below || top < height) bottom.coerceAtMost((areaHeight - height).coerceAtLeast(0)) else top - height
    return IntOffset(x.coerceAtMost(areaWidth - width).coerceAtLeast(0), y)
}

@Composable
private fun SuggestionList(suggestions: List<ScriptSuggestion>, chosen: Int, onAccept: (ScriptSuggestion) -> Unit) = Column {
    val list = rememberLazyListState()
    LaunchedEffect(suggestions, chosen) {
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.none { it.index == chosen && it.offset >= 0 } || chosen == visible.lastOrNull()?.index) {
            list.scrollToItem((chosen - VISIBLE_ROWS / 2).coerceAtLeast(0))
        }
    }
    LazyColumn(Modifier.heightIn(max = ROW * VISIBLE_ROWS), list) {
        itemsIndexed(suggestions) { index, suggestion -> SuggestionRow(suggestion, index == chosen) { onAccept(suggestion) } }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val shown = suggestions[chosen]
    Text(
        listOfNotNull(shown.about.ifEmpty { shown.detail }.ifEmpty { shown.label }, shown.needs?.let { "@permission $it" }).joinToString("  ·  "),
        Modifier.fillMaxWidth().height(ABOUT).padding(horizontal = 12.dp, vertical = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SuggestionRow(suggestion: ScriptSuggestion, chosen: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(ROW).background(if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
) {
    SuggestionMark(suggestion.kind)
    Text(suggestion.label, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, maxLines = 1)
    Text(
        suggestion.detail, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

private const val VISIBLE_ROWS = 6
private val ROW = 36.dp
private val ABOUT = 32.dp
private val POPUP_WIDTH = 400.dp
