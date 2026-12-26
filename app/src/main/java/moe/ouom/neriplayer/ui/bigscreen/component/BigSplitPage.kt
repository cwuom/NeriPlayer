package moe.ouom.neriplayer.ui.bigscreen.component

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
internal class BigPane(val key: String, val label: String, val icon: ImageVector)

private val PaneListWidth = 208.dp

/** 比这更窄时分类放到上面一排，内容才摆得开 */
internal val BigSplitMinWidth = 700.dp

/**
 * 左边分类、右边内容
 *
 * 分类停上去就切换，按右键进内容，不用先按确定。窄屏幕上分类换成上面一排
 */
@Composable
internal fun BigSplitPage(
    panes: List<BigPane>,
    selected: String,
    onSelect: (String) -> Unit,
    content: @Composable (start: Dp) -> Unit
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val pane = rememberMoved(content)
    val current = remember { FocusRequester() }
    if (maxWidth >= BigSplitMinWidth) {
        // 从导航栏往下走先到分类，不会因为右边离得近就跳进内容里
        val categoriesFirst = Modifier.focusProperties {
            onEnter = { if (requestedFocusDirection == FocusDirection.Down) current.requestFocus() }
        }
        Row(Modifier.fillMaxSize().then(categoriesFirst).focusGroup()) {
            BigPaneList(panes, selected, current, onSelect)
            Box(Modifier.weight(1f).fillMaxHeight().firstItemFirst()) { pane(20.dp) }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            BigPaneRow(panes, selected, current, onSelect)
            Box(Modifier.weight(1f).fillMaxWidth()) { pane(BigMetrics.edge) }
        }
    }
}

/** 宽窄两种排法里是同一块内容。换排法时整块搬过去，滚到哪、填了什么都还在 */
@Composable
internal fun <T> rememberMoved(content: @Composable (T) -> Unit): @Composable (T) -> Unit {
    val shown by rememberUpdatedState(content)
    return remember { movableContentOf { value: T -> shown(value) } }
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
private fun BigPaneList(panes: List<BigPane>, selected: String, current: FocusRequester, onSelect: (String) -> Unit) = LazyColumn(
    state = rememberPaneState(panes, selected),
    modifier = Modifier.width(PaneListWidth + BigMetrics.edge).fillMaxHeight().bigTabRow(current),
    contentPadding = PaddingValues(start = BigMetrics.edge - 14.dp, end = 14.dp, top = BigMetrics.top, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp)
) {
    items(panes, key = { it.key }) { pane ->
        val on = pane.key == selected
        BigSurface(
            onClick = { onSelect(pane.key) },
            shape = BigMetrics.rowShape,
            modifier = (if (on) Modifier.focusRequester(current) else Modifier).fillMaxWidth().semantics { this.selected = on },
            focusKey = "pane/${pane.key}",
            colors = if (on) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet(),
            focusedScale = 1.03f,
            role = Role.Tab,
            contentAlignment = Alignment.CenterStart
        ) { focused ->
            BigSelectOnFocus(focused, on) { onSelect(pane.key) }
            Row(
                Modifier.heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    pane.icon, contentDescription = null, modifier = Modifier.size(24.dp),
                    tint = if (on && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current
                )
                BigLine(pane.label, BigText.title, scrolling = focused, alpha = if (on || focused) 1f else 0.8f)
            }
        }
    }
}

@Composable
private fun BigPaneRow(panes: List<BigPane>, selected: String, current: FocusRequester, onSelect: (String) -> Unit) = LazyRow(
    state = rememberPaneState(panes, selected),
    modifier = Modifier.fillMaxWidth().bigTabRow(current),
    contentPadding = PaddingValues(start = BigMetrics.edge - 8.dp, end = BigMetrics.edge, top = 4.dp, bottom = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp)
) {
    items(panes, key = { it.key }) { pane ->
        BigTab(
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
private fun rememberPaneState(panes: List<BigPane>, selected: String): LazyListState {
    val state = rememberLazyListState()
    LaunchedEffect(selected) {
        val index = panes.indexOfFirst { it.key == selected }
        if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
    }
    return state
}
