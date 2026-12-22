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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationPageItems
 * Created: 2026/12/04
 */

import androidx.compose.foundation.lazy.LazyListScope
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.route.AppOtherSettingsState
import moe.ouom.neriplayer.ui.settings.route.HomeSectionSettingsActions

internal class SettingsPersonalizationHighlight(
    val targetId: String?,
    val pulse: Int,
    val onFinished: (() -> Unit)?
)

internal class SettingsPersonalizationRepositories(
    val auto: AutoSettingsRepository,
    val settings: SettingsRepository
)

internal fun LazyListScope.settingsPersonalizationPageItems(
    repositories: SettingsPersonalizationRepositories,
    scope: CoroutineScope,
    otherState: AppOtherSettingsState,
    homeStartAvailable: Boolean,
    defaultStartDestinationLabel: String,
    onOpenDefaultStartDestination: () -> Unit,
    homeActions: HomeSectionSettingsActions,
    highlight: SettingsPersonalizationHighlight
) {
    val page = SettingsPage.Personalization.name
    item(key = "$page:card:0") {
        SettingsPersonalizationStartCard(
            autoSettingsRepository = repositories.auto,
            scope = scope,
            defaultStartDestinationLabel = defaultStartDestinationLabel,
            onOpenDefaultStartDestination = onOpenDefaultStartDestination,
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        )
    }
    item(key = "$page:card:1") {
        SettingsPersonalizationHomeCard(
            internationalEnabled = otherState.internationalizationEnabled,
            homeStartAvailable = homeStartAvailable,
            state = otherState.homeCards,
            actions = homeActions,
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        )
    }
    item(key = "$page:card:library") {
        SettingsPersonalizationLibraryCard(
            settingsRepository = repositories.settings,
            scope = scope,
            internationalEnabled = otherState.internationalizationEnabled,
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        )
    }
    item(key = "$page:card:explore") {
        SettingsPersonalizationExploreCard(
            scope = scope,
            internationalEnabled = otherState.internationalizationEnabled,
            highlightTargetId = highlight.targetId,
            highlightPulse = highlight.pulse,
            onHighlightFinished = highlight.onFinished
        )
    }
}
