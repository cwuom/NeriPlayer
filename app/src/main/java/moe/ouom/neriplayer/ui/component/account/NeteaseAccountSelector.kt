package moe.ouom.neriplayer.ui.component.account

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component.account/NeteaseAccountSelector
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 界面显示用的账号名：优先昵称，缺失时按当前语言格式化账号编号 */
@Composable
internal fun neteaseAccountTitle(account: NeteaseAccount): String {
    val nickname = account.nickname?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    if (nickname != null) return nickname
    val userId = account.userId?.takeIf { it > 0L }
    return if (userId != null) {
        stringResource(CoreCommonR.string.settings_netease_account_fallback, userId)
    } else {
        stringResource(CoreCommonR.string.settings_netease_accounts)
    }
}

/**
 * 网易云多账号选择器（胶囊形）。
 *
 * 有多个账号时展示，点击某个账号切换到它；当前账号高亮。切换后下游观察 cookieFlow
 * 的界面（漫游、媒体库、每日推荐等）会自动刷新到新账号。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NeteaseAccountSelectorChips(
    modifier: Modifier = Modifier,
    idleContainer: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    idleContent: Color = MaterialTheme.colorScheme.onSurface
) {
    val scope = rememberCoroutineScope()
    val accounts by AppContainer.neteaseCookieRepo.accountsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeId by AppContainer.neteaseCookieRepo.activeAccountIdFlow.collectAsStateWithLifecycle(initialValue = null)
    if (accounts.size <= 1) return
    FlowRow(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        accounts.forEach { account ->
            NeteaseAccountSelectorChip(
                account = account,
                active = account.accountId == activeId,
                idleContainer = idleContainer,
                idleContent = idleContent,
                onClick = {
                    val accountId = account.accountId
                    // 切换账号会同步落盘整份账号集合，放到 IO 线程避免卡住界面
                    scope.launch(Dispatchers.IO) {
                        AppContainer.neteaseCookieRepo.switchAccount(accountId)
                    }
                }
            )
        }
    }
}

@Composable
private fun NeteaseAccountSelectorChip(
    account: NeteaseAccount,
    active: Boolean,
    idleContainer: Color,
    idleContent: Color,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val content = if (active) colors.onPrimary else idleContent
    Row(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(NeriDesign.tokens.chipShape)
            .background(if (active) colors.primary else idleContainer)
            .clickable(
                onClickLabel = stringResource(CoreCommonR.string.settings_netease_switch_account),
                role = Role.RadioButton,
                onClick = onClick
            )
            .semantics { selected = active }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (active) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = neteaseAccountTitle(account),
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = if (active) 4.dp else 0.dp)
        )
    }
}
