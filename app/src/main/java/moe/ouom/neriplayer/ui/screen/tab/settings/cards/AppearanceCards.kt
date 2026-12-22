package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ZoomInMap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.CoverLyricsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.NowPlayingControlSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsBackgroundImageSection
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsUiStyleSelector
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.ThemeAutoModeListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.ThemeColorSpecSelector
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.ThemeModeSelectorListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.ThemePaletteStyleSelector
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingPageLinkRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.ThemeSeedListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.AdvancedGlassSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.EnhancedVisualEffectsSettingItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.NowPlayingBackgroundSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val ThemeCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.ThemeStyle to { SettingsUiStyleSelector(Modifier.settingsHighlightTarget("setting:ui_style")) },
    SettingsCard.ThemeMode to { ModeCard(it) },
    SettingsCard.ThemeColor to { ColorCard(it) },
    SettingsCard.ThemeBackground to { BackgroundCard(it) },
    SettingsCard.ThemeDisplay to { DisplayCard(it) },
    SettingsCard.PaletteStyle to { context ->
        ThemePaletteStyleSelector(
            selectedStyle = context.bindings.state.appearance.theme.themePaletteStyleValue,
            onStyleChange = context.bindings.appearanceActions.onThemePaletteStyleChange,
            modifier = Modifier.settingsHighlightTarget("manual:theme_palette_style")
        )
    },
    SettingsCard.PaletteSpec to { context ->
        ThemeColorSpecSelector(
            selectedSpec = context.bindings.state.appearance.visualBlur.themeColorSpecValue,
            onSpecChange = context.bindings.appearanceActions.onThemeColorSpecChange,
            modifier = Modifier.settingsHighlightTarget("manual:theme_color_spec")
        )
    }
)

internal val NowPlayingCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.NowPlayingCover to { CoverCard(it) },
    SettingsCard.NowPlayingProgress to { ProgressCard(it) },
    SettingsCard.NowPlayingControls to { ControlsCard(it) },
    SettingsCard.NowPlayingBackground to { NowPlayingBackgroundCard(it) }
)

internal val MotionCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.MotionGeneral to { MotionCard(it) },
    SettingsCard.MotionGlass to { GlassCard(it) }
)

@Composable
private fun ModeCard(context: SettingsCardContext) {
    val environment = context.bindings.environment
    ThemeModeSelectorListItem(
        isDarkTheme = environment.isDarkTheme,
        themeMode = environment.themeMode,
        onThemeModeRequest = environment.onThemeModeRequest,
        modifier = Modifier.settingsHighlightTarget("manual:theme_mode")
    )
    ThemeAutoModeListItem(
        themeMode = environment.themeMode,
        isDarkTheme = environment.isDarkTheme,
        onThemeModeRequest = environment.onThemeModeRequest
    )
}

@Composable
private fun ColorCard(context: SettingsCardContext) {
    val theme = context.bindings.state.appearance.theme
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_theme_color_section),
        description = stringResource(CoreCommonR.string.settings_theme_color_section_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.DYNAMIC_COLOR,
        checked = theme.dynamicColorEnabled,
        onCheckedChange = context.bindings.appearanceActions.onDynamicColorChange
    )
    LazyAnimatedVisibility(visible = !theme.dynamicColorEnabled) {
        ThemeSeedListItem(
            seedColorHex = theme.themeSeedColor,
            onClick = { context.dialogs.colorPicker = true }
        )
    }
    SettingPageLinkRow(SettingsPage.ThemePalette)
}

@Composable
private fun BackgroundCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_personalization_background_section),
        description = stringResource(CoreCommonR.string.settings_personalization_background_section_desc)
    )
    SettingsBackgroundImageSection(
        imageUri = context.bindings.state.appearance.visualBackground.backgroundImageUri,
        draft = context.background.draft,
        actions = context.bindings.appearanceActions,
        onPick = context.background.onPick,
        onClear = context.background.onClear
    )
}

@Composable
private fun DisplayCard(context: SettingsCardContext) {
    val configuration = LocalConfiguration.current
    val scale = UiDensityScalePreference
        .forDevice(configuration.smallestScreenWidthDp, configuration.uiMode)
        .normalize(context.bindings.state.appearance.visualBackground.uiDensityScale)
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_theme_display),
        description = stringResource(CoreCommonR.string.settings_card_theme_display_desc)
    )
    SettingChoiceRow(
        key = AutoSettingsKeys.UI_DENSITY_SCALE,
        value = stringResource(CoreCommonR.string.settings_ui_scale_current, "%.2f".format(scale)),
        icon = rememberVectorPainter(Icons.Outlined.ZoomInMap),
        onClick = { context.dialogs.uiScale = true }
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.PREFER_HIGH_REFRESH_RATE,
        AutoSettingsKeys.HIDE_TABLET_NAVIGATION_BAR
    )
}

@Composable
private fun CoverCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_now_playing_cover),
        description = stringResource(CoreCommonR.string.settings_card_now_playing_cover_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.SHOW_COVER_SOURCE_BADGE,
        AutoSettingsKeys.NOW_PLAYING_SONG_TITLE_MARQUEE_ENABLED,
        AutoSettingsKeys.NOW_PLAYING_IMMERSIVE_MODE
    )
    CoverLyricsSwitch(context.preferences, context.scope)
}

@Composable
private fun ProgressCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_now_playing_progress),
        description = stringResource(CoreCommonR.string.settings_card_now_playing_progress_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.NOWPLAYING_PROGRESS_SHOW_QUALITY_SWITCH,
        AutoSettingsKeys.NOWPLAYING_PROGRESS_SHOW_AUDIO_CODEC,
        AutoSettingsKeys.NOWPLAYING_PROGRESS_SHOW_AUDIO_SPEC
    )
}

@Composable
private fun ControlsCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_personalization_playback_controls_section),
        description = stringResource(CoreCommonR.string.settings_personalization_playback_controls_section_desc)
    )
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.NOWPLAYING_KEEP_SCREEN_ON)
    NowPlayingControlSettings(context.preferences, context.bindings.repository, context.scope)
}

@Composable
private fun NowPlayingBackgroundCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_now_playing_background),
        description = stringResource(CoreCommonR.string.settings_card_now_playing_background_desc)
    )
    NowPlayingBackgroundSettings(
        state = context.bindings.state.appearance.nowPlayingVisual,
        actions = context.bindings.appearanceActions
    )
}

@Composable
private fun MotionCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_motion_general_section),
        description = stringResource(CoreCommonR.string.settings_motion_general_section_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.COHERENT_FEEDBACK_ENABLED,
        AutoSettingsKeys.PREDICTIVE_BACK_PREVIEW_ENABLED
    )
    EnhancedVisualEffectsSettingItem(context.preferences)
}

@Composable
private fun GlassCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_motion_glass_section),
        description = stringResource(CoreCommonR.string.settings_motion_glass_section_desc)
    )
    AdvancedGlassSettings(
        state = context.bindings.state.appearance.visualBlur,
        actions = context.bindings.appearanceActions
    )
}
