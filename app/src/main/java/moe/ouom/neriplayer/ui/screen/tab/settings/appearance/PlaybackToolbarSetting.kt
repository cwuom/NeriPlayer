package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetActionRow
import moe.ouom.neriplayer.ui.component.overlay.SheetCard
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetRowIconGap
import moe.ouom.neriplayer.ui.component.overlay.SheetRowInset
import moe.ouom.neriplayer.ui.component.overlay.SheetRowTextStart
import moe.ouom.neriplayer.ui.component.overlay.SheetSectionLabel
import moe.ouom.neriplayer.ui.component.overlay.drawHairline
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.overlay.sheetHairlineColor
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem
import sh.calvin.reorderable.ReorderableItem

@Composable
internal fun PlaybackToolbarSetting(
    repository: SettingsRepository,
    scope: CoroutineScope
) {
    var open by rememberSaveable { mutableStateOf(false) }
    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.NOWPLAYING_TOOLBAR_ITEMS),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackToolbarEditor(
    initial: List<PlaybackToolbarItem>,
    onChange: (List<PlaybackToolbarItem>) -> Unit,
    onDismiss: () -> Unit
) {
    // 连续操作以当前预览为准，不等待上一笔 DataStore 写入回流。
    var items by remember { mutableStateOf(initial) }
    val update: (List<PlaybackToolbarItem>) -> Unit = {
        items = it
        onChange(it)
    }
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        PlaybackToolbarEditorContent(items, update, onDismiss)
    }
}

@Composable
internal fun PlaybackToolbarEditorContent(
    items: List<PlaybackToolbarItem>,
    update: (List<PlaybackToolbarItem>) -> Unit,
    onDismiss: () -> Unit
) {
    val scrollState = rememberScrollState()
    Column {
        SheetHeader(
            title = stringResource(CoreCommonR.string.settings_toolbar_items),
            trailing = {
                HapticTextButton(
                    onClick = { update(PlaybackToolbarItem.defaults) },
                    enabled = items != PlaybackToolbarItem.defaults
                ) {
                    Text(stringResource(CoreCommonR.string.toolbar_reset))
                }
            }
        )
        Column(
            Modifier
                .weight(1f, fill = false)
                .sheetEdgeFade(
                    color = MaterialTheme.colorScheme.surface,
                    hiddenAbove = { scrollState.value },
                    hiddenBelow = { scrollState.maxValue - scrollState.value }
                )
                .bottomSheetScrollGuard()
                .verticalScroll(scrollState)
        ) {
            ToolbarPreview(items)
            SheetSectionLabel(
                stringResource(CoreCommonR.string.toolbar_count, items.size, PlaybackToolbarItem.entries.size)
            )
            ToolbarOrder(items, update)
            ToolbarCandidates(items) { update(items + it) }
            Spacer(Modifier.height(4.dp))
        }
        SheetActionBar {
            MiuixSettingsButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = DialogButtonHeight)) {
                Text(stringResource(CoreCommonR.string.action_done))
            }
        }
    }
}

/** 在极窄窗口中换行，仍能预览已选的全部按钮。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolbarPreview(items: List<PlaybackToolbarItem>) {
    SheetCard {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 18.dp).testTag("toolbarPreview"),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items.forEach { item -> Icon(item.icon, null, Modifier.size(22.dp)) }
        }
    }
}

@Composable
private fun ToolbarOrder(
    items: List<PlaybackToolbarItem>,
    update: (List<PlaybackToolbarItem>) -> Unit
) {
    val keys = items.map { it.id }
    val reorder: (List<String>) -> Unit = { ids -> update(ids.map { items[keys.indexOf(it)] }) }
    val hairline = sheetHairlineColor
    SheetCard {
        HomeReorderableColumn(keys, reorder) { index, _, dragging ->
            val item = items[index]
            val title = stringResource(item.titleRes)
            ReorderableItem {
                ReorderDragLift(dragging) {
                    ToolbarRow(
                        item = item,
                        title = title,
                        modifier = Modifier.drawHairline(hairline, SheetRowTextStart) { index > 0 && !dragging }
                    ) {
                        ToolbarRemoveButton(title, enabled = items.size > 1) { update(items - item) }
                        HomeReorderHandleIcon(title, keys, index, reorder, enabled = items.size > 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolbarRow(
    item: PlaybackToolbarItem,
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = SheetRowInset, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(item.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
        Text(
            title,
            Modifier.weight(1f).padding(start = SheetRowIconGap),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        trailing()
    }
}

@Composable
private fun ToolbarRemoveButton(title: String, enabled: Boolean, onClick: () -> Unit) {
    HapticIconButton(onClick = onClick, enabled = enabled) {
        Icon(
            Icons.Outlined.RemoveCircleOutline,
            stringResource(CoreCommonR.string.toolbar_remove, title),
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f)
        )
    }
}

@Composable
private fun ToolbarCandidates(
    items: List<PlaybackToolbarItem>,
    onSelect: (PlaybackToolbarItem) -> Unit
) {
    val available = PlaybackToolbarItem.entries - items.toSet()
    if (available.isEmpty()) return
    SheetSectionLabel(stringResource(CoreCommonR.string.toolbar_available))
    SheetCard {
        available.forEach { item ->
            SheetActionRow(
                title = stringResource(item.titleRes),
                icon = item.icon,
                onClick = { onSelect(item) },
                trailing = {
                    Icon(
                        Icons.Outlined.AddCircleOutline,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            )
        }
    }
}
