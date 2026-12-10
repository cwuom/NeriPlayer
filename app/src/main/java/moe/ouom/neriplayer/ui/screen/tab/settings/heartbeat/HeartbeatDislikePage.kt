package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
    val defaultBlockDays by viewModel.defaultBlockDays.collectAsStateWithLifecycle()
    val defaultPermanent by viewModel.defaultPermanent.collectAsStateWithLifecycle()
    val defaultSuppressEnabled by viewModel.defaultSuppressEnabled.collectAsStateWithLifecycle()
    val currentFilter by viewModel.currentFilter.collectAsStateWithLifecycle()
    val currentKindFilter by viewModel.currentKindFilter.collectAsStateWithLifecycle()
    val currentSort by viewModel.currentSort.collectAsStateWithLifecycle()
    val selectedKeys by viewModel.selectedKeys.collectAsStateWithLifecycle()

    val query by viewModel.currentQuery.collectAsStateWithLifecycle()
    var selectionMode by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showKindSheet by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showBatchPolicy by remember { mutableStateOf(false) }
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
            kindFilter = currentKindFilter,
            onOpenKind = { showKindSheet = true },
            onOpenSort = { showSortSheet = true },
            selectionMode = selectionMode,
            onToggleSelectionMode = {
                selectionMode = !selectionMode
                if (!selectionMode) viewModel.clearSelection()
            },
        )

        DefaultPolicyTemplateSection(
            suppressCount = defaultSuppress,
            blockDays = defaultBlockDays,
            permanent = defaultPermanent,
            suppressEnabled = defaultSuppressEnabled,
            onSuppressEnabledChange = viewModel::setDefaultSuppressEnabled,
            onSuppressChange = { next ->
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
            onBlockDaysChange = viewModel::setDefaultBlockDays,
            onPermanentChange = viewModel::setDefaultPermanent,
        )

        if (selectedKeys.isNotEmpty()) {
            SelectionActionBar(
                count = selectedKeys.size,
                allSelected = items.isNotEmpty() && items.all { (it.entry.key to it.entry.kind) in selectedKeys },
                onToggleAll = viewModel::toggleSelectAll,
                onBatchEdit = { showBatchPolicy = true },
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
    if (showKindSheet) {
        KindSheet(
            current = currentKindFilter,
            onSelect = {
                viewModel.setKindFilter(it)
                showKindSheet = false
            },
            onDismiss = { showKindSheet = false },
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
    if (showBatchPolicy) {
        BatchPolicyDialog(
            defaultSuppressCount = defaultSuppress,
            onConfirm = { suppress, days, permanent ->
                viewModel.applyPolicyToSelected(suppress, days, permanent)
                showBatchPolicy = false
            },
            onDismiss = { showBatchPolicy = false },
        )
    }
    if (confirmRemove) {
        RemoveSelectedDialog(
            selectedCount = selectedKeys.size,
            onConfirm = {
                viewModel.removeSelected()
                confirmRemove = false
                selectionMode = false
            },
            onDismiss = { confirmRemove = false },
        )
    }
    confirmDefaultChange?.let { pending ->
        // C3：全量预检已在触发时异步算好，弹窗只展示结果，不再重复同步计算
        DefaultSuppressConfirmDialog(
            affectedCount = pendingAffected,
            onConfirm = {
                viewModel.setDefaultSuppressCount(pending)
                confirmDefaultChange = null
            },
            onDismiss = { confirmDefaultChange = null },
        )
    }
}

/**
 * 移出名单的二次确认。
 *
 * 抽成独立 Composable 而不是内联在 [HeartbeatDislikePage] 里：
 * 页面函数已有工具条、默认模板、选择条、列表与五个弹窗，
 * 行数一旦超过作者的门禁上限（200 行）就会让 CI 的 function_length 失败。
 */
@Composable
private fun RemoveSelectedDialog(
    selectedCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_confirm_remove_title)) },
        text = {
            Text(
                stringResource(
                    R.string.heartbeat_dislike_confirm_remove_message,
                    selectedCount,
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.heartbeat_dislike_confirm_remove_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_cancel))
            }
        },
    )
}

/** 调整默认抑制次数前的二次确认：展示会因此失效的条目数。 */
@Composable
private fun DefaultSuppressConfirmDialog(
    affectedCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_confirm_default_title)) },
        text = {
            Text(
                stringResource(
                    R.string.heartbeat_dislike_confirm_default_message,
                    affectedCount,
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.heartbeat_dislike_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_cancel))
            }
        },
    )
}

/** 顶部工具条：搜索框 + 分类 / 类型 / 排序 / 多选四个入口。 */
@Composable
private fun DislikeToolbar(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: DislikeFilter,
    onOpenFilter: () -> Unit,
    kindFilter: DislikeKindFilter,
    onOpenKind: () -> Unit,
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
            // 类型与分类并列：两者是正交的筛选维度，用同一个控件形态保持一致
            TextButton(onClick = onOpenKind) {
                Text(kindFilter.label())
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

/**
 * 全局默认策略模板：抑制次数 / 日期拉黑 / 永久拉黑 三行。
 *
 * 新标记的条目按此模板初始化（见 DislikedSongRepository.toggle）；
 * 勾选永久拉黑时另两行失效，与详情面板的互斥规则保持一致。
 */
@Composable
private fun DefaultPolicyTemplateSection(
    suppressCount: Int,
    blockDays: Int,
    permanent: Boolean,
    suppressEnabled: Boolean,
    onSuppressEnabledChange: (Boolean) -> Unit,
    onSuppressChange: (Int) -> Unit,
    onBlockDaysChange: (Int) -> Unit,
    onPermanentChange: (Boolean) -> Unit,
) {
    var suppressLocal by remember(suppressCount) { mutableIntStateOf(suppressCount) }
    var blockLocal by remember(blockDays) {
        mutableIntStateOf(if (blockDays > 0) blockDays else DEFAULT_BLOCK_DAYS)
    }
    val dateEnabled = blockDays > 0 && !permanent
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.heartbeat_dislike_default_title),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = stringResource(R.string.heartbeat_dislike_default_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))

        // 行1：抑制次数（可取消；取消时说明「不按次数拦截」）
        DefaultPolicyToggleRow(
            label = stringResource(R.string.heartbeat_dislike_policy_suppress),
            valueText = if (suppressEnabled && !permanent) {
                stringResource(R.string.heartbeat_dislike_default_value, suppressCount)
            } else {
                ""
            },
            checked = suppressEnabled && !permanent,
            enabled = true,
            onCheckedChange = { on ->
                if (on) {
                    // 勾选时若永久拉黑在场，先取消它，避免用户还要多按一次
                    if (permanent) onPermanentChange(false)
                    onSuppressEnabledChange(true)
                } else if (dateEnabled || permanent) {
                    // 日期或永久仍在，允许关掉抑制（即「只日期」组合）
                    onSuppressEnabledChange(false)
                }
                // 其余情况忽略：三项至少保留一项，不能全部取消
            },
        )
        if (suppressEnabled && !permanent) {
            androidx.compose.material3.Slider(
                value = suppressLocal.toFloat(),
                onValueChange = { suppressLocal = it.toInt() },
                valueRange = MIN_SUPPRESS_COUNT.toFloat()..MAX_SUPPRESS_COUNT.toFloat(),
                steps = MAX_SUPPRESS_COUNT - MIN_SUPPRESS_COUNT - 1,
                onValueChangeFinished = { onSuppressChange(suppressLocal) },
            )
        }

        // 行2：日期拉黑（勾选才生效，取消时写 0）
        DefaultPolicyToggleRow(
            label = stringResource(R.string.heartbeat_dislike_policy_date),
            valueText = if (dateEnabled) stringResource(R.string.heartbeat_dislike_policy_date_value, blockLocal) else "",
            checked = dateEnabled,
            enabled = true,
            onCheckedChange = { on ->
                if (on) {
                    // 永久拉黑与日期互斥：先取消永久
                    if (permanent) onPermanentChange(false)
                    onBlockDaysChange(blockLocal)
                } else if (suppressEnabled || permanent) {
                    onBlockDaysChange(0)
                }
                // 抑制与永久都没勾时忽略：否则三项全空
            },
        )
        if (dateEnabled) {
            androidx.compose.material3.Slider(
                value = blockLocal.toFloat(),
                onValueChange = { blockLocal = it.toInt() },
                valueRange = MIN_BLOCK_DAYS.toFloat()..MAX_BLOCK_DAYS.toFloat(),
                steps = MAX_BLOCK_DAYS - MIN_BLOCK_DAYS - 1,
                onValueChangeFinished = { onBlockDaysChange(blockLocal) },
            )
        }

        // 行3：永久拉黑（勾选即整套模板转为永久）
        DefaultPolicyToggleRow(
            label = stringResource(R.string.heartbeat_dislike_policy_permanent),
            valueText = "",
            checked = permanent,
            enabled = true,
            onCheckedChange = { on ->
                if (on) {
                    onPermanentChange(true)
                } else if (suppressEnabled || dateEnabled) {
                    // 抑制或日期仍在时允许取消永久
                    onPermanentChange(false)
                }
                // 另两项都没勾时忽略：否则三项全空
            },
        )
    }
}

/** 默认策略模板的一行：勾选框 + 标题 + 右侧当前值。 */
@Composable
private fun DefaultPolicyToggleRow(
    label: String,
    valueText: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (valueText.isNotEmpty()) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 多选操作条：批量改策略、全选、移出。 */
@Composable
private fun SelectionActionBar(
    count: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onBatchEdit: () -> Unit,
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
        TextButton(onClick = onBatchEdit) {
            Text(stringResource(R.string.heartbeat_dislike_batch_edit))
        }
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

/** 分类下拉：五项单选，居中卡片弹窗。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    current: DislikeFilter,
    onSelect: (DislikeFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_close))
            }
        },
    )
}

/** 排序面板：两个字段 + 升降序切换，居中卡片弹窗。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KindSheet(
    current: DislikeKindFilter,
    onSelect: (DislikeKindFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_kind_title)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                DislikeKindFilter.entries.forEach { option ->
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
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_close))
            }
        },
    )
}

/** 排序面板：两个字段 + 升降序切换，居中卡片弹窗。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortSheet(
    current: DislikeSortOrder,
    onSelect: (DislikeSortOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_sort)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.heartbeat_dislike_close))
            }
        },
    )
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
    DislikeSortField.CREATED_TIME -> stringResource(R.string.heartbeat_dislike_sort_created)
}

/** 类型筛选的展示名。 */
@Composable
internal fun DislikeKindFilter.label(): String = when (this) {
    DislikeKindFilter.SONG -> stringResource(R.string.heartbeat_dislike_kind_song)
    DislikeKindFilter.ARTIST -> stringResource(R.string.heartbeat_dislike_kind_artist)
}

/**
 * 多选批量改策略的弹窗。
 *
 * 与单条详情面板同一套三项策略与互斥规则，只是作用对象是当前选中集合；
 * 抑制次数默认按全局默认值起步，日期未勾选时传 null 表示清空该策略。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchPolicyDialog(
    defaultSuppressCount: Int,
    onConfirm: (suppressCount: Int?, blockDays: Int?, permanent: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var suppressLocal by remember { mutableIntStateOf(defaultSuppressCount) }
    var suppressEnabled by remember { mutableStateOf(true) }
    var blockLocal by remember { mutableIntStateOf(DEFAULT_BLOCK_DAYS) }
    var dateEnabled by remember { mutableStateOf(false) }
    var permanentEnabled by remember { mutableStateOf(false) }

    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_batch_edit)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                DefaultPolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_suppress),
                    valueText = stringResource(R.string.heartbeat_dislike_default_value, suppressLocal),
                    checked = suppressEnabled && !permanentEnabled,
                    enabled = !permanentEnabled,
                    onCheckedChange = { suppressEnabled = it },
                )
                if (suppressEnabled && !permanentEnabled) {
                    Slider(
                        value = suppressLocal.toFloat(),
                        onValueChange = { suppressLocal = it.toInt() },
                        valueRange = MIN_SUPPRESS_COUNT.toFloat()..MAX_SUPPRESS_COUNT.toFloat(),
                        steps = MAX_SUPPRESS_COUNT - MIN_SUPPRESS_COUNT - 1,
                    )
                }
                DefaultPolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_date),
                    valueText = if (dateEnabled && !permanentEnabled) {
                        stringResource(R.string.heartbeat_dislike_policy_date_value, blockLocal)
                    } else {
                        ""
                    },
                    checked = dateEnabled && !permanentEnabled,
                    enabled = !permanentEnabled,
                    onCheckedChange = { dateEnabled = it },
                )
                if (dateEnabled && !permanentEnabled) {
                    Slider(
                        value = blockLocal.toFloat(),
                        onValueChange = { blockLocal = it.toInt() },
                        valueRange = MIN_BLOCK_DAYS.toFloat()..MAX_BLOCK_DAYS.toFloat(),
                        steps = MAX_BLOCK_DAYS - MIN_BLOCK_DAYS - 1,
                    )
                }
                DefaultPolicyToggleRow(
                    label = stringResource(R.string.heartbeat_dislike_policy_permanent),
                    valueText = "",
                    checked = permanentEnabled,
                    enabled = true,
                    onCheckedChange = { permanentEnabled = it },
                )
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.heartbeat_dislike_policy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(
                    if (suppressEnabled && !permanentEnabled) suppressLocal else null,
                    if (dateEnabled && !permanentEnabled) blockLocal else null,
                    permanentEnabled,
                )
            }) { Text(stringResource(R.string.heartbeat_dislike_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.heartbeat_dislike_cancel)) }
        },
    )
}

/** 默认策略模板里日期拉黑行的初始天数；未启用时滑杆从这个值起步。 */
private const val DEFAULT_BLOCK_DAYS = 3
