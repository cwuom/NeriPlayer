package moe.ouom.neriplayer.ui

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.AdvancedBlurQualityPreference
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotCached
import moe.ouom.neriplayer.ui.effect.glass.isAdvancedGlassBackendSupported
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.ui.navigation.startupHomeAvailability
import moe.ouom.neriplayer.ui.screen.tab.home.HomeContinueDiagnostics
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot
import moe.ouom.neriplayer.ui.screen.tab.home.rememberHomeHeldByMods
import moe.ouom.neriplayer.ui.screen.tab.home.rememberHomeUsageSnapshot
import moe.ouom.neriplayer.ui.screen.tab.home.withPodcasts
import moe.ouom.neriplayer.ui.screen.podcast.rememberPodcastSetting
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.tab.settings.home.isSettingsHomeStartAvailable

/**
 * 主界面用到的持久偏好
 *
 * 每个属性在读取时才取对应 State 的值，读取发生在哪个组合作用域就只让那个作用域订阅，
 * 与直接在调用处用 `by collectAsStateWithLifecycle` 的订阅范围一致
 */
@Stable
internal class NeriAppPreferences(
    private val startupPlaybackPreferences: PlaybackPreferenceSnapshot,
    storedFollowSystemDark: State<Boolean>,
    dynamicColorEnabled: State<Boolean>,
    storedForceDark: State<Boolean>,
    devModeEnabled: State<Boolean>,
    alwaysRecordLogsEnabled: State<Boolean>,
    themeSeedColor: State<String>,
    themePaletteStyleValue: State<String>,
    themeColorSpecValue: State<String>,
    lyricBlurEnabled: State<Boolean>,
    lyricBlurAmount: State<Float>,
    advancedLyricsEnabled: State<Boolean>,
    coherentFeedbackEnabled: State<Boolean>,
    advancedBlurEnabled: State<Boolean>,
    enhancedAdvancedBlurEnabled: State<Boolean>,
    enhancedAdvancedBlurRadiusDp: State<Float>,
    advancedBlurQuality: State<AdvancedBlurQuality>,
    advancedBlurQualityChosen: State<Boolean?>,
    nowPlayingAudioReactiveEnabled: State<Boolean>,
    nowPlayingDynamicBackgroundEnabled: State<Boolean>,
    nowPlayingCoverBlurBackgroundEnabled: State<Boolean>,
    nowPlayingCoverBlurAmount: State<Float>,
    nowPlayingCoverBlurDarken: State<Float>,
    lyricFontScales: State<LyricFontScales>,
    lyricLineSpacingScale: State<Float>,
    backgroundImageUri: State<String?>,
    backgroundImageBlur: State<Float>,
    backgroundImageAlpha: State<Float>,
    hapticFeedbackEnabled: State<Boolean>,
    showCoverSourceBadge: State<Boolean>,
    showSongSubtitles: State<Boolean>,
    nowPlayingKeepScreenOn: State<Boolean>,
    showLyricTranslation: State<Boolean>,
    defaultStartDestination: State<String?>,
    showHomeContinueCard: State<Boolean>,
    showHomeTrendingCard: State<Boolean>,
    showHomeRadarCard: State<Boolean>,
    showHomeRecommendedCard: State<Boolean>,
    homePodcastCardEnabled: State<Boolean>,
    homeBilibiliCardEnabled: State<Boolean>,
    internationalizationEnabled: State<Boolean?>,
    internationalHomeLayout: State<InternationalHomeLayout?>,
    storedUsbExclusivePlayback: State<Boolean?>,
    usbExclusiveBackgroundPermissionPromptSuppressed: State<Boolean?>,
    allowMixedPlayback: State<Boolean>,
    preemptAudioFocus: State<Boolean>,
    miniPlayerAutoHideOnScroll: State<Boolean>
) {
    val storedFollowSystemDark by storedFollowSystemDark
    val dynamicColorEnabled by dynamicColorEnabled
    val storedForceDark by storedForceDark
    val devModeEnabled by devModeEnabled
    val alwaysRecordLogsEnabled by alwaysRecordLogsEnabled
    val themeSeedColor by themeSeedColor
    val themePaletteStyleValue by themePaletteStyleValue
    val themeColorSpecValue by themeColorSpecValue
    val lyricBlurEnabled by lyricBlurEnabled
    val lyricBlurAmount by lyricBlurAmount
    val advancedLyricsEnabled by advancedLyricsEnabled
    val coherentFeedbackEnabled by coherentFeedbackEnabled
    val advancedBlurEnabled by advancedBlurEnabled
    val enhancedAdvancedBlurEnabled by enhancedAdvancedBlurEnabled
    val enhancedAdvancedBlurRadiusDp by enhancedAdvancedBlurRadiusDp
    val advancedBlurQuality by advancedBlurQuality
    val advancedBlurQualityChosen by advancedBlurQualityChosen
    val nowPlayingAudioReactiveEnabled by nowPlayingAudioReactiveEnabled
    val nowPlayingDynamicBackgroundEnabled by nowPlayingDynamicBackgroundEnabled
    val nowPlayingCoverBlurBackgroundEnabled by nowPlayingCoverBlurBackgroundEnabled
    val nowPlayingCoverBlurAmount by nowPlayingCoverBlurAmount
    val nowPlayingCoverBlurDarken by nowPlayingCoverBlurDarken
    val lyricFontScales by lyricFontScales
    val lyricLineSpacingScale by lyricLineSpacingScale
    val backgroundImageUri by backgroundImageUri
    val backgroundImageBlur by backgroundImageBlur
    val backgroundImageAlpha by backgroundImageAlpha
    val hapticFeedbackEnabled by hapticFeedbackEnabled
    val showCoverSourceBadge by showCoverSourceBadge
    val showSongSubtitles by showSongSubtitles
    val nowPlayingKeepScreenOn by nowPlayingKeepScreenOn
    val showLyricTranslation by showLyricTranslation
    val defaultStartDestination by defaultStartDestination
    val showHomeContinueCard by showHomeContinueCard
    val showHomeTrendingCard by showHomeTrendingCard
    val showHomeRadarCard by showHomeRadarCard
    val showHomeRecommendedCard by showHomeRecommendedCard
    val homePodcastCardEnabled by homePodcastCardEnabled
    val homeBilibiliCardEnabled by homeBilibiliCardEnabled
    val internationalizationEnabled by internationalizationEnabled
    val internationalHomeLayout by internationalHomeLayout
    val storedUsbExclusivePlayback by storedUsbExclusivePlayback
    val usbExclusiveBackgroundPermissionPromptSuppressed by usbExclusiveBackgroundPermissionPromptSuppressed
    val allowMixedPlayback by allowMixedPlayback
    val preemptAudioFocus by preemptAudioFocus
    val miniPlayerAutoHideOnScroll by miniPlayerAutoHideOnScroll

    val effectiveAdvancedBlurEnabled: Boolean
        get() = isAdvancedGlassBackendSupported(Build.VERSION.SDK_INT) && advancedBlurEnabled
    val hasCustomBackground: Boolean
        get() = backgroundImageUri != null
    val showHomePodcastCard: Boolean
        get() = homePodcastCardEnabled && internationalizationEnabled == false
    val showHomeBilibiliCard: Boolean
        get() = homeBilibiliCardEnabled && internationalizationEnabled == false

    /** 设置首次发射前沿用启动时同步读到的播放偏好 */
    val usbExclusivePlayback: Boolean
        get() = storedUsbExclusivePlayback ?: startupPlaybackPreferences.usbExclusivePlayback
}

/** 播放偏好缓存尚未写入时用默认值，设置 Flow 首次发射后以持久值为准 */
internal fun readStartupPlaybackPreferences(application: Application): PlaybackPreferenceSnapshot =
    readPlaybackPreferenceSnapshotCached(application) ?: PlaybackPreferenceSnapshot()

@Composable
internal fun rememberNeriAppPreferences(
    repo: SettingsRepository,
    context: Context,
    initialThemeSnapshot: ThemePreferenceSnapshot,
    startupPlaybackPreferences: PlaybackPreferenceSnapshot
): NeriAppPreferences {
    val storedFollowSystemDark = repo.followSystemDarkFlow.collectAsStateWithLifecycle(
        initialValue = initialThemeSnapshot.followSystemDark
    )
    val dynamicColorEnabled = repo.dynamicColorFlow.collectAsStateWithLifecycle(
        initialValue = initialThemeSnapshot.dynamicColor
    )
    val storedForceDark = repo.forceDarkFlow.collectAsStateWithLifecycle(
        initialValue = initialThemeSnapshot.forceDark
    )
    val devModeEnabled = repo.devModeEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val alwaysRecordLogsEnabled = repo.alwaysRecordLogsEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val themeSeedColor = repo.themeSeedColorFlow.collectAsStateWithLifecycle(initialValue = ThemeDefaults.DEFAULT_SEED_COLOR_HEX)
    val themePaletteStyleValue = repo.themePaletteStyleFlow.collectAsStateWithLifecycle(
        initialValue = ThemeDefaults.DEFAULT_PALETTE_STYLE
    )
    val themeColorSpecValue = repo.themeColorSpecFlow.collectAsStateWithLifecycle(
        initialValue = ThemeDefaults.DEFAULT_COLOR_SPEC
    )
    val lyricBlurEnabled = repo.lyricBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val lyricBlurAmount = repo.lyricBlurAmountFlow.collectAsStateWithLifecycle(initialValue = 1.5f)
    val advancedLyricsEnabled = repo.advancedLyricsEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val coherentFeedbackEnabled = repo.coherentFeedbackEnabledFlow
        .collectAsStateWithLifecycle(initialValue = false)
    val advancedBlurEnabled = repo.advancedBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val enhancedAdvancedBlurEnabled = repo.enhancedAdvancedBlurEnabledFlow
        .collectAsStateWithLifecycle(initialValue = false)
    val enhancedAdvancedBlurRadiusDp = repo.enhancedAdvancedBlurRadiusDpFlow
        .collectAsStateWithLifecycle(
            initialValue = DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
        )
    val initialAdvancedBlurQuality = remember(context) {
        AdvancedBlurQualityPreference.defaultForCurrentDevice(context)
    }
    val advancedBlurQuality = repo.advancedBlurQualityFlow.collectAsStateWithLifecycle(
        initialValue = initialAdvancedBlurQuality
    )
    val advancedBlurQualityChosen: State<Boolean?> = repo.advancedBlurQualityChosenFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val nowPlayingAudioReactiveEnabled = repo.nowPlayingAudioReactiveEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val nowPlayingDynamicBackgroundEnabled = repo.nowPlayingDynamicBackgroundEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val nowPlayingCoverBlurBackgroundEnabled = repo.nowPlayingCoverBlurBackgroundEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val nowPlayingCoverBlurAmount = repo.nowPlayingCoverBlurAmountFlow.collectAsStateWithLifecycle(initialValue = 1.5f)
    val nowPlayingCoverBlurDarken = repo.nowPlayingCoverBlurDarkenFlow.collectAsStateWithLifecycle(initialValue = 0.2f)
    val lyricFontScales = repo.lyricFontScalesFlow.collectAsStateWithLifecycle(
        initialValue = repo.defaultLyricFontScales
    )
    val lyricLineSpacingScale = repo.lyricLineSpacingScaleFlow.collectAsStateWithLifecycle(
        initialValue = DEFAULT_LYRIC_LINE_SPACING_SCALE
    )
    val backgroundImageUri = repo.backgroundImageUriFlow.collectAsStateWithLifecycle(initialValue = null)
    val backgroundImageBlur = repo.backgroundImageBlurFlow.collectAsStateWithLifecycle(initialValue = 0f)
    val backgroundImageAlpha = repo.backgroundImageAlphaFlow.collectAsStateWithLifecycle(initialValue = 0.3f)
    val hapticFeedbackEnabled = repo.hapticFeedbackEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val showCoverSourceBadge = repo.showCoverSourceBadgeFlow.collectAsStateWithLifecycle(initialValue = true)
    val showSongSubtitles = repo.showSongSubtitlesFlow.collectAsStateWithLifecycle(
        initialValue = AutoSettingsSchema.personalization.showSongSubtitles.defaultValue
    )
    val nowPlayingKeepScreenOn = repo.nowPlayingKeepScreenOnFlow.collectAsStateWithLifecycle(initialValue = true)
    val showLyricTranslation = repo.showLyricTranslationFlow.collectAsStateWithLifecycle(initialValue = true)
    val defaultStartDestination: State<String?> = repo.defaultStartDestinationFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val showHomeContinueCard = repo.homeCardContinueFlow.collectAsStateWithLifecycle(initialValue = true)
    val showHomeTrendingCard = repo.homeCardTrendingFlow.collectAsStateWithLifecycle(initialValue = true)
    val showHomeRadarCard = repo.homeCardRadarFlow.collectAsStateWithLifecycle(initialValue = true)
    val showHomeRecommendedCard = repo.homeCardRecommendedFlow.collectAsStateWithLifecycle(initialValue = true)
    val homePodcastCardEnabled = repo.homePodcastShownFlow.collectAsStateWithLifecycle(initialValue = true)
    val homeBilibiliCardEnabled = repo.homeCardBilibiliFlow.collectAsStateWithLifecycle(initialValue = true)
    val internationalizationEnabled: State<Boolean?> = repo.internationalizationEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val internationalHomeLayout: State<InternationalHomeLayout?> = repo.internationalHomeLayoutFlow.collectAsStateWithLifecycle(
        initialValue = null
    )
    val storedUsbExclusivePlayback: State<Boolean?> = repo.usbExclusivePlaybackFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val usbExclusiveBackgroundPermissionPromptSuppressed: State<Boolean?> = repo
        .usbExclusiveBackgroundPermissionPromptSuppressedFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val allowMixedPlayback = repo.allowMixedPlaybackFlow.collectAsStateWithLifecycle(initialValue = false)
    val preemptAudioFocus = repo.preemptAudioFocusFlow.collectAsStateWithLifecycle(
        initialValue = startupPlaybackPreferences.preemptAudioFocus
    )
    val miniPlayerAutoHideOnScroll = repo.settingFlow(
        AutoSettingsSchema.display.miniPlayerAutoHideOnScroll
    ).collectAsStateWithLifecycle(initialValue = false)
    // collectAsStateWithLifecycle 返回的 State 实例在组合内不变，持有者只需创建一次
    return remember(startupPlaybackPreferences) {
        NeriAppPreferences(
            startupPlaybackPreferences = startupPlaybackPreferences,
            storedFollowSystemDark = storedFollowSystemDark,
            dynamicColorEnabled = dynamicColorEnabled,
            storedForceDark = storedForceDark,
            devModeEnabled = devModeEnabled,
            alwaysRecordLogsEnabled = alwaysRecordLogsEnabled,
            themeSeedColor = themeSeedColor,
            themePaletteStyleValue = themePaletteStyleValue,
            themeColorSpecValue = themeColorSpecValue,
            lyricBlurEnabled = lyricBlurEnabled,
            lyricBlurAmount = lyricBlurAmount,
            advancedLyricsEnabled = advancedLyricsEnabled,
            coherentFeedbackEnabled = coherentFeedbackEnabled,
            advancedBlurEnabled = advancedBlurEnabled,
            enhancedAdvancedBlurEnabled = enhancedAdvancedBlurEnabled,
            enhancedAdvancedBlurRadiusDp = enhancedAdvancedBlurRadiusDp,
            advancedBlurQuality = advancedBlurQuality,
            advancedBlurQualityChosen = advancedBlurQualityChosen,
            nowPlayingAudioReactiveEnabled = nowPlayingAudioReactiveEnabled,
            nowPlayingDynamicBackgroundEnabled = nowPlayingDynamicBackgroundEnabled,
            nowPlayingCoverBlurBackgroundEnabled = nowPlayingCoverBlurBackgroundEnabled,
            nowPlayingCoverBlurAmount = nowPlayingCoverBlurAmount,
            nowPlayingCoverBlurDarken = nowPlayingCoverBlurDarken,
            lyricFontScales = lyricFontScales,
            lyricLineSpacingScale = lyricLineSpacingScale,
            backgroundImageUri = backgroundImageUri,
            backgroundImageBlur = backgroundImageBlur,
            backgroundImageAlpha = backgroundImageAlpha,
            hapticFeedbackEnabled = hapticFeedbackEnabled,
            showCoverSourceBadge = showCoverSourceBadge,
            showSongSubtitles = showSongSubtitles,
            nowPlayingKeepScreenOn = nowPlayingKeepScreenOn,
            showLyricTranslation = showLyricTranslation,
            defaultStartDestination = defaultStartDestination,
            showHomeContinueCard = showHomeContinueCard,
            showHomeTrendingCard = showHomeTrendingCard,
            showHomeRadarCard = showHomeRadarCard,
            showHomeRecommendedCard = showHomeRecommendedCard,
            homePodcastCardEnabled = homePodcastCardEnabled,
            homeBilibiliCardEnabled = homeBilibiliCardEnabled,
            internationalizationEnabled = internationalizationEnabled,
            internationalHomeLayout = internationalHomeLayout,
            storedUsbExclusivePlayback = storedUsbExclusivePlayback,
            usbExclusiveBackgroundPermissionPromptSuppressed =
                usbExclusiveBackgroundPermissionPromptSuppressed,
            allowMixedPlayback = allowMixedPlayback,
            preemptAudioFocus = preemptAudioFocus,
            miniPlayerAutoHideOnScroll = miniPlayerAutoHideOnScroll
        )
    }
}

/** 首页卡片与最近使用决定首页标签是否可用；[available] 为 null 表示设置或使用记录仍在读取 */
@Immutable
internal data class AppHomeAvailability(
    val usageSnapshot: HomeUsageSnapshot,
    val hasRecentUsage: Boolean,
    val available: Boolean?,
    val showHomeTab: Boolean,
    /** 只听本地音乐时首页和探索都不显示 */
    val showExploreTab: Boolean = true
) {
    /** 标签收起后这一页还留在后面，按断网处理，推荐就不会接着加载 */
    fun homeOffline(offlineMode: Boolean): Boolean = offlineMode || !showHomeTab

    /** 和首页一样，收起后留在后面的搜索框不能又自己搜起来 */
    fun exploreOffline(offlineMode: Boolean): Boolean = offlineMode || !showExploreTab
}

@Composable
internal fun rememberAppHomeAvailability(
    context: Context,
    prefs: NeriAppPreferences
): AppHomeAvailability {
    val storedUsageSnapshot by rememberHomeUsageSnapshot(context) {
        AppContainer.playlistUsageRepo
    }
    val podcastEnabled = rememberPodcastSetting()
    val homeUsageSnapshot = remember(storedUsageSnapshot, podcastEnabled) { storedUsageSnapshot.withPodcasts(podcastEnabled) }
    val internationalizationEnabled = prefs.internationalizationEnabled
    val activeInternationalLayout = prefs.internationalHomeLayout.takeIf { internationalizationEnabled == true }
    val showActiveContinue = activeInternationalLayout?.let { InternationalHomeSectionIds.CONTINUE !in it.hidden }
        ?: prefs.showHomeContinueCard
    HomeContinueDiagnostics(showActiveContinue, homeUsageSnapshot)
    val homeHasRecentUsage = !homeUsageSnapshot.isLoaded || homeUsageSnapshot.entries.isNotEmpty()
    val domesticHomeAvailable = isSettingsHomeStartAvailable(
        showTrending = prefs.showHomeTrendingCard,
        showRadar = prefs.showHomeRadarCard,
        showRecommended = prefs.showHomeRecommendedCard,
        showContinue = prefs.showHomeContinueCard,
        hasRecentUsage = homeHasRecentUsage,
        showBilibili = prefs.showHomeBilibiliCard,
        showPodcast = prefs.showHomePodcastCard
    )
    val nativeAvailable = startupHomeAvailability(
        internationalizationEnabled, activeInternationalLayout,
        homeHasRecentUsage.takeIf { homeUsageSnapshot.isLoaded }, domesticHomeAvailable
    )
    val localOnly = rememberLocalOnlySetting()
    val homeAvailable = when {
        // 收起首页以后也不用再问模组有没有首页内容，那一问可能会联网
        localOnly -> false
        nativeAvailable == false -> rememberHomeHeldByMods()
        else -> nativeAvailable
    }
    return AppHomeAvailability(
        usageSnapshot = homeUsageSnapshot,
        hasRecentUsage = homeHasRecentUsage,
        available = homeAvailable,
        showHomeTab = homeAvailable != false,
        showExploreTab = !localOnly
    )
}
