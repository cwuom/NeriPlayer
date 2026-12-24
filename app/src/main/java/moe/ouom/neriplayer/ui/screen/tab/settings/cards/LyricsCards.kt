package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.LyricBlurSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.LyricFontScaleSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.LyricLineSpacingSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingPageLinkRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.XiaomiSuperIslandLyricsSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.floating.SettingsFloatingLyricsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.BluetoothMetadataModeSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.DynamicIslandLyricsSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.LiveUpdateLyricsSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.LyricOffsetSliders
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.SettingsLyricSourceSection
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.coloros.ColorOsLockscreenLyricsSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val LyricsCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.LyricsAppearance to { AppearanceCard(it) },
    SettingsCard.LyricsSource to { SourceCard(it) },
    SettingsCard.LyricsMore to {
        SettingPageLinkRow(SettingsPage.LyricOffsets)
        SettingPageLinkRow(SettingsPage.Ai)
    },
    SettingsCard.LyricSourceOffsets to { OffsetsCard(it) }
)

internal val ExternalLyricsCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.ExternalFloating to { FloatingCard(it) },
    SettingsCard.ExternalSystem to { SystemSurfacesCard(it) },
    SettingsCard.ExternalDevices to { DevicesCard(it) }
)

@Composable
private fun AppearanceCard(context: SettingsCardContext) {
    val presentation = context.bindings.state.lyrics.lyricPresentation
    val actions = context.bindings.lyricsActions
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_lyrics_appearance_section),
        description = stringResource(CoreCommonR.string.settings_lyrics_appearance_section_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.SHOW_LYRIC_TRANSLATION,
        AutoSettingsKeys.LYRIC_TRANSLATION_USE_PHONETIC,
        AutoSettingsKeys.LYRIC_CHINESE_CONVERSION_ENABLED,
        AutoSettingsKeys.ADVANCED_LYRICS_ENABLED
    )
    LyricBlurSettings(
        enabled = presentation.lyricBlurEnabled,
        onEnabledChange = actions.onLyricBlurEnabledChange,
        amount = presentation.lyricBlurAmount,
        onAmountChange = actions.onLyricBlurAmountChange
    )
    LyricLineSpacingSetting(
        scale = presentation.lyricLineSpacingScale,
        onScaleChange = actions.onLyricLineSpacingScaleChange
    )
    LyricFontScaleSettings(
        scales = presentation.lyricFontScales,
        onScaleChange = actions.onLyricFontScaleChange
    )
}

@Composable
private fun SourceCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_lyric_source),
        description = stringResource(CoreCommonR.string.settings_lyric_source_desc)
    )
    SettingsLyricSourceSection(repository = context.bindings.repository)
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.AMLL_LYRICS_ENABLED)
}

@Composable
private fun OffsetsCard(context: SettingsCardContext) {
    val actions = context.bindings.lyricsActions
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_lyrics_offset_section),
            description = stringResource(CoreCommonR.string.settings_lyrics_offset_section_desc),
            modifier = Modifier.weight(1f)
        )
        MiuixSettingsTextButton(onClick = actions.onResetAllLyricDefaultOffsets) {
            Text(stringResource(CoreCommonR.string.settings_lyrics_offset_reset_all))
        }
    }
    LyricOffsetSliders(offsets = context.bindings.state.lyrics.lyricOffsets, actions = actions)
}

@Composable
private fun FloatingCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_lyrics_floating_section),
        description = stringResource(CoreCommonR.string.settings_lyrics_floating_section_desc)
    )
    SettingsFloatingLyricsSection(
        preferences = context.bindings.state.lyrics.lyricPresentation.floatingLyricsPreferences,
        onPreferencesChange = context.bindings.lyricsActions.onFloatingLyricsPreferencesChange
    )
}

@Composable
private fun SystemSurfacesCard(context: SettingsCardContext) {
    val repository = context.bindings.repository
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_external_system),
        description = stringResource(CoreCommonR.string.settings_card_external_system_desc)
    )
    LiveUpdateLyricsSetting(repository = context.preferences)
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.STATUS_BAR_LYRICS_ENABLED)
    DynamicIslandLyricsSetting(repository = repository)
    XiaomiSuperIslandLyricsSetting(autoSettingsRepository = context.preferences, settingsRepository = repository)
    ColorOsLockscreenLyricsSetting(repository = context.preferences)
}

@Composable
private fun DevicesCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_external_devices),
        description = stringResource(CoreCommonR.string.settings_card_external_devices_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.EXTERNAL_BLUETOOTH_LYRICS_ENABLED,
        AutoSettingsKeys.EXTERNAL_BLUETOOTH_TRANSLATION_ENABLED
    )
    BluetoothMetadataModeSetting(repository = context.bindings.repository)
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.LYRICON_ENABLED)
}
