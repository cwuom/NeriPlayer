package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationLibraryCard
 * Created: 2026/12/04
 */

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.libraryTabDisplayOrder
import moe.ouom.neriplayer.ui.screen.tab.library.libraryTabOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.tab.library.rememberSignedOutLibraryTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import sh.calvin.reorderable.ReorderableItem

internal const val LibraryTabOrderSearchTarget = "setting:library_tab_order"

@Composable
internal fun SettingsPersonalizationLibraryCard(
    settingsRepository: SettingsRepository,
    scope: CoroutineScope,
    internationalEnabled: Boolean
) {
    // null 表示已保存的顺序还没读出来，这时不能拖，否则会以默认顺序为基础覆盖它
    val savedOrder by settingsRepository.libraryTabOrderFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val youtubeEnabled by settingsRepository.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val saveOrder: (List<String>) -> Unit = { order ->
        scope.launch {
            try {
                settingsRepository.setLibraryTabOrder(order)
            } catch (error: IOException) {
                NPLogger.e("SettingsLibraryTabOrder", "保存媒体库标签顺序失败", error)
            }
        }
    }
    val signedOutTabs by rememberSignedOutLibraryTabs()
    SettingsLibraryTabOrderCard(
        tabs = remember(internationalEnabled, youtubeEnabled, savedOrder, signedOutTabs) {
            libraryTabDisplayOrder(
                internationalEnabled, youtubeEnabled, savedOrder.orEmpty(), signedOutTabs.orEmpty()
            )
        },
        customized = !savedOrder.isNullOrEmpty(),
        reorderEnabled = savedOrder != null && signedOutTabs != null,
        onReorder = { reordered ->
            libraryTabOrderAfterReorder(internationalEnabled, savedOrder, reordered)?.let(saveOrder)
        },
        onReset = { saveOrder(emptyList()) }
    )
}

@Composable
internal fun SettingsLibraryTabOrderCard(
    tabs: List<LibraryTab>,
    customized: Boolean,
    onReorder: (List<LibraryTab>) -> Unit,
    onReset: () -> Unit,
    reorderEnabled: Boolean = true
) {
    val keys = tabs.map { it.storageKey }
    val reorderKeys: (List<String>) -> Unit = { reorderedKeys ->
        onReorder(reorderedKeys.mapNotNull { key -> tabs.firstOrNull { it.storageKey == key } })
    }
    Column(Modifier.fillMaxWidth()) {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_library_tab_order),
            description = stringResource(CoreCommonR.string.settings_library_tab_order_desc),
            modifier = Modifier.settingsHighlightTarget(LibraryTabOrderSearchTarget)
        )
        HomeReorderableColumn(items = keys, onReorder = reorderKeys) { index, key, isDragging ->
            val title = stringResource(tabs.first { it.storageKey == key }.labelResId)
            ReorderableItem {
                ReorderDragLift(isDragging) {
                    ListItem(
                        leadingContent = {
                            HomeReorderHandleIcon(title, keys, index, reorderKeys, enabled = reorderEnabled)
                        },
                        headlineContent = { Text(title) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
        }
        if (customized) {
            HapticTextButton(
                onClick = onReset,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
            ) {
                Text(stringResource(CoreCommonR.string.settings_library_tab_order_reset))
            }
        }
    }
}
