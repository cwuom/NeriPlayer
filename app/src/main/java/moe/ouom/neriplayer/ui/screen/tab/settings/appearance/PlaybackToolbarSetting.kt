package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.icon
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.titleRes
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem
import sh.calvin.reorderable.ReorderableItem

@Composable
internal fun PlaybackToolbarSetting(
    repository: SettingsRepository,
    scope: CoroutineScope,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    var open by rememberSaveable { mutableStateOf(false) }
    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.NOWPLAYING_TOOLBAR_ITEMS),
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { open = true }
    )
    if (open) {
        val saved by repository.nowPlayingToolbarItemsFlow.collectAsStateWithLifecycle(initialValue = null)
        saved?.let { initial ->
            PlaybackToolbarEditor(
                initial = initial,
                onChange = { items -> scope.launch { repository.setNowPlayingToolbarItems(items) } },
                onDismiss = { open = false }
            )
        }
    }
}

@Composable
internal fun PlaybackToolbarEditor(
    initial: List<PlaybackToolbarItem>,
    onChange: (List<PlaybackToolbarItem>) -> Unit,
    onDismiss: () -> Unit
) {
    // 连续操作以当前预览为准，不等待上一笔 DataStore 写入回流。
    var items by remember { mutableStateOf(initial) }
    var pending by remember { mutableStateOf<PlaybackToolbarItem?>(null) }
    val update: (List<PlaybackToolbarItem>) -> Unit = {
        pending = null
        items = it
        onChange(it)
    }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.settings_toolbar_items)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ToolbarPreview(items)
                Text(
                    stringResource(CoreCommonR.string.toolbar_count, items.size, PlaybackToolbarItem.MAX_VISIBLE),
                    modifier = Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.labelMedium
                )
                ToolbarOrder(items, pending, update)
                ToolbarCandidates(items, pending) { item ->
                    if (items.size < PlaybackToolbarItem.MAX_VISIBLE) update(items + item)
                    else pending = item.takeUnless { it == pending }
                }
            }
        },
        dismissButton = {
            HapticTextButton(onClick = { update(PlaybackToolbarItem.defaults) }) {
                Text(stringResource(CoreCommonR.string.toolbar_reset))
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_done)) }
        }
    )
}

@Composable
private fun ToolbarPreview(items: List<PlaybackToolbarItem>) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("toolbarPreview"),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            items.forEach { item -> Icon(item.icon, null, Modifier.size(21.dp)) }
        }
    }
}

@Composable
private fun ToolbarOrder(
    items: List<PlaybackToolbarItem>,
    pending: PlaybackToolbarItem?,
    update: (List<PlaybackToolbarItem>) -> Unit
) {
    val keys = items.map { it.id }
    val reorder: (List<String>) -> Unit = { ids -> update(ids.map { items[keys.indexOf(it)] }) }
    HomeReorderableColumn(keys, reorder) { index, _, dragging ->
        val item = items[index]
        val title = stringResource(item.titleRes)
        ReorderableItem {
            ReorderDragLift(dragging) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (pending == null) {
                        HapticIconButton(onClick = { update(items - item) }, enabled = items.size > 1) {
                            Icon(
                                Icons.Outlined.RemoveCircleOutline,
                                stringResource(CoreCommonR.string.toolbar_remove, title),
                                tint = if (items.size > 1) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    Icon(item.icon, null, Modifier.size(20.dp))
                    Text(title, Modifier.weight(1f).padding(start = 10.dp))
                    if (pending == null) {
                        HomeReorderHandleIcon(title, keys, index, reorder, enabled = items.size > 1)
                    } else {
                        val label = stringResource(
                            CoreCommonR.string.toolbar_replace_with, title, stringResource(pending.titleRes)
                        )
                        HapticTextButton(
                            onClick = { update(items.map { if (it == item) pending else it }) },
                            modifier = Modifier.semantics { contentDescription = label }
                        ) { Text(stringResource(CoreCommonR.string.toolbar_replace)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolbarCandidates(
    items: List<PlaybackToolbarItem>,
    pending: PlaybackToolbarItem?,
    onSelect: (PlaybackToolbarItem) -> Unit
) {
    val available = PlaybackToolbarItem.entries - items.toSet()
    if (available.isEmpty()) return
    val hint = when {
        pending != null -> stringResource(CoreCommonR.string.toolbar_select_replacement, stringResource(pending.titleRes))
        items.size == PlaybackToolbarItem.MAX_VISIBLE -> stringResource(CoreCommonR.string.toolbar_full)
        else -> stringResource(CoreCommonR.string.toolbar_available)
    }
    Text(hint, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        available.forEach { item ->
            FilterChip(
                selected = pending == item,
                onClick = { onSelect(item) },
                leadingIcon = { Icon(item.icon, null, Modifier.size(18.dp)) },
                label = { Text(stringResource(item.titleRes)) }
            )
        }
    }
}
