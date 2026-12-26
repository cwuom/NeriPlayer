package moe.ouom.neriplayer.ui.tv.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.region.contentRegionLabel
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.lyricSourcePreferenceDescription
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.lyricSourcePreferenceLabel
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.library.rememberTvDeviceScan
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.util.platform.AppInterface
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.rememberAppInterface

private val LyricScales = listOf(0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f)

@Composable
internal fun TvLyricRows() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    TvLyricSizeRow()
    TvLineSpacingRow()
    TvSpecSwitch(AutoSettingsSchema.lyricSource.preferWordTimedLyrics)
    TvLyricSourceRows()
    TvEntrySwitch(AutoSettingsSchema.display.showLyricTranslation, repo.showLyricTranslationFlow, repo::setShowLyricTranslation)
    TvEntrySwitch(AutoSettingsSchema.display.lyricTranslationUsePhonetic, repo.lyricTranslationUsePhoneticFlow, repo::setLyricTranslationUsePhonetic)
    TvSpecSwitch(AutoSettingsSchema.display.lyricChineseConversionEnabled)
    val automatic = remember(tv.context) { AutoSettingsRepository(tv.context.applicationContext) }
    TvEntrySwitch(AutoSettingsSchema.lyrics.amllLyricsEnabled, repo.amllLyricsEnabledFlow, automatic::setAmllLyricsEnabled)
    TvEntrySwitch(AutoSettingsSchema.display.nowPlayingKeepScreenOn, repo.nowPlayingKeepScreenOnFlow, repo::setNowPlayingKeepScreenOn)
}

@Composable
internal fun TvLyricSizeRow(panels: TvPanelState = LocalTv.current.panels, icon: ImageVector? = null) {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val scale by repo.lyricFontScaleFlow.collectAsStateWithLifecycle(initialValue = 1f)
    TvChoiceRow(
        title = stringResource(CoreCommonR.string.lyrics_font_size),
        options = LyricScales.map { TvChoice(it, percent(it)) },
        current = LyricScales.minBy { abs(it - scale) },
        focusKey = "lyric_size",
        value = percent(scale),
        panels = panels,
        icon = icon,
        onSelect = { tv.scope.launch { repo.setLyricFontScale(it) } }
    )
}

private val LineSpacings = listOf(0.6f, 0.8f, 1f, 1.2f, 1.4f, 1.7f, 2f)

@Composable
private fun TvLineSpacingRow() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val spacing by repo.lyricLineSpacingScaleFlow.collectAsStateWithLifecycle(initialValue = 1f)
    TvChoiceRow(
        title = stringResource(CoreCommonR.string.settings_lyrics_line_spacing),
        options = LineSpacings.map { TvChoice(it, percent(it)) },
        current = LineSpacings.minBy { abs(it - spacing) },
        focusKey = "lyric_spacing",
        value = percent(spacing),
        onSelect = { tv.scope.launch { repo.setLyricLineSpacingScale(it) } }
    )
}

@Composable
private fun TvLyricSourceRows() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val source by repo.defaultLyricSourceFlow.collectAsStateWithLifecycle(initialValue = LyricSourcePreference.Automatic)
    val schema = AutoSettingsSchema.lyricSource
    val subtitles by remember(repo) { repo.settingFlow(schema.biliCcSubtitleLyricsEnabled) }.collectAsStateWithLifecycle(initialValue = true)
    TvChoiceRow(
        title = stringResource(CoreCommonR.string.settings_default_lyric_source),
        options = LyricSourcePreference.entries.map {
            TvChoice(it, stringResource(lyricSourcePreferenceLabel(it)), stringResource(lyricSourcePreferenceDescription(it)))
        },
        current = source,
        focusKey = "lyric_source",
        onSelect = { tv.scope.launch { repo.setDefaultLyricSource(it) } }
    )
    TvSpecSwitch(schema.biliCcSubtitleLyricsEnabled)
    if (subtitles) TvSpecSwitch(schema.biliCcSubtitleAiOnlyEnabled)
}

private fun percent(scale: Float): String = "${(scale * 100).roundToInt()}%"

@Composable
internal fun TvHomeRows() {
    val repo = AppContainer.settingsRepo
    val scan = rememberTvDeviceScan()
    TvOptionRow(
        title = stringResource(AppR.string.tv_scan_device),
        summary = if (scan.running) stringResource(AppR.string.tv_scanning, scan.found) else stringResource(AppR.string.tv_scan_device_desc),
        focusKey = "scan",
        onClick = { if (!scan.running) scan.start() }
    )
    TvSpecSwitch(AutoSettingsSchema.general.localLibraryAutoRefreshEnabled)
    if (rememberIsInternational()) return TvInternationalHomeRows()
    with(AutoSettingsSchema.personalization) {
        TvEntrySwitch(homeCardContinue, repo.homeCardContinueFlow, repo::setHomeCardContinue)
        TvEntrySwitch(homeCardTrending, repo.homeCardTrendingFlow, repo::setHomeCardTrending)
        TvEntrySwitch(homeCardRadar, repo.homeCardRadarFlow, repo::setHomeCardRadar)
        TvEntrySwitch(homeCardRecommended, repo.homeCardRecommendedFlow, repo::setHomeCardRecommended)
        TvEntrySwitch(homeCardBilibili, repo.homeCardBilibiliFlow, repo::setHomeCardBilibili)
        TvEntrySwitch(homeCardPodcast, repo.homeCardPodcastFlow, repo::setHomeCardPodcast)
    }
}

@Composable
private fun TvInternationalHomeRows() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val layout by repo.internationalHomeLayoutFlow.collectAsStateWithLifecycle(initialValue = InternationalHomeLayout())
    InternationalSections.forEach { (id, title) ->
        TvSwitchRow(stringResource(title), id !in layout.hidden, focusKey = "home/$id") { visible ->
            tv.scope.launch { repo.setInternationalHomeSectionVisible(id, visible) }
        }
    }
}

private val InternationalSections = listOf(
    InternationalHomeSectionIds.CONTINUE to CoreCommonR.string.player_continue,
    InternationalHomeSectionIds.SPOTLIGHT to CoreCommonR.string.international_home_spotlight,
    InternationalHomeSectionIds.FEED to CoreCommonR.string.international_home_feed
)

@Composable
internal fun TvInterfaceRows() {
    val tv = LocalTv.current
    val changeLanguage = LocalTvLanguageChange.current
    TvInterfaceChoiceRow()
    // 电视固定深色，只有车机跟着明暗走
    if (rememberAppInterface() == AppInterface.Car) TvThemeRow()
    TvSpecSwitch(AutoSettingsSchema.general.tvKeySoundEnabled)
    val language = LanguageManager.getCurrentLanguage(tv.context)
    TvChoiceRow(
        title = stringResource(AppR.string.onboarding_finish_language),
        options = LanguageManager.Language.entries.map { TvChoice(it, tvLanguageName(it)) },
        current = language,
        focusKey = "language",
        onSelect = changeLanguage
    )
    TvRegionRow()
    TvSpecSwitch(AutoSettingsSchema.general.youtubeEnabled)
    TvSpecSwitch(AutoSettingsSchema.general.exploreSearchHistoryEnabled)
}

/** 认错设备时在这里换成别的界面 */
@Composable
private fun TvInterfaceChoiceRow() {
    val tv = LocalTv.current
    val choice by DeviceInterface.choice(tv.context).collectAsStateWithLifecycle()
    TvChoiceRow(
        title = stringResource(AppR.string.tv_interface),
        options = InterfaceChoice.entries.map { TvChoice(it, stringResource(it.labelRes)) },
        current = choice ?: InterfaceChoice.Auto,
        focusKey = "interface",
        summary = stringResource(AppR.string.tv_interface_desc),
        onSelect = { DeviceInterface.choose(tv.context, it) }
    )
}

internal val InterfaceChoice.labelRes: Int
    @StringRes get() = when (this) {
        InterfaceChoice.Auto -> AppR.string.playlist_import_order_auto
        InterfaceChoice.Touch -> AppR.string.tv_interface_touch
        InterfaceChoice.Tv -> AppR.string.tv_interface_tv
        InterfaceChoice.Car -> AppR.string.tv_interface_car
    }

@Composable
private fun TvThemeRow() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val forceDark by repo.forceDarkFlow.collectAsStateWithLifecycle(initialValue = false)
    val followSystem by repo.followSystemDarkFlow.collectAsStateWithLifecycle(initialValue = true)
    TvChoiceRow(
        title = stringResource(CoreCommonR.string.settings_theme_mode),
        options = listOf(
            TvChoice(ThemeMode.AUTO, stringResource(CoreCommonR.string.settings_theme_mode_auto)),
            TvChoice(ThemeMode.LIGHT, stringResource(CoreCommonR.string.settings_theme_mode_light)),
            TvChoice(ThemeMode.DARK, stringResource(CoreCommonR.string.settings_theme_mode_dark))
        ),
        current = ThemeMode.fromPreferenceFlags(forceDark, followSystem),
        focusKey = "theme",
        onSelect = { mode -> tv.scope.launch { repo.setThemeMode(mode.followSystemDark, mode.forceDark) } }
    )
}

@Composable
private fun TvRegionRow() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val region by repo.contentRegionFlow.collectAsStateWithLifecycle(initialValue = ContentRegion.AUTOMATIC)
    val detected = stringResource(contentRegionLabel(rememberIsInternational()))
    val automatic = if (region == ContentRegion.AUTOMATIC) stringResource(CoreCommonR.string.content_region_automatic, detected)
    else stringResource(AppR.string.playlist_import_order_auto)
    TvChoiceRow(
        title = stringResource(CoreCommonR.string.settings_content_region),
        options = listOf(
            TvChoice(ContentRegion.AUTOMATIC, automatic),
            TvChoice(ContentRegion.MAINLAND_CHINA, stringResource(contentRegionLabel(international = false))),
            TvChoice(ContentRegion.INTERNATIONAL, stringResource(contentRegionLabel(international = true)))
        ),
        current = region,
        focusKey = "region",
        summary = stringResource(CoreCommonR.string.settings_content_region_desc),
        onSelect = { tv.scope.launch { repo.setContentRegion(it) } }
    )
}
