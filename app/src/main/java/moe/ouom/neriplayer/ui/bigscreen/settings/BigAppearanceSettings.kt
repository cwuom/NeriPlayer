package moe.ouom.neriplayer.ui.bigscreen.settings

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
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.library.rememberBigDeviceScan
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.region.contentRegionLabel
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.podcast.rememberPodcastSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.labelRes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.lyricSourcePreferenceDescription
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.lyricSourcePreferenceLabel
import moe.ouom.neriplayer.util.platform.AppInterface
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.rememberAppInterface

private val LyricScales = listOf(0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f)

@Composable
internal fun BigLyricRows() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    BigLyricSizeRow()
    BigLineSpacingRow()
    BigSpecSwitch(AutoSettingsSchema.lyricSource.preferWordTimedLyrics)
    BigLyricSourceRows()
    BigEntrySwitch(AutoSettingsSchema.display.showLyricTranslation, repo.showLyricTranslationFlow, repo::setShowLyricTranslation)
    BigEntrySwitch(AutoSettingsSchema.display.lyricTranslationUsePhonetic, repo.lyricTranslationUsePhoneticFlow, repo::setLyricTranslationUsePhonetic)
    BigSpecSwitch(AutoSettingsSchema.display.lyricChineseConversionEnabled)
    val automatic = remember(screen.context) { AutoSettingsRepository(screen.context.applicationContext) }
    BigEntrySwitch(AutoSettingsSchema.lyrics.amllLyricsEnabled, repo.amllLyricsEnabledFlow, automatic::setAmllLyricsEnabled)
    BigEntrySwitch(AutoSettingsSchema.display.nowPlayingKeepScreenOn, repo.nowPlayingKeepScreenOnFlow, repo::setNowPlayingKeepScreenOn)
}

@Composable
internal fun BigLyricSizeRow(panels: BigPanelState = LocalBigScreen.current.panels, icon: ImageVector? = null) {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val scale by repo.lyricFontScaleFlow.collectAsStateWithLifecycle(initialValue = 1f)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.lyrics_font_size),
        options = LyricScales.map { BigChoice(it, percent(it)) },
        current = LyricScales.minBy { abs(it - scale) },
        focusKey = "lyric_size",
        value = percent(scale),
        panels = panels,
        icon = icon,
        onSelect = { screen.scope.launch { repo.setLyricFontScale(it) } }
    )
}

private val LineSpacings = listOf(0.6f, 0.8f, 1f, 1.2f, 1.4f, 1.7f, 2f)

@Composable
private fun BigLineSpacingRow() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val spacing by repo.lyricLineSpacingScaleFlow.collectAsStateWithLifecycle(initialValue = 1f)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.settings_lyrics_line_spacing),
        options = LineSpacings.map { BigChoice(it, percent(it)) },
        current = LineSpacings.minBy { abs(it - spacing) },
        focusKey = "lyric_spacing",
        value = percent(spacing),
        onSelect = { screen.scope.launch { repo.setLyricLineSpacingScale(it) } }
    )
}

@Composable
private fun BigLyricSourceRows() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val source by repo.defaultLyricSourceFlow.collectAsStateWithLifecycle(initialValue = LyricSourcePreference.Automatic)
    val schema = AutoSettingsSchema.lyricSource
    val subtitles by remember(repo) { repo.settingFlow(schema.biliCcSubtitleLyricsEnabled) }.collectAsStateWithLifecycle(initialValue = true)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.settings_default_lyric_source),
        options = LyricSourcePreference.entries.map {
            BigChoice(it, stringResource(lyricSourcePreferenceLabel(it)), stringResource(lyricSourcePreferenceDescription(it)))
        },
        current = source,
        focusKey = "lyric_source",
        onSelect = { screen.scope.launch { repo.setDefaultLyricSource(it) } }
    )
    BigSpecSwitch(schema.biliCcSubtitleLyricsEnabled)
    if (subtitles) BigSpecSwitch(schema.biliCcSubtitleAiOnlyEnabled)
}

private fun percent(scale: Float): String = "${(scale * 100).roundToInt()}%"

@Composable
internal fun BigHomeRows() {
    val repo = AppContainer.settingsRepo
    val scan = rememberBigDeviceScan()
    BigOptionRow(
        title = stringResource(AppR.string.tv_scan_device),
        summary = if (scan.running) stringResource(AppR.string.tv_scanning, scan.found) else stringResource(AppR.string.tv_scan_device_desc),
        focusKey = "scan",
        onClick = { if (!scan.running) scan.start() }
    )
    BigSpecSwitch(AutoSettingsSchema.general.localLibraryAutoRefreshEnabled)
    BigSpecSwitch(AutoSettingsSchema.general.localOnlyMode)
    // 首页收起来以后，选它显示什么就没有意义了
    if (rememberLocalOnlySetting()) return
    if (rememberIsInternational()) return BigInternationalHomeRows()
    with(AutoSettingsSchema.personalization) {
        BigEntrySwitch(homeCardContinue, repo.homeCardContinueFlow, repo::setHomeCardContinue)
        BigEntrySwitch(homeCardTrending, repo.homeCardTrendingFlow, repo::setHomeCardTrending)
        BigEntrySwitch(homeCardRadar, repo.homeCardRadarFlow, repo::setHomeCardRadar)
        BigEntrySwitch(homeCardRecommended, repo.homeCardRecommendedFlow, repo::setHomeCardRecommended)
        BigEntrySwitch(homeCardBilibili, repo.homeCardBilibiliFlow, repo::setHomeCardBilibili)
        if (rememberPodcastSetting() == true) BigEntrySwitch(homeCardPodcast, repo.homeCardPodcastFlow, repo::setHomeCardPodcast)
    }
}

@Composable
private fun BigInternationalHomeRows() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val layout by repo.internationalHomeLayoutFlow.collectAsStateWithLifecycle(initialValue = InternationalHomeLayout())
    InternationalSections.forEach { (id, title) ->
        BigSwitchRow(stringResource(title), id !in layout.hidden, focusKey = "home/$id") { visible ->
            screen.scope.launch { repo.setInternationalHomeSectionVisible(id, visible) }
        }
    }
}

private val InternationalSections = listOf(
    InternationalHomeSectionIds.CONTINUE to CoreCommonR.string.player_continue,
    InternationalHomeSectionIds.SPOTLIGHT to CoreCommonR.string.international_home_spotlight,
    InternationalHomeSectionIds.FEED to CoreCommonR.string.international_home_feed
)

@Composable
internal fun BigInterfaceRows() {
    val screen = LocalBigScreen.current
    val changeLanguage = LocalBigLanguageChange.current
    BigInterfaceChoiceRow()
    // 电视固定深色，只有车机跟着明暗走
    if (rememberAppInterface() == AppInterface.Car) BigThemeRow()
    BigSpecSwitch(AutoSettingsSchema.general.tvKeySoundEnabled)
    val language = LanguageManager.getCurrentLanguage(screen.context)
    BigChoiceRow(
        title = stringResource(AppR.string.onboarding_finish_language),
        options = LanguageManager.Language.entries.map { BigChoice(it, bigLanguageName(it)) },
        current = language,
        focusKey = "language",
        onSelect = changeLanguage
    )
    BigRegionRow()
    val online = !rememberLocalOnlySetting()
    BigSpecSwitch(AutoSettingsSchema.general.youtubeEnabled, enabled = online)
    BigSpecSwitch(AutoSettingsSchema.general.neteasePodcastEnabled, enabled = online)
    BigSpecSwitch(AutoSettingsSchema.general.exploreSearchHistoryEnabled)
}

/** 认错设备时在这里换成别的界面 */
@Composable
private fun BigInterfaceChoiceRow() {
    val screen = LocalBigScreen.current
    val choice by DeviceInterface.choice(screen.context).collectAsStateWithLifecycle()
    BigChoiceRow(
        title = stringResource(AppR.string.tv_interface),
        options = InterfaceChoice.entries.map { BigChoice(it, stringResource(it.labelRes)) },
        current = choice ?: InterfaceChoice.Auto,
        focusKey = "interface",
        summary = stringResource(AppR.string.tv_interface_desc),
        onSelect = { DeviceInterface.choose(screen.context, it) }
    )
}


@Composable
private fun BigThemeRow() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val forceDark by repo.forceDarkFlow.collectAsStateWithLifecycle(initialValue = false)
    val followSystem by repo.followSystemDarkFlow.collectAsStateWithLifecycle(initialValue = true)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.settings_theme_mode),
        options = listOf(
            BigChoice(ThemeMode.AUTO, stringResource(CoreCommonR.string.settings_theme_mode_auto)),
            BigChoice(ThemeMode.LIGHT, stringResource(CoreCommonR.string.settings_theme_mode_light)),
            BigChoice(ThemeMode.DARK, stringResource(CoreCommonR.string.settings_theme_mode_dark))
        ),
        current = ThemeMode.fromPreferenceFlags(forceDark, followSystem),
        focusKey = "theme",
        onSelect = { mode -> screen.scope.launch { repo.setThemeMode(mode.followSystemDark, mode.forceDark) } }
    )
}

@Composable
private fun BigRegionRow() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val region by repo.contentRegionFlow.collectAsStateWithLifecycle(initialValue = ContentRegion.AUTOMATIC)
    val detected = stringResource(contentRegionLabel(rememberIsInternational()))
    val automatic = if (region == ContentRegion.AUTOMATIC) stringResource(CoreCommonR.string.content_region_automatic, detected)
    else stringResource(AppR.string.playlist_import_order_auto)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.settings_content_region),
        options = listOf(
            BigChoice(ContentRegion.AUTOMATIC, automatic),
            BigChoice(ContentRegion.MAINLAND_CHINA, stringResource(contentRegionLabel(international = false))),
            BigChoice(ContentRegion.INTERNATIONAL, stringResource(contentRegionLabel(international = true)))
        ),
        current = region,
        focusKey = "region",
        summary = stringResource(CoreCommonR.string.settings_content_region_desc),
        onSelect = { screen.scope.launch { repo.setContentRegion(it) } }
    )
}
