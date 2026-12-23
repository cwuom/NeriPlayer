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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/LocalBackupActions
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.SettingRowIcon
import moe.ouom.neriplayer.ui.viewmodel.ConfigTransferUiState

@Composable
internal fun CleanLocalBackupActions(
    currentPlaylistCount: Int,
    configTransferUiState: ConfigTransferUiState,
    onExportClick: () -> Unit,
    onImportClick: () -> Unit,
    onExportConfigClick: () -> Unit,
    onImportConfigClick: () -> Unit
) {
    CleanBackupTransferGroup(
        icon = Icons.AutoMirrored.Rounded.QueueMusic,
        hue = Color(0xFF0A84FF),
        title = stringResource(CoreCommonR.string.settings_backup_group_playlists),
        subtitle = pluralStringResource(
            CoreCommonR.plurals.playlist_count_format,
            currentPlaylistCount,
            currentPlaylistCount
        ),
        exportLabel = stringResource(CoreCommonR.string.playlist_export),
        importLabel = stringResource(CoreCommonR.string.playlist_import),
        exportModifier = Modifier.settingsHighlightTarget("manual:playlist_export"),
        importModifier = Modifier.settingsHighlightTarget("manual:playlist_import"),
        onExport = onExportClick,
        onImport = onImportClick
    )
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant
    )
    CleanBackupTransferGroup(
        icon = Icons.Rounded.Tune,
        hue = Color(0xFF8E8E93),
        title = stringResource(CoreCommonR.string.settings_backup_group_config),
        subtitle = stringResource(CoreCommonR.string.settings_backup_group_config_desc),
        exportLabel = stringResource(CoreCommonR.string.settings_export_config),
        importLabel = stringResource(CoreCommonR.string.settings_import_config),
        exportModifier = Modifier.settingsHighlightTarget("manual:config_export"),
        importModifier = Modifier.settingsHighlightTarget("manual:config_import"),
        onExport = {
            if (!configTransferUiState.isExporting) {
                onExportConfigClick()
            }
        },
        onImport = onImportConfigClick
    )
}

@Composable
internal fun LocalBackupActionRows(
    currentPlaylistCount: Int,
    configTransferUiState: ConfigTransferUiState,
    onExportClick: () -> Unit,
    onImportClick: () -> Unit,
    onExportConfigClick: () -> Unit,
    onImportConfigClick: () -> Unit
) {
    ListItem(
        leadingContent = {
            Icon(
                Icons.AutoMirrored.Outlined.PlaylistPlay,
                contentDescription = stringResource(CoreCommonR.string.settings_current_playlist),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.playlist_count)) },
        supportingContent = {
            Text(
                pluralStringResource(
                    CoreCommonR.plurals.playlist_count_format,
                    currentPlaylistCount,
                    currentPlaylistCount
                )
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )

    ListItem(
        leadingContent = {
            Icon(
                Icons.Outlined.FileUpload,
                contentDescription = stringResource(CoreCommonR.string.settings_export_playlist),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.playlist_export)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.playlist_export_desc)) },
        modifier = Modifier
            .settingsHighlightTarget("manual:playlist_export")
            .settingsItemClickable(onClick = onExportClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )

    ListItem(
        leadingContent = {
            SettingRowIcon(
                key = null,
                Icons.Outlined.FileDownload,
                contentDescription = stringResource(CoreCommonR.string.settings_import_playlist),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.playlist_import)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.playlist_import_desc)) },
        modifier = Modifier
            .settingsHighlightTarget("manual:playlist_import")
            .settingsItemClickable(onClick = onImportClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )

    ListItem(
        leadingContent = {
            SettingRowIcon(
                key = null,
                Icons.Outlined.Upload,
                contentDescription = stringResource(CoreCommonR.string.settings_export_config),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_export_config)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.settings_export_config_desc)) },
        modifier = Modifier
            .settingsHighlightTarget("manual:config_export")
            .settingsItemClickable {
                if (!configTransferUiState.isExporting) {
                    onExportConfigClick()
                }
            },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )

    ListItem(
        leadingContent = {
            SettingRowIcon(
                key = null,
                Icons.Outlined.Download,
                contentDescription = stringResource(CoreCommonR.string.settings_import_config),
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_import_config)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.settings_import_config_desc)) },
        modifier = Modifier
            .settingsHighlightTarget("manual:config_import")
            .settingsItemClickable(onClick = onImportConfigClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

private val BackupGlyphShape = RoundedCornerShape(9.dp)
private val BackupActionShape = RoundedCornerShape(16.dp)

/**
 * One backup subject with its two directions side by side. Export always points out of the
 * tray and import into it, so the pair cannot be confused even before reading the labels.
 */
@Composable
private fun CleanBackupTransferGroup(
    icon: ImageVector,
    hue: Color,
    title: String,
    subtitle: String,
    exportLabel: String,
    importLabel: String,
    exportModifier: Modifier,
    importModifier: Modifier,
    onExport: () -> Unit,
    onImport: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(BackupGlyphShape)
                    .background(hue),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
            }
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CleanBackupActionTile(
                icon = Icons.Rounded.FileUpload,
                label = exportLabel,
                hint = stringResource(CoreCommonR.string.settings_backup_action_export_hint),
                modifier = exportModifier.weight(1f).fillMaxHeight(),
                onClick = onExport
            )
            CleanBackupActionTile(
                icon = Icons.Rounded.FileDownload,
                label = importLabel,
                hint = stringResource(CoreCommonR.string.settings_backup_action_import_hint),
                modifier = importModifier.weight(1f).fillMaxHeight(),
                onClick = onImport
            )
        }
    }
}

@Composable
private fun CleanBackupActionTile(
    icon: ImageVector,
    label: String,
    hint: String,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .heightIn(min = 76.dp)
            .clip(BackupActionShape)
            .background(colors.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            hint,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
