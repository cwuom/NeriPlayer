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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card/SyncMessagesCard
 */

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncUiState
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncUiState

@Composable
internal fun SyncMessagesCard(
    githubState: GitHubSyncUiState,
    webDavState: WebDavSyncUiState,
    onClearGitHubMessages: () -> Unit,
    onClearWebDavMessages: () -> Unit
) {
    MiuixSettingsSectionCard {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_backup_message_section),
            description = stringResource(CoreCommonR.string.settings_backup_message_section_desc)
        )
        githubState.errorMessage?.let { error ->
            SyncMessageCard(
                message = error.asString(),
                isSuccess = false,
                onClose = onClearGitHubMessages
            )
        }

        githubState.successMessage?.let { message ->
            SyncMessageCard(
                message = message.asString(),
                isSuccess = true,
                onClose = onClearGitHubMessages
            )
        }

        webDavState.errorMessage?.let { error ->
            SyncMessageCard(
                message = error.asString(),
                isSuccess = false,
                onClose = onClearWebDavMessages
            )
        }

        webDavState.successMessage?.let { message ->
            SyncMessageCard(
                message = message.asString(),
                isSuccess = true,
                onClose = onClearWebDavMessages
            )
        }
    }
}

@Composable
private fun SyncMessageCard(
    message: String,
    isSuccess: Boolean,
    onClose: () -> Unit
) {
    MiuixSettingsInlineMessage(
        message = message,
        isSuccess = isSuccess,
        modifier = Modifier.padding(horizontal = 8.dp),
        onClose = onClose
    )
}
