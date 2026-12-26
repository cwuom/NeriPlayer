package moe.ouom.neriplayer.ui.screen.server.playlist

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

/** 新建和重命名共用；[initialName] 为空表示新建 */
@Composable
internal fun ServerPlaylistNameDialog(initialName: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    val creating = initialName.isEmpty()
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (creating) CoreCommonR.string.playlist_create else CoreCommonR.string.local_playlist_rename)) },
        text = {
            MiuixSettingsTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth().testTag("serverPlaylistName"),
                singleLine = true,
                label = { Text(stringResource(CoreCommonR.string.playlist_create_name)) }
            )
        },
        confirmButton = {
            MiuixSettingsButton(onClick = { onConfirm(name.trim()) }, enabled = canSavePlaylistName(name, initialName)) {
                Text(stringResource(if (creating) CoreCommonR.string.action_create else CoreCommonR.string.action_rename))
            }
        },
        dismissButton = { ServerDialogCancel(onDismiss) }
    )
}

@Composable
internal fun ServerPlaylistDeleteDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.local_playlist_delete)) },
        text = { DialogMessage(stringResource(CoreCommonR.string.server_playlist_delete_message, name)) },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onConfirm, destructive = true) {
                Text(stringResource(CoreCommonR.string.action_delete))
            }
        },
        dismissButton = { ServerDialogCancel(onDismiss) }
    )
}

@Composable
private fun ServerDialogCancel(onDismiss: () -> Unit) {
    MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
}

internal fun canSavePlaylistName(name: String, initialName: String): Boolean =
    name.isNotBlank() && name.trim() != initialName
