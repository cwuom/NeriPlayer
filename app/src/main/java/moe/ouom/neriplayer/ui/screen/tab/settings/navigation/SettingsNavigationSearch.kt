package moe.ouom.neriplayer.ui.screen.tab.settings.navigation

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.navigation/SettingsNavigationSearch
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.focus.singleLineFieldFocus
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassScene
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardPlaces
import moe.ouom.neriplayer.ui.screen.mod.place.ModCards
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsPageGroupCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsHomeGroups
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsSearchEntry
import moe.ouom.neriplayer.ui.screen.tab.settings.page.backTargetPage
import moe.ouom.neriplayer.ui.settings.SettingGlyph
import moe.ouom.neriplayer.ui.settings.SettingGlyphIcon
import moe.ouom.neriplayer.ui.settings.settingGlyphFor
import moe.ouom.neriplayer.ui.settings.settingGlyphForTarget
import moe.ouom.neriplayer.ui.theme.NeriDesign

internal data class PendingSettingsSearchNavigation(
    val page: SettingsPage,
    val targetId: String,
    val requestId: Int
)

internal fun isForwardSettingsPageTransition(
    initialPage: SettingsPage?,
    targetPage: SettingsPage?,
    backTargetOf: (SettingsPage) -> SettingsPage? = SettingsPage::backTargetPage
): Boolean {
    if (targetPage == null) return false
    if (initialPage == null) return true
    if (backTargetOf(targetPage) == initialPage) return true
    if (backTargetOf(initialPage) == targetPage) return false
    return targetPage.ordinal >= initialPage.ordinal
}

internal fun shouldHandoffGlass(isolated: Boolean, transitionRunning: Boolean): Boolean =
    isolated && transitionRunning

internal fun shouldShowActiveGlassScene(
    isolated: Boolean,
    selectedPage: SettingsPage?,
    activePage: SettingsPage?
): Boolean = isolated || selectedPage == activePage

internal fun settingsHomeSelectedPage(page: SettingsPage?): SettingsPage? =
    page?.backTargetPage() ?: page

internal fun LazyListScope.settingsHomePageItems(navigation: SettingsNavigationState) {
    settingsHomeSearchFieldItem(navigation)
    settingsHomeSearchResultsItem(navigation)
    settingsHomePageGroupItems(navigation)
}

private fun LazyListScope.settingsHomeSearchFieldItem(navigation: SettingsNavigationState) {
    item(key = "settings_search_field") {
        SettingsSearchField(
            query = navigation.searchQueryState.value,
            onQueryChange = { navigation.searchQueryState.value = it }
        )
        // 和搜索框放在同一项里，卡片没有内容时不会多出一段空白
        if (navigation.searchQueryState.value.isBlank()) ModCards(ModCardPlaces.SETTINGS, Modifier.padding(top = 16.dp))
    }
}

private fun LazyListScope.settingsHomeSearchResultsItem(navigation: SettingsNavigationState) {
    if (navigation.searchQueryState.value.isBlank()) return
    item(key = "settings_search_results") {
        SettingsSearchResultsCard(
            results = navigation.searchResults,
            onResultClick = navigation::selectSearchResult
        )
    }
}

private fun LazyListScope.settingsHomePageGroupItems(navigation: SettingsNavigationState) {
    SettingsHomeGroups.forEachIndexed { groupIndex, group ->
        item(key = "settings_group_$groupIndex") {
            Column(Modifier.animateItem()) {
                SettingsHomeGroupTitle(stringResource(group.titleRes))
                MiuixSettingsPageGroupCard(
                    pages = group.pages,
                    onPageClick = { page -> navigation.activePage = page },
                    selectedPage = settingsHomeSelectedPage(navigation.activePage)
                )
            }
        }
    }
}

@Composable
private fun SettingsHomeGroupTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier
            .padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = settingsGroupTitleColor
    )
}

private val settingsGroupTitleColor: Color
    @Composable @ReadOnlyComposable
    get() = with(MaterialTheme.colorScheme) { if (NeriDesign.isClean) onSurfaceVariant else primary }

@Composable
internal fun SettingsPageScaffold(
    page: SettingsPage?,
    home: @Composable () -> Unit,
    detail: @Composable (SettingsPage) -> Unit
) {
    if (page == null) home() else detail(page)
}

@Composable
internal fun SettingsPageHost(
    activePage: SettingsPage?,
    splitLayout: Boolean,
    isolateAdvancedGlassTransitions: Boolean,
    backEnabled: Boolean,
    onBack: () -> Unit,
    backTargetOf: (SettingsPage) -> SettingsPage? = SettingsPage::backTargetPage,
    content: @Composable (SettingsPage?) -> Unit
) {
    if (splitLayout) {
        // 分栏详情页的返回手势由 MiuixSettingsScaffold 里的转场处理
        AdvancedGlassScene(active = true) {
            content(activePage)
        }
    } else {
        SettingsStackedPageHost(
            activePage, isolateAdvancedGlassTransitions, backEnabled, onBack, backTargetOf, content
        )
    }
}

@Composable
private fun SettingsStackedPageHost(
    activePage: SettingsPage?,
    isolateAdvancedGlassTransitions: Boolean,
    backEnabled: Boolean,
    onBack: () -> Unit,
    backTargetOf: (SettingsPage) -> SettingsPage?,
    content: @Composable (SettingsPage?) -> Unit
) {
    if (shouldUseTabletSettingsTransitions(LocalConfiguration.current.smallestScreenWidthDp)) {
        SettingsPageTransitionHost(
            activePage = activePage,
            isolateAdvancedGlassTransitions = isolateAdvancedGlassTransitions,
            backEnabled = backEnabled,
            onBack = onBack,
            backTargetOf = backTargetOf,
            content = content
        )
    } else {
        PhoneSettingsPageTransitionHost(
            activePage = activePage,
            isolateAdvancedGlassTransitions = isolateAdvancedGlassTransitions,
            backEnabled = backEnabled,
            onBack = onBack,
            backTargetOf = backTargetOf,
            content = content
        )
    }
}

@Composable
internal fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val shape = RoundedCornerShape(16.dp)

    AdvancedGlassSurface(
        role = AdvancedGlassRole.SettingsSection,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        shape = shape,
        fallbackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.62f),
        tintColor = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f).singleLineFieldFocus(),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { focusManager.clearFocus() }
                ),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isBlank()) {
                            Text(
                                text = stringResource(CoreCommonR.string.settings_search_hint),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        innerTextField()
                    }
                }
            )
            if (query.length > 0) {
                IconButton(onClick = {
                    onQueryChange("")
                    focusManager.clearFocus()
                }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(CoreCommonR.string.settings_search_clear_query))
                }
            }
        }
    }
}

@Composable
internal fun SettingsSearchResultsCard(
    results: List<SettingsSearchEntry>,
    onResultClick: (SettingsSearchEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    MiuixSettingsSectionCard(modifier = modifier) {
        Text(
            stringResource(CoreCommonR.string.settings_search_results_title),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleSmall
        )
        if (results.isEmpty()) {
            Text(
                text = stringResource(CoreCommonR.string.settings_search_empty),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            results.forEach { entry ->
                SettingsSearchResultRow(
                    entry = entry,
                    onClick = { onResultClick(entry) }
                )
            }
        }
    }
}

@Composable
private fun SettingsSearchResultRow(
    entry: SettingsSearchEntry,
    onClick: () -> Unit
) {
    ListItem(
        modifier = Modifier.settingsItemClickable(onClick = onClick),
        leadingContent = { SettingsSearchResultIcon(entry) },
        headlineContent = { Text(entry.title) },
        supportingContent = {
            val parent = entry.page.backTargetPage()
            val pageTitle = stringResource(entry.page.titleRes)
            Text(if (parent == null) pageTitle else "${stringResource(parent.titleRes)} → $pageTitle")
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

private fun settingsSearchResultGlyph(entry: SettingsSearchEntry): SettingGlyph? =
    settingGlyphForTarget(entry.targetId) ?: settingGlyphFor(entry.id.substringAfter(':'))

@Composable
private fun SettingsSearchResultIcon(entry: SettingsSearchEntry) {
    if (NeriDesign.isClean) {
        SettingsSearchResultCleanIcon(entry)
    } else {
        SettingsSearchResultPageIcon(entry.page)
    }
}

@Composable
private fun SettingsSearchResultCleanIcon(entry: SettingsSearchEntry) {
    val glyph = settingsSearchResultGlyph(entry)
    if (glyph != null) {
        SettingGlyphIcon(glyph)
    } else {
        SettingsSearchResultPageIcon(entry.page)
    }
}

@Composable
private fun SettingsSearchResultPageIcon(page: SettingsPage) {
    Icon(
        imageVector = page.icon,
        contentDescription = null,
        modifier = Modifier.size(24.dp),
        tint = MaterialTheme.colorScheme.onSurface
    )
}
