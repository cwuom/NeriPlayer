package moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component/NowPlayingBackgroundSettings
 * Updated: 2026/3/23
 */

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.playback.visual.isNowPlayingCoverBlurSupported
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSliderRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.settings.route.AppAppearanceSettingsActions
import moe.ouom.neriplayer.ui.settings.route.AppNowPlayingVisualSettingsState

/** What sits behind the player. A blurred cover and the moving background exclude each other. */
@Composable
internal fun NowPlayingBackgroundSettings(
    state: AppNowPlayingVisualSettingsState,
    actions: AppAppearanceSettingsActions
) {
    val coverBlurAvailable = isNowPlayingCoverBlurSupported()
    val movingAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    LaunchedEffect(coverBlurAvailable, movingAvailable) {
        actions.dropUnsupportedBackgrounds(state, coverBlurAvailable, movingAvailable)
    }
    val moving = resolveMovingBackgroundState(
        apiAvailable = movingAvailable,
        coverBlurEnabled = state.nowPlayingCoverBlurBackgroundEnabled,
        dynamicEnabled = state.nowPlayingDynamicBackgroundEnabled
    )

    SettingSwitchRow(
        key = AutoSettingsKeys.NOWPLAYING_COVER_BLUR_BACKGROUND_ENABLED,
        checked = coverBlurAvailable && state.nowPlayingCoverBlurBackgroundEnabled,
        onCheckedChange = actions.onNowPlayingCoverBlurBackgroundEnabledChange,
        blockedReason = if (coverBlurAvailable) null else stringResource(CoreCommonR.string.settings_android12_required)
    )
    LazyAnimatedVisibility(visible = coverBlurAvailable && state.nowPlayingCoverBlurBackgroundEnabled) {
        CoverBlurSliders(state, actions)
    }
    SettingSwitchRow(
        key = AutoSettingsKeys.NOWPLAYING_DYNAMIC_BACKGROUND_ENABLED,
        checked = moving.dynamicBlockedBy == null && state.nowPlayingDynamicBackgroundEnabled,
        onCheckedChange = actions.onNowPlayingDynamicBackgroundEnabledChange,
        blockedReason = moving.dynamicBlockedBy?.let { stringResource(it) }
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.NOWPLAYING_AUDIO_REACTIVE_ENABLED,
        checked = moving.reactiveBlockedBy == null && state.nowPlayingAudioReactiveEnabled,
        onCheckedChange = actions.onNowPlayingAudioReactiveEnabledChange,
        blockedReason = moving.reactiveBlockedBy?.let { stringResource(it) }
    )
}

/** String resources saying why a switch is off limits, null when it can be used. */
internal data class MovingBackgroundState(val dynamicBlockedBy: Int?, val reactiveBlockedBy: Int?)

internal fun resolveMovingBackgroundState(
    apiAvailable: Boolean,
    coverBlurEnabled: Boolean,
    dynamicEnabled: Boolean
): MovingBackgroundState {
    val blocked = when {
        !apiAvailable -> CoreCommonR.string.settings_android13_required
        coverBlurEnabled -> CoreCommonR.string.settings_nowplaying_disable_cover_blur_required
        else -> null
    }
    val needsDynamic = CoreCommonR.string.settings_nowplaying_dynamic_background_required.takeUnless { dynamicEnabled }
    return MovingBackgroundState(dynamicBlockedBy = blocked, reactiveBlockedBy = blocked ?: needsDynamic)
}

private fun AppAppearanceSettingsActions.dropUnsupportedBackgrounds(
    state: AppNowPlayingVisualSettingsState,
    coverBlurAvailable: Boolean,
    movingAvailable: Boolean
) {
    if (!coverBlurAvailable && state.nowPlayingCoverBlurBackgroundEnabled) {
        onNowPlayingCoverBlurBackgroundEnabledChange(false)
    }
    if (movingAvailable) return
    if (state.nowPlayingDynamicBackgroundEnabled) onNowPlayingDynamicBackgroundEnabledChange(false)
    if (state.nowPlayingAudioReactiveEnabled) onNowPlayingAudioReactiveEnabledChange(false)
}

@Composable
private fun CoverBlurSliders(state: AppNowPlayingVisualSettingsState, actions: AppAppearanceSettingsActions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SettingSliderRow(
            key = AutoSettingsKeys.NOWPLAYING_COVER_BLUR_AMOUNT,
            value = state.nowPlayingCoverBlurAmount.coerceIn(0f, MAX_COVER_BLUR),
            valueText = { current -> stringResource(CoreCommonR.string.settings_nowplaying_cover_blur_value, current) },
            valueRange = 0f..MAX_COVER_BLUR,
            steps = (MAX_COVER_BLUR / COVER_BLUR_STEP).toInt() - 1,
            snapStep = COVER_BLUR_STEP,
            onValueCommitted = { actions.onNowPlayingCoverBlurAmountChange(it.coerceIn(0f, MAX_COVER_BLUR)) }
        )
        SettingSliderRow(
            key = AutoSettingsKeys.NOWPLAYING_COVER_BLUR_DARKEN,
            value = state.nowPlayingCoverBlurDarken.coerceIn(0f, MAX_COVER_DARKEN),
            valueText = { current ->
                stringResource(CoreCommonR.string.settings_nowplaying_cover_blur_darken_value, current)
            },
            valueRange = 0f..MAX_COVER_DARKEN,
            steps = 15,
            onValueCommitted = { actions.onNowPlayingCoverBlurDarkenChange(it.coerceIn(0f, MAX_COVER_DARKEN)) }
        )
    }
}

private const val MAX_COVER_BLUR = 500f
private const val COVER_BLUR_STEP = 5f
private const val MAX_COVER_DARKEN = 0.8f
