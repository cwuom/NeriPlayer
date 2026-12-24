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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/WebDavSyncCard
 */

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudUpload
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
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.WebDavCleartextWarning
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.state.formatSyncTime
import moe.ouom.neriplayer.ui.settings.SettingRowIcon
import moe.ouom.neriplayer.ui.sync.upgrade.SyncProtocolUpgradeSetting
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncUiState

@Composable
internal fun WebDavSyncCard(
    webDavState: WebDavSyncUiState,
    webDavTarget: String?,
    onAutoSyncChange: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onOpenWebDavConfig: () -> Unit,
    onOpenClearWebDavConfig: () -> Unit
) {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_backup_webdav_section),
            description = stringResource(CoreCommonR.string.settings_backup_webdav_section_desc)
        )

        SyncProtocolUpgradeSetting(webDavTarget)

        if (webDavState.isConfigured) {
            WebDavCleartextWarning(
                serverUrl = webDavState.serverUrl,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        ListItem(
            leadingContent = {
                Icon(
                    Icons.Outlined.Cloud,
                    contentDescription = stringResource(CoreCommonR.string.webdav_sync_title),
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            headlineContent = { Text(stringResource(CoreCommonR.string.webdav_sync_title)) },
            supportingContent = {
                Text(
                    if (webDavState.isConfigured) {
                        stringResource(CoreCommonR.string.settings_configured)
                    } else {
                        stringResource(CoreCommonR.string.settings_not_configured)
                    }
                )
            },
            modifier = Modifier.settingsHighlightTarget("manual:webdav_sync"),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )

        if (!webDavState.isConfigured) {
            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "webdav_sync",
                        Icons.Outlined.Settings,
                        contentDescription = stringResource(CoreCommonR.string.settings_configure),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_config)) },
                supportingContent = { Text(stringResource(CoreCommonR.string.webdav_sync_desc)) },
                modifier = Modifier
                    .settingsHighlightTarget("manual:webdav_auto_sync")
                    .settingsItemClickable(onClick = onOpenWebDavConfig),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )
        } else {
            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "webdav_auto_sync",
                        Icons.Outlined.Sync,
                        contentDescription = stringResource(CoreCommonR.string.settings_auto_sync),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_auto)) },
                supportingContent = { Text(stringResource(CoreCommonR.string.webdav_auto_sync_desc)) },
                trailingContent = {
                    MiuixSettingsSwitch(
                        checked = webDavState.autoSyncEnabled,
                        onCheckedChange = onAutoSyncChange
                    )
                },
                modifier = Modifier.settingsHighlightTarget("manual:webdav_auto_sync"),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )

            ListItem(
                leadingContent = {
                    SettingRowIcon(
                        key = "webdav_auto_sync",
                        Icons.Outlined.CloudUpload,
                        contentDescription = stringResource(CoreCommonR.string.settings_sync_now),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                headlineContent = { Text(stringResource(CoreCommonR.string.sync_now)) },
                supportingContent = {
                    if (webDavState.lastSyncTime > 0) {
                        Text(
                            stringResource(
                                CoreCommonR.string.sync_last_time,
                                formatSyncTime(webDavState.lastSyncTime)
                            )
                        )
                    } else {
                        Text(stringResource(CoreCommonR.string.sync_not_synced))
                    }
                },
                trailingContent = {
                    if (webDavState.isSyncing) {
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

            MiuixSettingsTextButton(
                onClick = onOpenClearWebDavConfig,
                modifier = Modifier.padding(start = 16.dp)
            ) {
                Text(
                    stringResource(CoreCommonR.string.settings_clear_config),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
