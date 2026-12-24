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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/LocalBackupCard
 */

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInCubic
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.BackupRestoreUiState
import moe.ouom.neriplayer.ui.viewmodel.ConfigTransferUiState

/** 歌单与配置的本地导入导出，结果提示留在同一张卡片里 */
@Composable
internal fun LocalBackupCard(
    currentPlaylistCount: Int,
    backupRestoreUiState: BackupRestoreUiState,
    configTransferUiState: ConfigTransferUiState,
    onExportClick: () -> Unit,
    onImportClick: () -> Unit,
    onExportConfigClick: () -> Unit,
    onImportConfigClick: () -> Unit,
    onClearExportStatus: () -> Unit,
    onClearImportStatus: () -> Unit,
    onClearConfigExportStatus: () -> Unit,
    onClearConfigImportStatus: () -> Unit
) {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_backup_local_section),
            description = stringResource(CoreCommonR.string.settings_backup_local_section_desc)
        )
        if (NeriDesign.isClean) {
            CleanLocalBackupActions(
                currentPlaylistCount = currentPlaylistCount,
                configTransferUiState = configTransferUiState,
                onExportClick = onExportClick,
                onImportClick = onImportClick,
                onExportConfigClick = onExportConfigClick,
                onImportConfigClick = onImportConfigClick
            )
        } else {
            LocalBackupActionRows(
                currentPlaylistCount = currentPlaylistCount,
                configTransferUiState = configTransferUiState,
                onExportClick = onExportClick,
                onImportClick = onImportClick,
                onExportConfigClick = onExportConfigClick,
                onImportConfigClick = onImportConfigClick
            )
        }

        backupRestoreUiState.exportProgress?.let { progress ->
            ProgressStatusItem(
                title = stringResource(CoreCommonR.string.playlist_export_progress),
                message = progress.asString()
            )
        }
        backupRestoreUiState.importProgress?.let { progress ->
            ProgressStatusItem(
                title = stringResource(CoreCommonR.string.playlist_import_progress),
                message = progress.asString()
            )
        }
        configTransferUiState.exportProgress?.let { progress ->
            ProgressStatusItem(
                title = stringResource(CoreCommonR.string.settings_config_export_progress),
                message = progress.asString()
            )
        }
        configTransferUiState.importProgress?.let { progress ->
            ProgressStatusItem(
                title = stringResource(CoreCommonR.string.settings_config_import_progress),
                message = progress.asString()
            )
        }

        LocalBackupResultMessages(
            backupRestoreUiState = backupRestoreUiState,
            configTransferUiState = configTransferUiState,
            onClearExportStatus = onClearExportStatus,
            onClearImportStatus = onClearImportStatus,
            onClearConfigExportStatus = onClearConfigExportStatus,
            onClearConfigImportStatus = onClearConfigImportStatus
        )
    }
}

@Composable
private fun LocalBackupResultMessages(
    backupRestoreUiState: BackupRestoreUiState,
    configTransferUiState: ConfigTransferUiState,
    onClearExportStatus: () -> Unit,
    onClearImportStatus: () -> Unit,
    onClearConfigExportStatus: () -> Unit,
    onClearConfigImportStatus: () -> Unit
) {
    AnimatedVisibility(
        visible = backupRestoreUiState.lastExportMessage != null,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)
        ) + fadeIn(animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(durationMillis = 250, easing = EaseInCubic)
        ) + fadeOut(animationSpec = tween(durationMillis = 250, easing = EaseInCubic))
    ) {
        backupRestoreUiState.lastExportMessage?.let { message ->
            ResultStatusCard(
                title = if (backupRestoreUiState.lastExportSuccess == true) {
                    stringResource(CoreCommonR.string.settings_export_success)
                } else {
                    stringResource(CoreCommonR.string.settings_export_failed)
                },
                message = message.asString(),
                isSuccess = backupRestoreUiState.lastExportSuccess == true,
                onClose = onClearExportStatus
            )
        }
    }

    AnimatedVisibility(
        visible = backupRestoreUiState.lastImportMessage != null,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)
        ) + fadeIn(animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(durationMillis = 250, easing = EaseInCubic)
        ) + fadeOut(animationSpec = tween(durationMillis = 250, easing = EaseInCubic))
    ) {
        backupRestoreUiState.lastImportMessage?.let { message ->
            ResultStatusCard(
                title = if (backupRestoreUiState.lastImportSuccess == true) {
                    stringResource(CoreCommonR.string.settings_import_success)
                } else {
                    stringResource(CoreCommonR.string.settings_import_failed)
                },
                message = message.asString(),
                isSuccess = backupRestoreUiState.lastImportSuccess == true,
                onClose = onClearImportStatus
            )
        }
    }

    AnimatedVisibility(
        visible = configTransferUiState.lastExportMessage != null,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)
        ) + fadeIn(animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(durationMillis = 250, easing = EaseInCubic)
        ) + fadeOut(animationSpec = tween(durationMillis = 250, easing = EaseInCubic))
    ) {
        configTransferUiState.lastExportMessage?.let { message ->
            ResultStatusCard(
                title = if (configTransferUiState.lastExportSuccess == true) {
                    stringResource(CoreCommonR.string.settings_config_export_success)
                } else {
                    stringResource(CoreCommonR.string.settings_config_export_failed)
                },
                message = message.asString(),
                isSuccess = configTransferUiState.lastExportSuccess == true,
                onClose = onClearConfigExportStatus
            )
        }
    }

    AnimatedVisibility(
        visible = configTransferUiState.lastImportMessage != null,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)
        ) + fadeIn(animationSpec = tween(durationMillis = 300, easing = EaseOutCubic)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(durationMillis = 250, easing = EaseInCubic)
        ) + fadeOut(animationSpec = tween(durationMillis = 250, easing = EaseInCubic))
    ) {
        configTransferUiState.lastImportMessage?.let { message ->
            ResultStatusCard(
                title = if (configTransferUiState.lastImportSuccess == true) {
                    stringResource(CoreCommonR.string.settings_config_import_success)
                } else {
                    stringResource(CoreCommonR.string.settings_config_import_failed)
                },
                message = message.asString(),
                isSuccess = configTransferUiState.lastImportSuccess == true,
                onClose = onClearConfigImportStatus
            )
        }
    }
}

@Composable
private fun ProgressStatusItem(title: String, message: String) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(message) },
        trailingContent = {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun ResultStatusCard(
    title: String,
    message: String,
    isSuccess: Boolean,
    onClose: () -> Unit
) {
    val resolvedMessage = buildString {
        append(title)
        if (message.isNotBlank()) {
            append('\n')
            append(message)
        }
    }
    MiuixSettingsInlineMessage(
        message = resolvedMessage,
        isSuccess = isSuccess,
        modifier = Modifier.padding(horizontal = 8.dp),
        onClose = onClose
    )
}
