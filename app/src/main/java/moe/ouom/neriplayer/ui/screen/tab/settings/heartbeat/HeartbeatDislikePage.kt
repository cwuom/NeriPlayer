package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet

/**
 * 「不喜欢」名单管理页。
 *
 * 结构分三段：工具条（搜索 / 分类 / 排序 / 多选）、全局默认次数、名单列表。
 * 列表行复用 [HeartbeatDislikeRow]，与媒体库歌单页同一套视觉。
 *
 * 交互约定：
 * - 长按或点「多选」进入选择模式，选中后底部出现操作条，移出前二次确认；
 * - 没有「一键清空」按钮，清空必须走多选，避免误触把整份名单删掉；
 * - 失效条目只出现在「失效」分类，且失效满两天后由 ViewModel 自动清理。
 */
@Composable
internal fun HeartbeatDislikePage(
    viewModel: HeartbeatDislikeViewModel,
    modifier: Modifier = Modifier,
) {
    val items by viewModel.visibleItems.collectAsStateWithLifecycle()
    val defaultSuppress by viewModel.defaultSuppressCount.collectAsStateWithLifecycle()
    val currentFilter by viewModel.currentFilter.collectAsStateWithLifecycle()
    val currentSort by viewModel.currentSort.collectAsStateWithLifecycle()
    val selectedKeys by viewModel.selectedKeys.collectAsStateWithLifecycle()

    val query by viewModel.currentQuery.collectAsStateWithLifecycle()
    var selectionMode by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var detailItem by remember { mutableStateOf<DislikeListItem?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmDefaultChange by remember { mutableStateOf<Int?>(null) }
    var pendingAffected by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val nowMs = remember(items) { System.currentTimeMillis() }

    Column(modifier.fillMaxSize()) {
        DislikeToolbar(
            query = query,
            onQueryChange = viewModel::setQuery,
            filter = currentFilter,
            onOpenFilter = { showFilterSheet = true },
            onOpenSort = { showSortSheet = true },
            selectionMode = selectionMode,
            onToggleSelectionMode = {
                selectionMode = !selectionMode
                if (!selectionMode) viewModel.clearSelection()
            },
        )

        DefaultSuppressSection(
            count = defaultSuppress,
            onCountChange = { next ->
                // C3：countEntriesExceedingSuppress 改 suspend 读仓库全量条目，
                // 用协程作用域发起预检，结果回到主线程再决定是否弹确认。
                scope.launch {
                    val affected = viewModel.countEntriesExceedingSuppress(next)
                    if (affected > 0) {
                        pendingAffected = affected
                        confirmDefaultChange = next
                    } else {
                        viewModel.setDefaultSuppressCount(next)
                    }
                }
            },
        )

        if (selectedKeys.isNotEmpty()) {
            SelectionActionBar(
                count = selectedKeys.size,
                allSelected = items.isNotEmpty() && items.all { (it.entry.key to it.entry.kind) in selectedKeys },
                onToggleAll = viewModel::toggleSelectAll,
                onRemove = { confirmRemove = true },
            )
        }

        if (items.isEmpty()) {
            EmptyState(filter = currentFilter, query = query)
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
            ) {
                items(items, key = { it.entry.key + it.entry.kind.name }) { item ->
                    HeartbeatDislikeRow(
                        item = item,
                        durationText = null,
                        selectionMode = selectionMode,
                        selected = (item.entry.key to item.entry.kind) in selectedKeys,
                        nowMs = nowMs,
                        onClick = { detailItem = item },
                        onLongClick = {
                            selectionMode = true
                            viewModel.toggleSelection(item.entry.key, item.entry.kind)
                        },
                        onToggleSelection = {
                            viewModel.toggleSelection(item.entry.key, item.entry.kind)
                        },
                        onOpenDetail = { detailItem = item },
                    )
                }
            }
        }
    }

    if (showFilterSheet) {
        FilterSheet(
            current = currentFilter,
            onSelect = {
                viewModel.setFilter(it)
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false },
        )
    }
    if (showSortSheet) {
        SortSheet(
            current = currentSort,
            onSelect = {
                viewModel.setSort(it)
                showSortSheet = false
            },
            onDismiss = { showSortSheet = false },
        )
    }
    detailItem?.let { item ->
        HeartbeatDislikeDetailSheet(
            item = item,
            nowMs = nowMs,
            defaultSuppressCount = defaultSuppress,
            onEntryChange = viewModel::updatePolicy,
            onRemove = {
                viewModel.removeEntry(item.entry)
                detailItem = null
            },
            onDismiss = { detailItem = null },
        )
    }
    if (confirmRemove) {
        DensityScaledAlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.heartbeat_dislike_confirm_remove_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.heartbeat_dislike_confirm_remove_message,
                        selectedKeys.size
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeSelected()
                    confirmRemove = false
                    selectionMode = false
                }) { Text(stringResource(R.string.heartbeat_dislike_confirm_remove_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.heartbeat_dislike_cancel))
                }
            },
        )
    }
    confirmDefaultChange?.let { pending ->
        // C3：全量预检已在触发时异步算好，弹窗只展示结果，不再重复同步计算
        val affected = pendingAffected
        DensityScaledAlertDialog(
            onDismissRequest = { confirmDefaultChange = null },
            title = { Text(stringResource(R.string.heartbeat_dislike_confirm_default_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.heartbeat_dislike_confirm_default_message,
                        affected
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setDefaultSuppressCount(pending)
                    confirmDefaultChange = null
                }) { Text(stringResource(R.string.heartbeat_dislike_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDefaultChange = null }) {
                    Text(stringResource(R.string.heartbeat_dislike_cancel))
                }
            },
        )
    }
}

/** 顶部工具条：搜索框 + 分类 / 排序 / 多选三个入口。 */
@Composable
private fun DislikeToolbar(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: DislikeFilter,
    onOpenFilter: () -> Unit,
    onOpenSort: () -> Unit,
    selectionMode: Boolean,
    onToggleSelectionMode: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.heartbeat_dislike_search_hint)) },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null)
            },
            shape = RoundedCornerShape(12.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = onOpenFilter) {
                Text(filter.label())
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenSort) {
                Icon(
                    imageVector = Icons.Outlined.Sort,
                    contentDescription = stringResource(R.string.heartbeat_dislike_sort),
                )
            }
            IconButton(onClick = onToggleSelectionMode) {
                Icon(
                    imageVector = if (selectionMode) Icons.Outlined.Close else Icons.Outlined.Checklist,
                    contentDescription = stringResource(
                        if (selectionMode) R.string.heartbeat_dislike_selection_exit
                        else R.string.heartbeat_dislike_selection_enter
                    ),
                )
            }
        }
    }
}

/** 全局默认抑制次数：滑杆 + 说明，调整后新标记的条目继承该值。 */
@Composable
private fun DefaultSuppressSection(count: Int, onCountChange: (Int) -> Unit) {
    var local by remember(count) { mutableIntStateOf(count) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.heartbeat_dislike_default_title),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.heartbeat_dislike_default_value, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = stringResource(R.string.heartbeat_dislike_default_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        androidx.compose.material3.Slider(
            value = local.toFloat(),
            onValueChange = { local = it.toInt() },
            valueRange = MIN_SUPPRESS_COUNT.toFloat()..MAX_SUPPRESS_COUNT.toFloat(),
            steps = MAX_SUPPRESS_COUNT - MIN_SUPPRESS_COUNT - 1,
            onValueChangeFinished = { onCountChange(local) },
        )
    }
}

/** 多选操作条：全选与移出。 */
@Composable
private fun SelectionActionBar(
    count: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.heartbeat_dislike_selected_count, count),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onToggleAll) {
            Text(
                stringResource(
                    if (allSelected) R.string.heartbeat_dislike_deselect_all
                    else R.string.heartbeat_dislike_select_all
                )
            )
        }
        TextButton(onClick = onRemove) {
            Text(stringResource(R.string.heartbeat_dislike_remove_selected))
        }
    }
}

/** 空状态：区分「名单为空」与「搜索无结果」两种原因。 */
@Composable
private fun EmptyState(filter: DislikeFilter, query: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    query.isNotBlank() -> stringResource(
                        R.string.heartbeat_dislike_empty_query,
                        query
                    )
                    filter == DislikeFilter.EXPIRED ->
                        stringResource(R.string.heartbeat_dislike_empty_expired)
                    else -> stringResource(R.string.heartbeat_dislike_empty_default)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (query.isBlank() && filter != DislikeFilter.EXPIRED) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.heartbeat_dislike_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 分类下拉：五项单选。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    current: DislikeFilter,
    onSelect: (DislikeFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            DislikeFilter.entries.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = option.label(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (option == current) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (option == current) {
                        Text(
                            text = stringResource(R.string.heartbeat_dislike_filter_current),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

/** 排序面板：四个字段 + 升降序切换。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortSheet(
    current: DislikeSortOrder,
    onSelect: (DislikeSortOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            DislikeSortField.entries.forEach { field ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(current.copy(field = field)) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = field.label(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (field == current.field) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(current.copy(descending = !current.descending)) }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (current.descending) {
                        stringResource(R.string.heartbeat_dislike_sort_descending)
                    } else {
                        stringResource(R.string.heartbeat_dislike_sort_ascending)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onSelect(current.copy(descending = !current.descending)) }) {
                    Text(stringResource(R.string.heartbeat_dislike_sort_toggle))
                }
            }
        }
    }
}

/** 分类的展示名。 */
@Composable
internal fun DislikeFilter.label(): String = when (this) {
    DislikeFilter.ALL -> stringResource(R.string.heartbeat_dislike_filter_all)
    DislikeFilter.PERMANENT -> stringResource(R.string.heartbeat_dislike_filter_permanent)
    DislikeFilter.SUPPRESS -> stringResource(R.string.heartbeat_dislike_filter_suppress)
    DislikeFilter.DATE -> stringResource(R.string.heartbeat_dislike_filter_date)
    DislikeFilter.EXPIRED -> stringResource(R.string.heartbeat_dislike_filter_expired)
}

/** 排序字段的展示名。 */
@Composable
internal fun DislikeSortField.label(): String = when (this) {
    DislikeSortField.NAME -> stringResource(R.string.heartbeat_dislike_sort_name)
    DislikeSortField.SUBTITLE -> stringResource(R.string.heartbeat_dislike_sort_subtitle)
    DislikeSortField.CREATED_TIME -> stringResource(R.string.heartbeat_dislike_sort_created)
    DislikeSortField.SUPPRESS_COUNT -> stringResource(R.string.heartbeat_dislike_sort_suppress)
}