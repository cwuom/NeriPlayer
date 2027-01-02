package moe.ouom.neriplayer.ui.component.playback.roaming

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
 * File: moe.ouom.neriplayer.ui.component.playback.roaming/NeteaseRoamingSheet
 * Created: 2026/12/16
 */

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.roaming.NeteaseRoamingState
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingGroup
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes
import moe.ouom.neriplayer.ui.component.account.NeteaseAccountSelectorChips
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

private val RoamingSheetGroups = listOf(
    NeteaseRoamingGroup.SCENE to CoreCommonR.string.roaming_group_scene,
    NeteaseRoamingGroup.MOOD to CoreCommonR.string.roaming_group_mood,
    NeteaseRoamingGroup.GENRE to CoreCommonR.string.roaming_group_genre,
    NeteaseRoamingGroup.LANGUAGE to CoreCommonR.string.roaming_group_language
)

/**
 * 私人漫游的模式选择面板，首页卡片和播放页共用。
 *
 * 顶部三张卡是推荐策略，下面按场景 / 情绪 / 曲风 / 语种分组；点任何一项立刻开播。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NeteaseRoamingSheet(
    state: NeteaseRoamingState,
    onSelect: (NeteaseRoamingMode) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val scrollState = rememberScrollState()
    val accounts by AppContainer.neteaseCookieRepo.accountsFlow
        .collectAsStateWithLifecycle(initialValue = emptyList())
    // 首页各标签页有自己的返回事件作用域，原生 ModalBottomSheet 在里面收不到返回键
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard { scrollState.value == 0 }
                .verticalScroll(scrollState)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
        ) {
            RoamingSheetHeader(active = state.mode != null, onStop = onStop)
            Spacer(Modifier.height(16.dp))
            if (accounts.size > 1) {
                NeteaseAccountSelectorChips()
                Spacer(Modifier.height(16.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NeteaseRoamingModes.inGroup(NeteaseRoamingGroup.MODE).forEach { mode ->
                    RoamingStrategyCard(
                        mode = mode,
                        selected = state.mode == mode,
                        onClick = { onSelect(mode) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            RoamingSheetGroups.forEach { (group, labelRes) ->
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 22.dp, bottom = 10.dp)
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    NeteaseRoamingModes.inGroup(group).forEach { mode ->
                        NeteaseRoamingChip(
                            text = stringResource(neteaseRoamingModeTitleRes(mode)),
                            selected = state.mode == mode,
                            onClick = { onSelect(mode) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RoamingSheetHeader(active: Boolean, onStop: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(CoreCommonR.string.home_netease_private_fm),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = stringResource(CoreCommonR.string.roaming_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (active) {
            HapticTextButton(onClick = onStop) {
                Text(stringResource(CoreCommonR.string.roaming_stop))
            }
        }
    }
}

@Composable
private fun RoamingStrategyCard(
    mode: NeteaseRoamingMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val content = if (selected) colors.onPrimaryContainer else colors.onSurface
    Column(
        modifier = modifier
            .clip(if (NeriDesign.isClean) NeriDesign.tokens.cardShape else neriRoundedShape(20.dp))
            .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp, vertical = 14.dp)
    ) {
        Icon(
            imageVector = roamingStrategyIcon(mode),
            contentDescription = null,
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(neteaseRoamingModeTitleRes(mode)),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(roamingStrategyDescriptionRes(mode)),
            style = MaterialTheme.typography.bodySmall,
            color = content.copy(alpha = 0.72f),
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

/** 漫游模式胶囊；[idleContainer] / [idleContent] 让它既能放在面板里，也能放在首页的渐变卡片上 */
@Composable
internal fun NeteaseRoamingChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    idleContainer: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    idleContent: Color = MaterialTheme.colorScheme.onSurface,
    trailingIcon: ImageVector? = null
) {
    val colors = MaterialTheme.colorScheme
    val content = if (selected) colors.onPrimary else idleContent
    Row(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(NeriDesign.tokens.chipShape)
            .background(if (selected) colors.primary else idleContainer)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1
        )
        if (trailingIcon != null) {
            Box(Modifier.padding(start = 2.dp)) {
                Icon(trailingIcon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            }
        }
    }
}

private fun roamingStrategyIcon(mode: NeteaseRoamingMode): ImageVector = when (mode) {
    NeteaseRoamingModes.FAMILIAR -> Icons.Outlined.FavoriteBorder
    NeteaseRoamingModes.EXPLORE -> Icons.Outlined.Explore
    else -> Icons.Outlined.AutoAwesome
}

@StringRes
private fun roamingStrategyDescriptionRes(mode: NeteaseRoamingMode): Int = when (mode) {
    NeteaseRoamingModes.FAMILIAR -> CoreCommonR.string.roaming_mode_familiar_desc
    NeteaseRoamingModes.EXPLORE -> CoreCommonR.string.roaming_mode_explore_desc
    else -> CoreCommonR.string.roaming_mode_default_desc
}
