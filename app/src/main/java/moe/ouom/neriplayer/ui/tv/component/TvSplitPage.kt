package moe.ouom.neriplayer.ui.tv.component

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
internal class TvPane(val key: String, val label: String, val icon: ImageVector)

private val PaneListWidth = 208.dp

/** 比这更窄时分类放到上面一排，内容才摆得开 */
internal val TvSplitMinWidth = 700.dp

/**
 * 左边分类、右边内容
 *
 * 分类停上去就切换，按右键进内容，不用先按确定。窄屏幕上分类换成上面一排
 */
@Composable
internal fun TvSplitPage(
    panes: List<TvPane>,
    selected: String,
    onSelect: (String) -> Unit,
    content: @Composable (start: Dp) -> Unit
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val current = remember { FocusRequester() }
    if (maxWidth >= TvSplitMinWidth) {
        // 从导航栏往下走先到分类，不会因为右边离得近就跳进内容里
        val categoriesFirst = Modifier.focusProperties {
            onEnter = { if (requestedFocusDirection == FocusDirection.Down) current.requestFocus() }
        }
        Row(Modifier.fillMaxSize().then(categoriesFirst).focusGroup()) {
            TvPaneList(panes, selected, current, onSelect)
            Box(Modifier.weight(1f).fillMaxHeight().firstItemFirst()) { content(20.dp) }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            TvPaneRow(panes, selected, current, onSelect)
            Box(Modifier.weight(1f).fillMaxWidth()) { content(TvMetrics.edge) }
        }
    }
}

/** 从左边按右键进来时，停在上次那一项；第一次进来停在最上面，而不是离得最近的那一行 */
@Composable
private fun Modifier.firstItemFirst(): Modifier {
    val pane = remember { FocusRequester() }
    return focusRequester(pane).focusProperties {
        onEnter = {
            if (requestedFocusDirection == FocusDirection.Right && !pane.restoreFocusedChild()) pane.requestFocus(FocusDirection.Right)
        }
        onExit = { pane.saveFocusedChild() }
    }.focusGroup()
}

@Composable
private fun TvPaneList(panes: List<TvPane>, selected: String, current: FocusRequester, onSelect: (String) -> Unit) = LazyColumn(
    state = rememberPaneState(panes, selected),
    modifier = Modifier.width(PaneListWidth + TvMetrics.edge).fillMaxHeight().tvTabRow(current),
    contentPadding = PaddingValues(start = TvMetrics.edge - 14.dp, end = 14.dp, top = TvMetrics.top, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp)
) {
    items(panes, key = { it.key }) { pane ->
        val on = pane.key == selected
        TvSurface(
            onClick = { onSelect(pane.key) },
            shape = TvMetrics.rowShape,
            modifier = (if (on) Modifier.focusRequester(current) else Modifier).fillMaxWidth().semantics { this.selected = on },
            focusKey = "pane/${pane.key}",
            colors = if (on) TvSurfaceDefaults.selected() else TvSurfaceDefaults.quiet(),
            focusedScale = 1.03f,
            role = Role.Tab,
            contentAlignment = Alignment.CenterStart
        ) { focused ->
            TvSelectOnFocus(focused, on) { onSelect(pane.key) }
            Row(
                Modifier.heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    pane.icon, contentDescription = null, modifier = Modifier.size(24.dp),
                    tint = if (on && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current
                )
                TvLine(pane.label, TvText.title, scrolling = focused, alpha = if (on || focused) 1f else 0.8f)
            }
        }
    }
}

@Composable
private fun TvPaneRow(panes: List<TvPane>, selected: String, current: FocusRequester, onSelect: (String) -> Unit) = LazyRow(
    state = rememberPaneState(panes, selected),
    modifier = Modifier.fillMaxWidth().tvTabRow(current),
    contentPadding = PaddingValues(start = TvMetrics.edge - 8.dp, end = TvMetrics.edge, top = 4.dp, bottom = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp)
) {
    items(panes, key = { it.key }) { pane ->
        TvTab(
            text = pane.label,
            selected = pane.key == selected,
            onSelect = { onSelect(pane.key) },
            modifier = if (pane.key == selected) Modifier.focusRequester(current) else Modifier,
            focusKey = "pane/${pane.key}"
        )
    }
}

/** 选中的分类要一直排得出来，不然焦点找不到它，会停到别的分类上把选中项换掉 */
@Composable
private fun rememberPaneState(panes: List<TvPane>, selected: String): LazyListState {
    val state = rememberLazyListState()
    LaunchedEffect(selected) {
        val index = panes.indexOfFirst { it.key == selected }
        if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
    }
    return state
}
