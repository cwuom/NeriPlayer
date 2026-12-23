package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 管理页的浮层：多选时底部的操作条、各个面板与移出确认。
 *
 * 由设置页在详情区外层绘制，不随列表滚动；页面不在前台时一律不画，
 * 避免切到别的设置页后还残留一个面板。
 */
@Composable
internal fun HeartbeatDislikeOverlays(
    state: HeartbeatDislikePageState,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!active) return
    val ui = state.ui
    BackHandler(enabled = state.selectionMode, onBack = state::exitSelection)
    // 选中的条目全被同步删掉后，待确认的操作也一并作废，免得下次选中时直接弹出来
    LaunchedEffect(ui.selection.isEmpty()) {
        if (ui.selection.isEmpty()) {
            state.batchEditing = false
            state.confirmingRemove = false
        }
    }
    AnimatedVisibility(
        visible = state.selectionMode,
        enter = slideInVertically(NeriMotion.smooth()) { it } + fadeIn(),
        exit = slideOutVertically(NeriMotion.smooth()) { it } + fadeOut(),
        modifier = modifier.padding(bottom = LocalMiniPlayerHeight.current + 16.dp),
    ) {
        SelectionActionBar(
            selectedCount = ui.selection.size,
            onEdit = { state.batchEditing = true },
            onRemove = { state.confirmingRemove = true },
        )
    }
    DislikeSheets(state, ui)
}

@Composable
private fun DislikeSheets(state: HeartbeatDislikePageState, ui: HeartbeatDislikeUiState) {
    state.detail?.let { item ->
        DislikeDetailSheet(
            item = ui.itemOf(item.entry.ref) ?: item,
            nowMs = ui.nowMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            onSave = { template ->
                state.viewModel.applyTo(item.entry.ref, template)
                state.detail = null
            },
            onRemove = {
                state.viewModel.remove(item.entry.ref)
                state.detail = null
            },
            onDismiss = { state.detail = null },
        )
    }
    if (state.editingDefault) {
        DislikeDefaultPolicySheet(
            template = ui.defaultTemplate,
            onSave = { template ->
                state.viewModel.setDefaultTemplate(template)
                state.editingDefault = false
            },
            onDismiss = { state.editingDefault = false },
        )
    }
    if (state.batchEditing && ui.selection.isNotEmpty()) {
        DislikeBatchPolicySheet(
            count = ui.selection.size,
            initial = ui.defaultTemplate,
            onApply = { template ->
                state.viewModel.applyToSelected(template)
                state.batchEditing = false
                state.selectionMode = false
            },
            onDismiss = { state.batchEditing = false },
        )
    }
    if (state.confirmingRemove && ui.selection.isNotEmpty()) {
        RemoveConfirmDialog(
            count = ui.selection.size,
            onConfirm = {
                state.viewModel.removeSelected()
                state.confirmingRemove = false
                state.selectionMode = false
            },
            onDismiss = { state.confirmingRemove = false },
        )
    }
}

@Composable
private fun SelectionActionBar(selectedCount: Int, onEdit: () -> Unit, onRemove: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = if (NeriDesign.isClean) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        shadowElevation = if (NeriDesign.isClean) 10.dp else 6.dp,
        modifier = Modifier.widthIn(max = 440.dp),
    ) {
        Row(
            modifier = Modifier
                .height(60.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionBarButton(
                icon = Icons.Rounded.Tune,
                text = stringResource(R.string.heartbeat_dislike_batch_edit),
                enabled = selectedCount > 0,
                color = MaterialTheme.colorScheme.primary,
                onClick = onEdit,
            )
            Spacer(Modifier.width(4.dp))
            ActionBarButton(
                icon = Icons.Rounded.DeleteOutline,
                text = stringResource(R.string.heartbeat_dislike_remove),
                enabled = selectedCount > 0,
                color = MaterialTheme.colorScheme.error,
                onClick = onRemove,
            )
        }
    }
}

@Composable
private fun ActionBarButton(
    icon: ImageVector,
    text: String,
    enabled: Boolean,
    color: Color,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        modifier = Modifier.height(44.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RemoveConfirmDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.heartbeat_dislike_confirm_remove_title, count, count)) },
        text = { DialogMessage(stringResource(R.string.heartbeat_dislike_confirm_remove_message)) },
        confirmButton = {
            DialogActionTextButton(onClick = onConfirm, destructive = true) {
                Text(stringResource(R.string.heartbeat_dislike_confirm_remove_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.heartbeat_dislike_cancel)) }
        },
    )
}
