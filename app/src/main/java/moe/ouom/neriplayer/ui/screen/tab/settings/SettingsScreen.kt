package moe.ouom.neriplayer.ui.screen.tab.settings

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings/SettingsScreen
 * Created: 2025/8/8
 */

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.screen.mod.ModOverlays
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.EnforceNowPlayingBackgroundExclusion
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.NowPlayingBackgroundExclusionPort
import moe.ouom.neriplayer.ui.screen.tab.settings.component.ThemeModeActionButton
import moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat.HeartbeatDislikeOverlays
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsHomeShortcutEffect
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsNavigationState
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsPageHost
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsPageScaffold
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.rememberSettingsNavigationState
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.settingsHomePageItems
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.shouldShowSettingsDetailHeader
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsHeader
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsHomeScaffold
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsResponsiveDetailScaffold
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.settingsStorageProcessingItem
import moe.ouom.neriplayer.ui.settings.LocalSettingsHighlight
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostBindings
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostEnvironment
import moe.ouom.neriplayer.ui.theme.NeriDesign

@Composable
@NonRestartableComposable
internal fun SettingsScreen(
    listState: LazyListState,
    bindings: AppSettingsHostBindings,
    isActive: Boolean,
    onNavigateToDownloadManager: () -> Unit,
    reselectRequests: MainTabReselectRequests?
) {
    val appearance = bindings.state.appearance
    val environment = bindings.environment
    EnforceBackgroundExclusion(bindings)
    val navigation = rememberSettingsNavigationState(
        listState = listState,
        dynamicColor = appearance.theme.dynamicColorEnabled,
        mobileDataFollowDefaultAudioQuality =
            bindings.state.playback.defaultAudioQuality.mobileDataFollowDefaultAudioQuality,
        backgroundImageUri = appearance.visualBackground.backgroundImageUri,
        internationalEnabled = bindings.state.other.internationalizationEnabled,
        reselectRequests = reselectRequests
    )
    SettingsHomeShortcutEffect(navigation, environment)
    val pages = rememberSettingsDetailPages(bindings, navigation, isActive, onNavigateToDownloadManager)
    val onBack = { navigation.navigateBackFromPage(environment.onReturnFromShortcut) }

    ProvideSettingsPageLocals(navigation) {
        SettingsPageHost(
            activePage = navigation.activePage,
            splitLayout = navigation.splitLayout,
            isolateAdvancedGlassTransitions = LocalAdvancedGlassController.current.isEnabled,
            backEnabled = navigation.canNavigateBack,
            onBack = onBack,
            backTargetOf = navigation.backTargetOf
        ) { requestedPage ->
            SettingsPageScaffold(
                page = requestedPage,
                home = { SettingsHome(navigation, environment) },
                detail = { page -> SettingsDetail(page, navigation, environment, pages, onBack) }
            )
        }
    }
    SettingsScreenDialogs(bindings, pages)
}

@Composable
private fun EnforceBackgroundExclusion(bindings: AppSettingsHostBindings) {
    val visual = bindings.state.appearance.nowPlayingVisual
    EnforceNowPlayingBackgroundExclusion(
        NowPlayingBackgroundExclusionPort(
            coverBlurEnabled = visual.nowPlayingCoverBlurBackgroundEnabled,
            dynamicEnabled = visual.nowPlayingDynamicBackgroundEnabled,
            reactiveEnabled = visual.nowPlayingAudioReactiveEnabled,
            onDynamicChange = bindings.appearanceActions.onNowPlayingDynamicBackgroundEnabledChange,
            onReactiveChange = bindings.appearanceActions.onNowPlayingAudioReactiveEnabledChange
        )
    )
}

/** What any row can reach without being handed it: page links and the row a search result points at. */
@Composable
private fun ProvideSettingsPageLocals(navigation: SettingsNavigationState, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalSettingsPageNavigator provides navigation.openPage,
        LocalSettingsHighlight provides navigation.highlight(),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
private fun SettingsHome(navigation: SettingsNavigationState, environment: AppSettingsHostEnvironment) {
    MiuixSettingsHomeScaffold(
        listState = navigation.homeListState,
        topAppBarState = navigation.homeTopAppBarState,
        title = { SettingsHomeTitle(environment) },
        content = settingsHomeContent(navigation)
    )
}

@Composable
private fun SettingsHomeTitle(environment: AppSettingsHostEnvironment) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(stringResource(CoreCommonR.string.settings_title))
        ThemeModeActionButton(
            isDarkTheme = environment.isDarkTheme,
            onToggleRequest = environment.onThemeToggleRequest
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
@NonRestartableComposable
private fun SettingsDetail(
    page: SettingsPage,
    navigation: SettingsNavigationState,
    environment: AppSettingsHostEnvironment,
    pages: SettingsDetailPages,
    onBack: () -> Unit
) {
    val content = settingsDetailContent(pages, NeriDesign.isClean)
    MiuixSettingsResponsiveDetailScaffold(
        title = stringResource(page.titleRes),
        onBack = onBack,
        listState = navigation.detailListStates.getValue(page),
        topAppBarState = navigation.detailTopAppBarStates.getValue(page),
        splitLayout = navigation.splitLayout,
        showSplitDetailBackButton = navigation.showSplitDetailBackButton,
        selectedPage = page,
        homeListState = navigation.homeListState,
        homeTopAppBarState = navigation.homeTopAppBarState,
        homeTitle = { SettingsHomeTitle(environment) },
        homeContent = settingsHomeContent(navigation),
        detailContent = content,
        detailListStates = navigation.detailListStates,
        detailTopAppBarStates = navigation.detailTopAppBarStates,
        // 名单页多选时的操作条与面板画在详情区外层，不随列表滚动
        overlay = { shown ->
            HeartbeatDislikeOverlays(
                pages.heartbeat, shown == SettingsPage.HeartbeatDislike, Modifier.align(Alignment.BottomCenter)
            )
            ModOverlays(pages.mods, shown)
        },
        backTargetOf = navigation.backTargetOf
    ) {
        content(page)
    }
}

private fun settingsHomeContent(navigation: SettingsNavigationState): LazyListScope.() -> Unit = {
    settingsHomePageItems(navigation)
}

private fun settingsDetailContent(
    pages: SettingsDetailPages,
    cleanStyle: Boolean
): LazyListScope.(SettingsPage) -> Unit = { selected ->
    settingsDetailHeaderItem(selected, cleanStyle)
    settingsStorageProcessingItem(selected, pages.downloadDirectory)
    settingsDetailPageItems(selected, pages)
}

private fun LazyListScope.settingsDetailHeaderItem(page: SettingsPage, cleanStyle: Boolean) {
    if (!shouldShowSettingsDetailHeader(page, cleanStyle)) return
    item(key = "${page.name}:header") {
        MiuixSettingsHeader(
            icon = page.icon,
            title = stringResource(page.titleRes),
            description = stringResource(page.descriptionRes),
            page = page,
            modifier = Modifier.animateItem().settingsHighlightTarget("page:${page.name}")
        )
    }
}
