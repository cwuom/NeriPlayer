package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.HapticFloatingActionButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.R as AppR

internal fun shouldShowNowPlayingQueueQuickActions(
    queueSize: Int,
    currentIndex: Int,
    hasSourceRoute: Boolean
): Boolean = queueSize > 0

internal fun resolveNowPlayingQueueIndexInput(
    input: String,
    queueSize: Int
): Int? {
    val targetNumber = input.trim().toIntOrNull() ?: return null
    return (targetNumber - 1).takeIf { it in 0 until queueSize }
}

internal fun resolveNowPlayingQueueSelectedSongs(
    queue: List<SongItem>,
    selectedKeys: Set<String>
): List<SongItem> {
    if (selectedKeys.isEmpty()) return emptyList()
    return buildNowPlayingQueueEntries(queue).mapNotNull { entry ->
        entry.song.takeIf { entry.key in selectedKeys }
    }
}

internal fun invertNowPlayingQueueSelection(
    queueItemKeys: Set<String>,
    selectedKeys: Set<String>
): Set<String> = queueItemKeys - selectedKeys

internal fun selectAllNowPlayingQueueKeys(
    allSelected: Boolean,
    queueItemKeys: Set<String>
): Set<String> = if (allSelected) emptySet() else queueItemKeys

internal fun removeSelectedNowPlayingQueueEntries(
    entries: List<NowPlayingQueueEntry>,
    selectedKeys: Set<String>,
    removeIndices: (Set<Int>) -> Unit
) {
    val indices = entries.filter { it.key in selectedKeys }
        .mapTo(LinkedHashSet()) { it.queueIndex }
    // 一次提交所选位置，避免每删一首都发布和保存整份队列
    if (indices.isNotEmpty()) removeIndices(indices)
}

@Composable
private fun NowPlayingQueueQuickActionButton(
    label: String,
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = neriRoundedShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            tonalElevation = 4.dp
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                maxLines = 1
            )
        }
        SmallFloatingActionButton(
            onClick = {
                context.performHapticFeedback(HapticFeedbackEffect.Click)
                onClick()
            },
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            elevation = FloatingActionButtonDefaults.elevation()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription
            )
        }
    }
}

@Composable
internal fun NowPlayingQueueQuickActionsFab(
    queueSize: Int,
    currentIndex: Int,
    hasSourceRoute: Boolean,
    onLocateCurrent: () -> Unit,
    onOpenSource: () -> Unit,
    onEnterSelection: () -> Unit,
    modifier: Modifier
) {
    if (!shouldShowNowPlayingQueueQuickActions(queueSize, currentIndex, hasSourceRoute)) return

    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut()
        ) {
            QueueQuickActionItems(
                hasSourceRoute = hasSourceRoute,
                currentIndex = currentIndex,
                onOpenSource = { expanded = false; onOpenSource() },
                onLocateCurrent = { expanded = false; onLocateCurrent() },
                onEnterSelection = { expanded = false; onEnterSelection() }
            )
        }

        QueueQuickActionToggle(expanded) { expanded = !expanded }
    }
}

@Composable
private fun QueueQuickActionItems(
    hasSourceRoute: Boolean,
    currentIndex: Int,
    onOpenSource: () -> Unit,
    onLocateCurrent: () -> Unit,
    onEnterSelection: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        QueueSourceAction(hasSourceRoute, onOpenSource)
        QueueLocateAction(currentIndex, onLocateCurrent)
        NowPlayingQueueQuickActionButton(
            label = stringResource(CoreCommonR.string.action_enter_multi_select),
            icon = Icons.Filled.CheckBox,
            contentDescription = stringResource(CoreCommonR.string.action_enter_multi_select),
            onClick = onEnterSelection
        )
    }
}

@Composable
private fun QueueSourceAction(visible: Boolean, onClick: () -> Unit) {
    if (!visible) return
    NowPlayingQueueQuickActionButton(
        label = stringResource(CoreCommonR.string.cd_open_current_playback_source),
        icon = Icons.Outlined.LibraryMusic,
        contentDescription = stringResource(CoreCommonR.string.cd_open_current_playback_source),
        onClick = onClick
    )
}

@Composable
private fun QueueLocateAction(currentIndex: Int, onClick: () -> Unit) {
    if (currentIndex < 0) return
    NowPlayingQueueQuickActionButton(
        label = stringResource(CoreCommonR.string.cd_locate_playing),
        icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
        contentDescription = stringResource(CoreCommonR.string.cd_locate_playing),
        onClick = onClick
    )
}

@Composable
private fun QueueQuickActionToggle(expanded: Boolean, onClick: () -> Unit) {
    HapticFloatingActionButton(onClick = onClick, hapticEffect = HapticFeedbackEffect.Click) {
        Icon(
            imageVector = if (expanded) Icons.Outlined.Close else Icons.Filled.MoreVert,
            contentDescription = stringResource(CoreCommonR.string.cd_queue_quick_actions)
        )
    }
}

@Composable
internal fun NowPlayingQueueSelectionToolbar(
    selectedCount: Int,
    allSelected: Boolean,
    canExport: Boolean,
    canRemove: Boolean,
    onSelectAll: () -> Unit,
    onRemove: () -> Unit,
    onInvertSelection: () -> Unit,
    onExport: () -> Unit,
    onExitSelection: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HapticIconButton(onClick = onExitSelection) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = stringResource(CoreCommonR.string.action_cancel)
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(CoreCommonR.string.common_selected),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = pluralStringResource(
                    AppR.plurals.common_selected_count,
                    selectedCount,
                    selectedCount
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        HapticIconButton(onClick = onSelectAll) {
            QueueSelectAllIcon(allSelected)
        }
        HapticIconButton(enabled = canRemove, onClick = onRemove) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = stringResource(CoreCommonR.string.nowplaying_queue_remove)
            )
        }
        HapticTextButton(onClick = onInvertSelection) {
            Text(stringResource(CoreCommonR.string.action_inverse_select))
        }
        HapticIconButton(
            enabled = canExport,
            onClick = onExport
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                contentDescription = stringResource(CoreCommonR.string.cd_export_playlist)
            )
        }
    }
}

@Composable
private fun QueueSelectAllIcon(allSelected: Boolean) {
    val icon = if (allSelected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank
    Icon(imageVector = icon, contentDescription = queueSelectAllDescription(allSelected))
}

@Composable
private fun queueSelectAllDescription(allSelected: Boolean): String =
    stringResource(if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all)

@Composable
internal fun NowPlayingQueueRemoveConfirmDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.nowplaying_queue_remove_confirm_title)) },
        text = {
            Text(
                pluralStringResource(
                    CoreCommonR.plurals.nowplaying_queue_remove_confirm_message,
                    selectedCount,
                    selectedCount
                )
            )
        },
        confirmButton = {
            MiuixSettingsButton(
                onClick = onConfirm,
                enabled = selectedCount > 0
            ) {
                Text(stringResource(CoreCommonR.string.nowplaying_queue_remove))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun NowPlayingQueueIndexJumpDialog(
    queueSize: Int,
    input: String,
    onInputChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit
) {
    val targetIndex = resolveNowPlayingQueueIndexInput(input, queueSize)
    val isInputError = isNowPlayingQueueIndexInputError(input, targetIndex)
    val onSubmit: () -> Unit = { targetIndex?.let(onJump) }

    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.nowplaying_queue_jump_title)) },
        text = {
            QueueIndexJumpContent(input, queueSize, isInputError, onInputChange, onSubmit)
        },
        confirmButton = {
            MiuixSettingsButton(
                onClick = onSubmit,
                enabled = targetIndex != null
            ) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

internal fun isNowPlayingQueueIndexInputError(input: String, targetIndex: Int?): Boolean =
    input.isNotBlank() && targetIndex == null

internal fun filterNowPlayingQueueIndexInput(input: String): String =
    input.filter(Char::isDigit).take(6)

@Composable
private fun QueueIndexJumpContent(
    input: String,
    queueSize: Int,
    isInputError: Boolean,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit
) {
    MiuixSettingsDialogContent(verticalSpacing = 8.dp) {
        MiuixSettingsTextField(
            value = input,
            onValueChange = { onInputChange(filterNowPlayingQueueIndexInput(it)) },
            placeholder = { Text(stringResource(CoreCommonR.string.nowplaying_queue_jump_input_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() })
        )
        QueueIndexJumpSupportText(queueSize, isInputError)
    }
}

@Composable
private fun QueueIndexJumpSupportText(queueSize: Int, isInputError: Boolean) {
    Text(
        text = stringResource(CoreCommonR.string.nowplaying_queue_jump_input_supporting, queueSize),
        style = MaterialTheme.typography.bodySmall,
        color = if (isInputError) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant
    )
}
