package moe.ouom.neriplayer.ui.screen.tab.settings.auth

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.auth/SettingsNeteaseAccounts
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.account.neteaseAccountTitle
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import moe.ouom.neriplayer.ui.component.control.TextButton

/**
 * 网易云多账号列表。
 *
 * 主账号排在最前；点击账号行切换当前账号，行尾提供「设为主账号」与「移除」操作。
 * [onAddAccount] 打开登录面板以添加下一个账号。
 */
@Composable
internal fun SettingsNeteaseAccountsSection(
    accounts: List<NeteaseAccount>,
    activeAccountId: String?,
    onAddAccount: () -> Unit,
    onSwitch: (String) -> Unit,
    onSetPrimary: (String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ordered = accounts.sortedByDescending { it.isPrimary }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(CoreCommonR.string.settings_netease_accounts),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
        ordered.forEach { account ->
            SettingsNeteaseAccountRow(
                account = account,
                isActive = account.accountId == activeAccountId,
                onSwitch = { onSwitch(account.accountId) },
                onSetPrimary = { onSetPrimary(account.accountId) },
                onRemove = { onRemove(account.accountId) }
            )
        }
        SettingsNeteaseAddAccountRow(onAddAccount)
    }
}

@Composable
private fun SettingsNeteaseAccountRow(
    account: NeteaseAccount,
    isActive: Boolean,
    onSwitch: () -> Unit,
    onSetPrimary: () -> Unit,
    onRemove: () -> Unit
) {
    SettingsAccountCardSurface(
        modifier = Modifier.testTag("settingsNeteaseAccount:${account.accountId.take(8)}"),
        onClick = onSwitch,
        padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            NeteaseAccountAvatar(account)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = neteaseAccountTitle(account),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                NeteaseAccountBadges(account, isActive)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!account.isPrimary) {
                    TextButton(onClick = onSetPrimary, modifier = Modifier.testTag("settingsNeteaseSetPrimary")) {
                        Icon(Icons.Outlined.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(CoreCommonR.string.settings_netease_set_primary),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
                TextButton(onClick = onRemove, modifier = Modifier.testTag("settingsNeteaseRemove")) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(CoreCommonR.string.settings_netease_remove_account),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NeteaseAccountAvatar(account: NeteaseAccount) {
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(22.dp)
        )
        account.avatarUrl?.let { url ->
            AsyncImage(
                model = url,
                contentDescription = stringResource(CoreCommonR.string.settings_account_avatar, neteaseAccountTitle(account)),
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(40.dp).clip(CircleShape)
            )
        }
    }
}

@Composable
private fun NeteaseAccountBadges(account: NeteaseAccount, isActive: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (account.isPrimary) {
            NeteaseAccountBadge(stringResource(CoreCommonR.string.settings_netease_primary_badge))
        }
        if (isActive) {
            NeteaseAccountBadge(stringResource(CoreCommonR.string.settings_netease_current_badge), emphasized = true)
        }
    }
}

@Composable
private fun NeteaseAccountBadge(text: String, emphasized: Boolean = false) {
    val background = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val content = if (emphasized) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(background).padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = content
        )
    }
}

@Composable
private fun SettingsNeteaseAddAccountRow(onAddAccount: () -> Unit) {
    SettingsAccountCardSurface(
        modifier = Modifier.testTag("settingsNeteaseAddAccount"),
        onClick = onAddAccount,
        padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = stringResource(CoreCommonR.string.settings_netease_add_account),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
