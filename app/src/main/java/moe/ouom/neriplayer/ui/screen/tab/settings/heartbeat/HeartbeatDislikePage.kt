package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.ui.component.common.NeriSearchField
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardFallbackColor

/**
 * 管理页的内容，直接铺进设置详情页的 LazyColumn。
 *
 * 每一行都是独立的 lazy item：名单上限一千多条，塞进单个 item 里会一次性组合全部行，
 * 嵌一个限高的 LazyColumn 又会出现套娃滚动。分组卡片的圆角由行自己按位置画。
 */
internal fun LazyListScope.heartbeatDislikePageItems(state: HeartbeatDislikePageState) {
    item(key = "dislike:overview") {
        val ui = state.ui
        MiuixSettingsSectionCard(Modifier.animateItem()) {
            Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                DislikeOverviewCard(
                    overview = ui.overview,
                    controls = ui.controls,
                    defaultTemplate = ui.defaultTemplate,
                    onKindChange = state.viewModel::setKindFilter,
                    onStatusToggle = state.viewModel::toggleStatusFilter,
                    onEditDefault = { state.editingDefault = true },
                )
            }
        }
    }
    item(key = "dislike:toolbar") {
        DislikeToolbar(state, state.ui, Modifier.animateItem())
    }
    dislikeListRows(state)
    item(key = "dislike:footer") {
        Text(
            text = stringResource(R.string.heartbeat_dislike_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 96.dp),
        )
    }
}

/**
 * 行在 LazyListScope 里逐条展开。这里读的是快照状态 [HeartbeatDislikePageState.ui]：
 * LazyColumn 会跟踪构建块里的快照读取，条目变化时自动重建 item 列表；
 * 直接读 StateFlow.value 则不会被跟踪，列表会停在旧数据上。
 */
private fun LazyListScope.dislikeListRows(state: HeartbeatDislikePageState) {
    val ui = state.ui
    if (ui.items.isEmpty()) {
        item(key = "dislike:empty") {
            DislikeEmptyState(ui, Modifier.animateItem())
        }
        return
    }
    val count = ui.items.size
    itemsIndexed(ui.items, key = { _, item -> "dislike:${item.entry.kind}:${item.entry.key}" }) { index, item ->
        val ref = item.entry.ref
        DislikeListRow(
            item = item,
            nowMs = ui.nowMs,
            position = dislikeRowPosition(index, count),
            selectionMode = state.selectionMode,
            selected = ref in ui.selection,
            onClick = {
                if (state.selectionMode) state.viewModel.toggleSelection(ref) else state.detail = item
            },
            onLongClick = {
                state.selectionMode = true
                state.viewModel.toggleSelection(ref)
            },
            modifier = Modifier.animateItem(),
        )
    }
}

@Composable
private fun DislikeToolbar(state: HeartbeatDislikePageState, ui: HeartbeatDislikeUiState, modifier: Modifier) {
    AnimatedContent(
        targetState = state.selectionMode,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        modifier = modifier.padding(top = 16.dp, bottom = 10.dp),
        label = "dislike_toolbar",
    ) { selecting ->
        if (selecting) {
            SelectionToolbar(
                selectedCount = ui.selection.size,
                allSelected = ui.allVisibleSelected,
                onToggleAll = state.viewModel::toggleSelectAll,
                onDone = state::exitSelection,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NeriSearchField(
                    query = ui.controls.query,
                    onQueryChange = state.viewModel::setQuery,
                    placeholder = stringResource(R.string.heartbeat_dislike_search_hint),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(4.dp))
                SortButton(ui.controls.sort, state.viewModel::setSort)
                IconButton(onClick = { state.selectionMode = true }, enabled = ui.items.isNotEmpty()) {
                    Icon(Icons.Rounded.Checklist, contentDescription = stringResource(R.string.heartbeat_dislike_select))
                }
            }
        }
    }
}

@Composable
private fun SortButton(current: DislikeSortOrder, onSelect: (DislikeSortOrder) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.heartbeat_dislike_sort))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DislikeSortOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = order.label(),
                            fontWeight = if (order == current) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (order == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        onSelect(order)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectionToolbar(selectedCount: Int, allSelected: Boolean, onToggleAll: () -> Unit, onDone: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onDone) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.heartbeat_dislike_exit_selection))
        }
        Text(
            text = pluralStringResource(R.plurals.heartbeat_dislike_selected_count, selectedCount, selectedCount),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onToggleAll) {
            Text(stringResource(if (allSelected) R.string.heartbeat_dislike_deselect_all else R.string.heartbeat_dislike_select_all))
        }
    }
}

@Composable
private fun DislikeEmptyState(ui: HeartbeatDislikeUiState, modifier: Modifier) {
    val filtered = ui.overview.total > 0
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(dislikeGroupCorner()))
            .background(settingsCardFallbackColor)
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StatusGlyph(
            icon = if (filtered) Icons.Rounded.Search else Icons.Rounded.ThumbDown,
            colors = dislikeAccentColors(),
            size = 64.dp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = when {
                !filtered -> stringResource(R.string.heartbeat_dislike_empty_title)
                ui.controls.query.isNotBlank() -> stringResource(R.string.heartbeat_dislike_empty_query, ui.controls.query)
                else -> stringResource(R.string.heartbeat_dislike_empty_filtered)
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        if (!filtered) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.heartbeat_dislike_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DislikeSortOrder.label(): String = stringResource(
    when (this) {
        DislikeSortOrder.RECENT -> R.string.heartbeat_dislike_sort_recent
        DislikeSortOrder.OLDEST -> R.string.heartbeat_dislike_sort_oldest
        DislikeSortOrder.NAME_ASC -> R.string.heartbeat_dislike_sort_name_asc
        DislikeSortOrder.NAME_DESC -> R.string.heartbeat_dislike_sort_name_desc
    },
)
