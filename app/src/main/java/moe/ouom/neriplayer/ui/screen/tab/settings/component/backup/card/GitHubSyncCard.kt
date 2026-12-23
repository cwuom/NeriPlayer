package moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/GitHubSyncCard
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsScopes
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.state.formatSyncTime
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems
import moe.ouom.neriplayer.ui.settings.SettingRowIcon
import moe.ouom.neriplayer.ui.sync.upgrade.SyncProtocolUpgradeSetting
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncUiState

@Composable
internal fun GitHubSyncCard(
    githubState: GitHubSyncUiState,
    githubTarget: String?,
    dataSaverMode: Boolean?,
    isSavingDataSaver: Boolean,
    autoSettingsRepository: AutoSettingsRepository,
    scope: CoroutineScope,
    onAutoSyncChange: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onDataSaverChange: (Boolean) -> Unit,
    onOpenGitHubConfig: () -> Unit,
    onOpenClearGitHubConfig: () -> Unit
) {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_backup_github_section),
            description = stringResource(CoreCommonR.string.settings_backup_github_section_desc)
        )

        SyncProtocolUpgradeSetting(githubTarget)

        ListItem(
            leadingContent = {
                Icon(
                    Icons.Outlined.CloudSync,
                    contentDescription = stringResource(CoreCommonR.string.github_auto_sync),
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            headlineContent = { Text(stringResource(CoreCommonR.string.github_auto_sync)) },
            supportingContent = {
                Text(
                    if (githubState.isConfigured) {
                        stringResource(CoreCommonR.string.settings_configured)
                    } else {
                        stringResource(CoreCommonR.string.settings_not_configured)
                    }
                )
            },
            modifier = Modifier.settingsHighlightTarget("manual:github_sync"),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )

        if (!githubState.isConfigured) {
            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "github_sync",
                        Icons.Outlined.Settings,
                        contentDescription = stringResource(CoreCommonR.string.settings_configure),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_config)) },
                supportingContent = { Text(stringResource(CoreCommonR.string.sync_config_desc)) },
                modifier = Modifier
                    .settingsHighlightTarget("manual:github_auto_sync")
                    .settingsItemClickable(onClick = onOpenGitHubConfig),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )
        } else {
            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "github_auto_sync",
                        Icons.Outlined.Sync,
                        contentDescription = stringResource(CoreCommonR.string.settings_auto_sync),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_auto)) },
                supportingContent = { Text(stringResource(CoreCommonR.string.sync_auto_desc)) },
                trailingContent = {
                    MiuixSettingsSwitch(
                        checked = githubState.autoSyncEnabled,
                        onCheckedChange = onAutoSyncChange
                    )
                },
                modifier = Modifier.settingsHighlightTarget("manual:github_auto_sync"),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )

            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "github_auto_sync",
                        Icons.Outlined.CloudUpload,
                        contentDescription = stringResource(CoreCommonR.string.settings_sync_now),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_now)) },
                supportingContent = {
                    if (githubState.lastSyncTime > 0) {
                        Text(
                            stringResource(
                                CoreCommonR.string.sync_last_time,
                                formatSyncTime(githubState.lastSyncTime)
                            )
                        )
                    } else {
                        Text(stringResource(CoreCommonR.string.sync_not_synced))
                    }
                },
                trailingContent = {
                    if (githubState.isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        MiuixSettingsTextButton(onClick = onSyncNow) {
                            Text(stringResource(CoreCommonR.string.sync_title))
                        }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )

            ListItem(
                leadingContent = {
                    Icon(
                        Icons.Outlined.Download,
                        contentDescription = stringResource(CoreCommonR.string.settings_data_saver),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_data_saver)) },
                supportingContent = { Text(stringResource(CoreCommonR.string.sync_data_saver_desc)) },
                trailingContent = {
                    dataSaverMode?.let { savedMode ->
                        MiuixSettingsSwitch(
                            checked = savedMode,
                            enabled = !isSavingDataSaver,
                            onCheckedChange = { enabled ->
                                if (enabled != savedMode) onDataSaverChange(enabled)
                            }
                        )
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )

            MiuixSettingsTextButton(
                onClick = onOpenClearGitHubConfig,
                modifier = Modifier.padding(start = 16.dp)
            ) {
                Text(
                    stringResource(CoreCommonR.string.settings_clear_config),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        AutoSettingsSwitchItems(
            repository = autoSettingsRepository,
            scope = scope,
            sectionScope = AutoSettingsScopes.backup
        )
    }
}

/** 省流模式会减少同步内容，切换前先让用户确认 */
@Composable
internal fun DataSaverWarningDialog(
    dataSaverSaveFailed: Boolean,
    isSavingDataSaver: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.sync_data_saver_warning_title)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(CoreCommonR.string.sync_data_saver_warning_message))
                if (dataSaverSaveFailed) MiuixSettingsInlineMessage(
                    message = stringResource(CoreCommonR.string.sync_secure_storage_unavailable),
                    isSuccess = false
                )
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = onConfirm,
                enabled = !isSavingDataSaver
            ) {
                Text(stringResource(CoreCommonR.string.sync_data_saver_warning_confirm))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}
