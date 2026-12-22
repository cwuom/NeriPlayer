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
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSourceOrder
import moe.ouom.neriplayer.ui.screen.tab.explore.searchSourceLabel
import moe.ouom.neriplayer.ui.screen.tab.explore.storageKey
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.mod.source.MOD_LIBRARY_METHOD
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModSources
import moe.ouom.neriplayer.ui.screen.tab.library.libraryTabDisplayOrder
import moe.ouom.neriplayer.ui.screen.tab.library.libraryTabLabel
import moe.ouom.neriplayer.ui.screen.tab.library.libraryTabOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import sh.calvin.reorderable.ReorderableItem

internal const val LibraryTabOrderSearchTarget = "setting:library_tab_order"
internal const val ExploreSourceOrderSearchTarget = "setting:explore_source_order"

@Composable
internal fun SettingsPersonalizationLibraryCard(
    settingsRepository: SettingsRepository,
    scope: CoroutineScope,
    internationalEnabled: Boolean,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    // null 表示已保存的顺序还没读出来，这时不能拖，否则会以默认顺序为基础覆盖它
    val savedOrder by settingsRepository.libraryTabOrderFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val youtubeEnabled by settingsRepository.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val modsEnabled = rememberModSources(MOD_LIBRARY_METHOD).isNotEmpty()
    val saveOrder: (List<String>) -> Unit = { order ->
        scope.launch {
            try {
                settingsRepository.setLibraryTabOrder(order)
            } catch (error: IOException) {
                NPLogger.e("SettingsLibraryTabOrder", "保存媒体库标签顺序失败", error)
            }
        }
    }
    SettingsLibraryTabOrderCard(
        tabs = remember(internationalEnabled, youtubeEnabled, savedOrder, modsEnabled) {
            libraryTabDisplayOrder(internationalEnabled, youtubeEnabled, savedOrder.orEmpty(), modsEnabled)
        },
        customized = !savedOrder.isNullOrEmpty(),
        reorderEnabled = savedOrder != null,
        onReorder = { reordered ->
            libraryTabOrderAfterReorder(internationalEnabled, savedOrder, reordered)?.let(saveOrder)
        },
        onReset = { saveOrder(emptyList()) },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished
    )
}

@Composable
internal fun SettingsLibraryTabOrderCard(
    tabs: List<LibraryTab>,
    customized: Boolean,
    onReorder: (List<LibraryTab>) -> Unit,
    onReset: () -> Unit,
    reorderEnabled: Boolean = true,
    highlightTargetId: String? = null,
    highlightPulse: Int = 0,
    onHighlightFinished: (() -> Unit)? = null
) {
    SettingsTabOrderCard(
        title = stringResource(CoreCommonR.string.settings_library_tab_order),
        description = stringResource(CoreCommonR.string.settings_library_tab_order_desc),
        keys = tabs.map { it.storageKey },
        label = { key -> libraryTabLabel(tabs.first { it.storageKey == key }) },
        onReorder = { keys -> onReorder(keys.mapNotNull { key -> tabs.firstOrNull { it.storageKey == key } }) },
        reorderEnabled = reorderEnabled,
        onReset = onReset.takeIf { customized },
        titleModifier = Modifier.settingsHighlightTarget(
            targetId = LibraryTabOrderSearchTarget,
            highlightTargetId = highlightTargetId,
            highlightPulse = highlightPulse,
            onHighlightFinished = onHighlightFinished
        )
    )
}

/** 探索页来源的顺序。在探索页长按拖动保存的是同一份 */
@Composable
internal fun SettingsPersonalizationExploreCard(
    scope: CoroutineScope,
    internationalEnabled: Boolean,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val order = rememberExploreSourceOrder(internationalEnabled)
    SettingsTabOrderCard(
        title = stringResource(CoreCommonR.string.settings_explore_source_order),
        description = stringResource(CoreCommonR.string.settings_explore_source_order_desc),
        keys = order.sources.map { it.storageKey },
        label = { key -> searchSourceLabel(order.sources.first { it.storageKey == key }) },
        onReorder = { keys ->
            scope.launch { order.save(keys.mapNotNull { key -> order.sources.firstOrNull { it.storageKey == key } }) }
        },
        reorderEnabled = order.loaded,
        onReset = { scope.launch { order.reset() }; Unit }.takeIf { order.customized },
        titleModifier = Modifier.settingsHighlightTarget(
            targetId = ExploreSourceOrderSearchTarget,
            highlightTargetId = highlightTargetId,
            highlightPulse = highlightPulse,
            onHighlightFinished = onHighlightFinished
        )
    )
}

/** 一张可以拖动排序的卡片。[onReset] 为 null 表示还是默认顺序，不显示恢复按钮 */
@Composable
private fun SettingsTabOrderCard(
    title: String,
    description: String,
    keys: List<String>,
    label: @Composable (String) -> String,
    onReorder: (List<String>) -> Unit,
    reorderEnabled: Boolean,
    onReset: (() -> Unit)?,
    titleModifier: Modifier
) {
    PersonalizationCardContainer {
        MiuixSettingsSectionIntro(title = title, description = description, modifier = titleModifier)
        HomeReorderableColumn(items = keys, onReorder = onReorder) { index, key, isDragging ->
            val name = label(key)
            ReorderableItem {
                ReorderDragLift(isDragging) {
                    ListItem(
                        leadingContent = {
                            HomeReorderHandleIcon(name, keys, index, onReorder, enabled = reorderEnabled)
                        },
                        headlineContent = { Text(name) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
        }
        if (onReset != null) {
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
