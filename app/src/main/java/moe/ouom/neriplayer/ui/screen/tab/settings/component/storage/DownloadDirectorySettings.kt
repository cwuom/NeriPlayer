package moe.ouom.neriplayer.ui.screen.tab.settings.component.storage

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.DownloadDirectoryStoragePort
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem

/** Where downloads are saved. It cannot be changed while something is still writing there. */
@Composable
internal fun DownloadDirectorySettings(directory: DownloadDirectoryStoragePort, isCustomDirectory: Boolean) {
    val enabled = directory.changeEnabled
    val rowAlpha = if (enabled) 1f else 0.6f
    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.DOWNLOAD_DIRECTORY_URI),
        leadingContent = {
            SettingIcon(
                key = AutoSettingsKeys.DOWNLOAD_DIRECTORY_URI.name,
                painter = rememberVectorPainter(Icons.Outlined.Folder),
                contentDescription = null
            )
        },
        supportingContent = { DownloadDirectorySummary(directory) },
        trailingContent = {
            MiuixSettingsTextButton(onClick = directory.onPickRequested, enabled = enabled) {
                Text(stringResource(CoreCommonR.string.settings_download_directory_choose))
            }
        },
        modifier = Modifier.alpha(rowAlpha),
        enabled = enabled,
        onClick = directory.onPickRequested
    )
    AnimatedVisibility(visible = isCustomDirectory) {
        ListItem(
            leadingContent = {
                SettingIcon(
                    key = AutoSettingsKeys.DOWNLOAD_DIRECTORY_URI.name,
                    painter = rememberVectorPainter(Icons.Outlined.Restore),
                    contentDescription = null
                )
            },
            headlineContent = { Text(stringResource(CoreCommonR.string.settings_download_directory_reset)) },
            supportingContent = { Text(stringResource(CoreCommonR.string.settings_download_directory_reset_desc)) },
            modifier = Modifier
                .alpha(rowAlpha)
                .settingsItemClickable(enabled = enabled, onClick = directory.onResetRequested),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )
    }
}

@Composable
private fun DownloadDirectorySummary(directory: DownloadDirectoryStoragePort) {
    Column {
        Text(stringResource(CoreCommonR.string.settings_download_directory_current, directory.currentSummary))
        Text(
            text = stringResource(CoreCommonR.string.settings_download_directory_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )
        if (directory.permissionLost) {
            DownloadDirectoryWarning(CoreCommonR.string.settings_download_directory_permission_lost)
        }
        if (!directory.changeEnabled) {
            DownloadDirectoryWarning(CoreCommonR.string.settings_download_directory_change_blocked_active_download)
        }
    }
}

@Composable
private fun DownloadDirectoryWarning(messageRes: Int) {
    Text(
        text = stringResource(messageRes),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.error
    )
}
