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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/PlayHistorySyncCard
 */

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistorySyncPreferences
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistoryUpdateMode
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget

@Composable
internal fun PlayHistorySyncCard(
    currentMode: PlayHistoryUpdateMode?,
    onOpenModeDialog: () -> Unit
) {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_backup_history_section),
            description = stringResource(CoreCommonR.string.settings_backup_history_section_desc)
        )

        ListItem(
            leadingContent = {
                Icon(
                    Icons.Outlined.Timer,
                    contentDescription = stringResource(CoreCommonR.string.settings_play_history_update_freq),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            headlineContent = { Text(stringResource(CoreCommonR.string.sync_history_frequency)) },
            supportingContent = {
                currentMode?.let { Text(playHistoryUpdateModeSummary(it)) }
            },
            modifier = Modifier
                .settingsHighlightTarget("manual:backup_history")
                .settingsItemClickable(enabled = currentMode != null) {
                    onOpenModeDialog()
                },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )
    }
}

@Composable
internal fun PlayHistoryModeDialog(
    currentMode: PlayHistoryUpdateMode,
    onDismiss: () -> Unit,
    onSelect: (PlayHistoryUpdateMode) -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.sync_history_frequency)) },
        text = {
            ScrollableDialogColumn {
                Text(
                    text = stringResource(CoreCommonR.string.sync_frequency_desc),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))

                PlayHistorySyncPreferences.UpdateMode.selectableModes.forEach { mode ->
                    PlayHistoryModeOption(
                        selected = currentMode == mode,
                        title = playHistoryUpdateModeTitle(mode),
                        description = playHistoryUpdateModeDescription(mode),
                        onClick = {
                            onSelect(mode)
                        }
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_close))
            }
        }
    )
}

@Composable
private fun playHistoryUpdateModeSummary(
    mode: PlayHistoryUpdateMode
): String {
    return when (mode) {
        PlayHistoryUpdateMode.IMMEDIATE -> {
            stringResource(CoreCommonR.string.settings_update_immediate)
        }
        else -> {
            val intervalMinutes = mode.intervalMinutes
                ?: return stringResource(CoreCommonR.string.settings_update_immediate)
            pluralStringResource(
                AppR.plurals.settings_update_every_minutes,
                intervalMinutes,
                intervalMinutes
            )
        }
    }
}

@Composable
private fun playHistoryUpdateModeTitle(
    mode: PlayHistoryUpdateMode
): String {
    return when (mode) {
        PlayHistoryUpdateMode.IMMEDIATE -> {
            stringResource(CoreCommonR.string.sync_after_play)
        }
        else -> {
            val intervalMinutes = mode.intervalMinutes
                ?: return stringResource(CoreCommonR.string.sync_after_play)
            pluralStringResource(
                AppR.plurals.sync_every_minutes,
                intervalMinutes,
                intervalMinutes
            )
        }
    }
}

@Composable
private fun playHistoryUpdateModeDescription(
    mode: PlayHistoryUpdateMode
): String {
    return when (mode) {
        PlayHistoryUpdateMode.IMMEDIATE -> {
            stringResource(CoreCommonR.string.sync_after_play_desc)
        }
        else -> {
            val intervalMinutes = mode.intervalMinutes
                ?: return stringResource(CoreCommonR.string.sync_after_play_desc)
            pluralStringResource(
                AppR.plurals.sync_every_minutes_desc,
                intervalMinutes,
                intervalMinutes
            )
        }
    }
}

@Composable
private fun PlayHistoryModeOption(
    selected: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    MiuixSettingsChoiceRow(
        title = title,
        subtitle = description,
        selected = selected,
        onClick = onClick
    )
}
