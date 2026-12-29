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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component/AdvancedGlassSettings
 * Updated: 2026/3/23
 */

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.settings.appearance.ENHANCED_ADVANCED_BLUR_RADIUS_STEP_DP
import moe.ouom.neriplayer.data.settings.appearance.EnhancedAdvancedBlurPreference
import moe.ouom.neriplayer.data.settings.appearance.MAX_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.data.settings.appearance.MIN_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.data.settings.appearance.canBeSelectedWhen
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.effect.glass.ADVANCED_GLASS_MIN_SDK
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.shouldShowAdvancedBlurSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSliderRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.settings.route.AppAppearanceSettingsActions
import moe.ouom.neriplayer.ui.settings.route.AppVisualBlurSettingsState
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** Everything that decides how glass surfaces look; what a device cannot draw is hidden or greyed out. */
@Composable
internal fun AdvancedGlassSettings(state: AppVisualBlurSettingsState, actions: AppAppearanceSettingsActions) {
    val available = Build.VERSION.SDK_INT >= ADVANCED_GLASS_MIN_SDK
    LaunchedEffect(available) {
        if (!available && state.advancedBlurEnabled) actions.onAdvancedBlurEnabledChange(false)
    }
    SettingSwitchRow(
        key = AutoSettingsKeys.ADVANCED_BLUR_ENABLED,
        checked = available && state.advancedBlurEnabled,
        onCheckedChange = actions.onAdvancedBlurEnabledChange,
        blockedReason = if (available) null else stringResource(CoreCommonR.string.settings_android13_required)
    )
    LazyAnimatedVisibility(
        visible = shouldShowAdvancedBlurSettings(Build.VERSION.SDK_INT, state.advancedBlurEnabled)
    ) {
        Column(Modifier.fillMaxWidth()) {
            LiquidGlassSettingItem()
            BlurAmountSettingItem(
                amountDp = state.enhancedAdvancedBlurRadiusDp,
                onAmountDpChange = actions.onEnhancedAdvancedBlurRadiusDpChange
            )
            AdvancedBlurQualitySettingItem(
                quality = state.advancedBlurQuality,
                enhancedAdvancedBlurEnabled = state.enhancedAdvancedBlurEnabled,
                onQualityChange = actions.onAdvancedBlurQualityChange
            )
        }
    }
    EnhancedAdvancedBlurSettingItem(
        sdkInt = Build.VERSION.SDK_INT,
        advancedBlurEnabled = state.advancedBlurEnabled,
        enhancedAdvancedBlurEnabled = state.enhancedAdvancedBlurEnabled,
        onEnhancedAdvancedBlurEnabledChange = actions.onEnhancedAdvancedBlurEnabledChange
    )
}

@Composable
internal fun EnhancedAdvancedBlurSettingItem(
    sdkInt: Int,
    advancedBlurEnabled: Boolean,
    enhancedAdvancedBlurEnabled: Boolean,
    onEnhancedAdvancedBlurEnabledChange: (Boolean) -> Unit
) {
    var showBackgroundImageHint by remember { mutableStateOf(false) }
    val updateEnabled: (Boolean) -> Unit = { enabled ->
        onEnhancedAdvancedBlurEnabledChange(enabled)
        if (enabled && !enhancedAdvancedBlurEnabled) {
            showBackgroundImageHint = true
        }
    }

    LazyAnimatedVisibility(
        visible = shouldShowAdvancedBlurSettings(
            sdkInt = sdkInt,
            advancedBlurEnabled = advancedBlurEnabled
        )
    ) {
        Column(Modifier.fillMaxWidth()) {
            SettingSwitchRow(
                key = AutoSettingsKeys.ENHANCED_ADVANCED_BLUR_ENABLED,
                checked = enhancedAdvancedBlurEnabled,
                onCheckedChange = updateEnabled
            )
        }
    }

    if (showBackgroundImageHint) {
        MiuixSettingsDialog(
            onDismissRequest = { showBackgroundImageHint = false },
            title = { Text(stringResource(CoreCommonR.string.settings_enhanced_advanced_blur)) },
            text = {
                DialogMessage(
                    stringResource(
                        CoreCommonR.string.settings_enhanced_advanced_blur_background_hint
                    )
                )
            },
            confirmButton = {
                MiuixSettingsTextButton(onClick = { showBackgroundImageHint = false }) {
                    Text(stringResource(CoreCommonR.string.action_ok))
                }
            }
        )
    }
}

@Composable
private fun LiquidGlassSettingItem() {
    val repo = AppContainer.settingsRepo
    CleanStyleSwitchItem(
        key = AutoSettingsKeys.LIQUID_GLASS_ENABLED,
        enabledFlow = repo.liquidGlassEnabledFlow,
        onEnabledChange = repo::setLiquidGlassEnabled
    )
}

@Composable
internal fun EnhancedVisualEffectsSettingItem(repository: AutoSettingsRepository) {
    CleanStyleSwitchItem(
        key = AutoSettingsKeys.ENHANCED_VISUAL_EFFECTS_ENABLED,
        enabledFlow = repository.enhancedVisualEffectsEnabledFlow,
        onEnabledChange = repository::setEnhancedVisualEffectsEnabled
    )
}

/** Only the Clean style draws these; other styles keep the stored value and grey the switch out. */
@Composable
private fun CleanStyleSwitchItem(
    key: Preferences.Key<Boolean>,
    enabledFlow: Flow<Boolean>,
    onEnabledChange: suspend (Boolean) -> Unit
) {
    val scope = rememberStorageSafeScope()
    val stored by enabledFlow.collectAsStateWithLifecycle(initialValue = true)
    // 设置页渲染在应用主题之内，当前风格直接取自主题，免去再订阅一次存储
    val available = NeriDesign.isClean
    SettingSwitchRow(
        key = key,
        checked = available && stored,
        onCheckedChange = { enabled -> scope.launch { onEnabledChange(enabled) } },
        blockedReason = if (available) null else stringResource(CoreCommonR.string.settings_liquid_glass_requires_clean)
    )
}

@Composable
private fun BlurAmountSettingItem(amountDp: Float, onAmountDpChange: (Float) -> Unit) {
    SettingSliderRow(
        key = AutoSettingsKeys.ENHANCED_ADVANCED_BLUR_RADIUS_DP,
        value = EnhancedAdvancedBlurPreference.normalize(amountDp),
        valueText = { current ->
            stringResource(CoreCommonR.string.settings_enhanced_advanced_blur_radius_value, current.roundToInt())
        },
        valueRange = MIN_ENHANCED_ADVANCED_BLUR_RADIUS_DP..MAX_ENHANCED_ADVANCED_BLUR_RADIUS_DP,
        steps = ((MAX_ENHANCED_ADVANCED_BLUR_RADIUS_DP - MIN_ENHANCED_ADVANCED_BLUR_RADIUS_DP) /
            ENHANCED_ADVANCED_BLUR_RADIUS_STEP_DP).roundToInt() - 1,
        snapStep = ENHANCED_ADVANCED_BLUR_RADIUS_STEP_DP,
        onValueCommitted = onAmountDpChange
    )
}

@Composable
internal fun AdvancedBlurQualitySettingItem(
    quality: AdvancedBlurQuality,
    enhancedAdvancedBlurEnabled: Boolean,
    onQualityChange: (AdvancedBlurQuality) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    val shownQuality = LocalAdvancedGlassController.current.qualityInUse(quality)

    SettingChoiceRow(
        key = AutoSettingsKeys.ADVANCED_BLUR_QUALITY,
        value = advancedBlurQualityLabel(shownQuality),
        onClick = { showDialog = true }
    )

    if (showDialog) {
        MiuixSettingsDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(CoreCommonR.string.settings_advanced_blur_quality)) },
            text = {
                ScrollableDialogColumn {
                    AdvancedBlurQuality.entries.forEach { option ->
                        val enabled = option.canBeSelectedWhen(enhancedAdvancedBlurEnabled)
                        MiuixSettingsChoiceRow(
                            title = advancedBlurQualityLabel(option),
                            subtitle = advancedBlurQualityDescription(option),
                            selected = option == shownQuality,
                            enabled = enabled,
                            onClick = {
                                onQualityChange(option)
                                showDialog = false
                            }
                        )
                    }
                }
            },
            confirmButton = {
                MiuixSettingsTextButton(onClick = { showDialog = false }) {
                    Text(stringResource(CoreCommonR.string.action_close))
                }
            }
        )
    }
}

/** 没选过画质时可能已经按实测换成更省的一档，显示的要和画面一致 */
private fun AdvancedGlassController.qualityInUse(stored: AdvancedBlurQuality): AdvancedBlurQuality =
    if (isBaseBlurEnabled) advancedBlurQuality else stored

@Composable
private fun advancedBlurQualityLabel(quality: AdvancedBlurQuality): String = stringResource(
    when (quality) {
        AdvancedBlurQuality.UltraLow -> CoreCommonR.string.settings_advanced_blur_quality_ultra_low
        AdvancedBlurQuality.Low -> CoreCommonR.string.settings_advanced_blur_quality_low
        AdvancedBlurQuality.Default -> CoreCommonR.string.settings_advanced_blur_quality_default
        AdvancedBlurQuality.High -> CoreCommonR.string.settings_advanced_blur_quality_high
    }
)

@Composable
private fun advancedBlurQualityDescription(quality: AdvancedBlurQuality): String = stringResource(
    when (quality) {
        AdvancedBlurQuality.UltraLow -> CoreCommonR.string.settings_advanced_blur_quality_ultra_low_desc
        AdvancedBlurQuality.Low -> CoreCommonR.string.settings_advanced_blur_quality_low_desc
        AdvancedBlurQuality.Default -> CoreCommonR.string.settings_advanced_blur_quality_default_desc
        AdvancedBlurQuality.High -> CoreCommonR.string.settings_advanced_blur_quality_high_desc
    }
)
