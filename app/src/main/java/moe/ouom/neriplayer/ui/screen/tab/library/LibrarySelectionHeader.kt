package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** 歌单多选时的操作栏，放不下时按钮整体换到第二行，已选数量始终完整显示。[onAction] 对选中的歌单做 [action] */
@Composable
internal fun LibrarySelectionHeader(
    selectedCount: Int,
    allSelected: Boolean,
    toggleEnabled: Boolean,
    onExit: () -> Unit,
    onToggleAll: () -> Unit,
    onAction: () -> Unit,
    modifier: Modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    action: String = stringResource(CoreCommonR.string.common_delete_selected),
    actionEnabled: Boolean = true
) {
    Card(
        shape = neriRoundedShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.Center,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HapticIconButton(onClick = onExit) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(CoreCommonR.string.action_exit_multi_select)
                    )
                }
                Text(
                    text = pluralStringResource(AppR.plurals.common_selected_count, selectedCount, selectedCount),
                    style = MaterialTheme.typography.bodyLarge
                )
            }
            // 两个按钮要能各自换行，否则较长的“取消全选”会把后一个按钮挤没
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                HapticTextButton(enabled = toggleEnabled, onClick = onToggleAll) {
                    Text(
                        stringResource(
                            if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all
                        )
                    )
                }
                HapticTextButton(enabled = actionEnabled && selectedCount > 0, onClick = onAction) { Text(action) }
            }
        }
    }
}
