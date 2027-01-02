package moe.ouom.neriplayer.ui.settings.route

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

internal data class AppThemeSettingsState(
    val dynamicColorEnabled: Boolean,
    val devModeEnabled: Boolean,
    val themeSeedColor: String,
    val themeColorPalette: List<String>,
    val themePaletteStyleValue: String
)

internal data class AppVisualBlurSettingsState(
    val themeColorSpecValue: String,
    val advancedBlurEnabled: Boolean,
    val enhancedAdvancedBlurEnabled: Boolean,
    val enhancedAdvancedBlurRadiusDp: Float,
    val advancedBlurQuality: AdvancedBlurQuality
)

internal data class AppVisualBackgroundSettingsState(
    val uiDensityScale: Float,
    val backgroundImageUri: String?,
    val backgroundImageBlur: Float,
    val customFontPath: String? = null,
    val customFontName: String? = null
)

internal data class AppLyricPresentationSettingsState(
    val lyricBlurEnabled: Boolean,
    val lyricBlurAmount: Float,
    val floatingLyricsPreferences: FloatingLyricsPreferences,
    val lyricFontScales: LyricFontScales,
    val lyricLineSpacingScale: Float
)

internal data class AppLyricOffsetsSettingsState(
    val cloudMusicLyricDefaultOffsetMs: Long,
    val qqMusicLyricDefaultOffsetMs: Long,
    val kugouLyricDefaultOffsetMs: Long,
    val lrclibLyricDefaultOffsetMs: Long,
    val amllTtmlLyricDefaultOffsetMs: Long,
    val biliCcSubtitleLyricDefaultOffsetMs: Long
)

internal data class AppNowPlayingVisualSettingsState(
    val nowPlayingAudioReactiveEnabled: Boolean,
    val nowPlayingDynamicBackgroundEnabled: Boolean,
    val nowPlayingCoverBlurBackgroundEnabled: Boolean,
    val nowPlayingCoverBlurAmount: Float,
    val nowPlayingCoverBlurDarken: Float
)

internal data class AppPlaybackFadeSettingsState(
    val playbackFadeIn: Boolean,
    val playbackCrossfadeNext: Boolean,
    val playbackFadeInDurationMs: Long,
    val playbackFadeOutDurationMs: Long,
    val playbackCrossfadeInDurationMs: Long
)

internal data class AppPlaybackOutputSettingsState(
    val playbackCrossfadeOutDurationMs: Long,
    val playbackVolumeNormalizationEnabled: Boolean,
    val playbackHighResolutionOutputEnabled: Boolean,
    val playbackVolumeBalance: Float,
    val usbExclusivePlayback: Boolean
)

internal data class AppPlaybackContinuitySettingsState(
    val sleepTimerFinishCurrentOnExpiry: Boolean,
    val keepLastPlaybackProgress: Boolean,
    val rememberLongFormPlaybackProgress: Boolean,
    val keepPlaybackModeState: Boolean,
    val stopOnBluetoothDisconnect: Boolean
)

internal data class AppPlaybackSourcesSettingsState(
    val neteaseAutoSourceSwitch: Boolean,
    val neteaseLocalSourceFallback: Boolean,
    val allowMixedPlayback: Boolean,
    val preemptAudioFocus: Boolean
)

internal data class AppDefaultAudioQualitySettingsState(
    val preferredQuality: String,
    val youtubePreferredQuality: String,
    val biliPreferredQuality: String,
    val mobileDataFollowDefaultAudioQuality: Boolean
)

internal data class AppMobileAudioQualitySettingsState(
    val mobileDataNeteaseAudioQuality: String,
    val mobileDataYouTubeAudioQuality: String,
    val mobileDataBiliAudioQuality: String
)

internal data class AppHomeCardsSettingsState(
    val showHomeContinueCard: Boolean,
    val showHomeTrendingCard: Boolean,
    val showHomeRadarCard: Boolean,
    val showHomeRecommendedCard: Boolean,
    val showHomeBilibiliCard: Boolean,
    val showHomePodcastCard: Boolean = true,
    /** 网易云播客的总开关。关着时首页没有这一栏，也不用调它的位置 */
    val podcastEnabled: Boolean = true,
    val majorOrder: List<String> = moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds.DEFAULT_ORDER,
    val trendingOrder: List<String> = moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds.DEFAULT_ORDER,
    val trendingHidden: Set<String> = emptySet(),
    val radarOrder: List<String> = moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds.DEFAULT_ORDER,
    val radarHidden: Set<String> = emptySet(),
    val recommendedOrder: List<String> = moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds.DEFAULT_ORDER,
    val recommendedHidden: Set<String> = emptySet(),
    val podcastOrder: List<String> = moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds.DEFAULT_ORDER,
    val podcastHidden: Set<String> = emptySet(),
    val internationalLayout: InternationalHomeLayout = InternationalHomeLayout()
)

internal data class AppStorageSettingsState(
    val bypassProxy: Boolean,
    val downloadDirectoryUri: String?,
    val downloadFileNameTemplate: String?,
    val maxCacheSizeBytes: Long
)

internal data class AppAppearanceSettingsState(
    val theme: AppThemeSettingsState,
    val visualBlur: AppVisualBlurSettingsState,
    val visualBackground: AppVisualBackgroundSettingsState,
    val nowPlayingVisual: AppNowPlayingVisualSettingsState
)

internal data class AppLyricsSettingsState(
    val lyricPresentation: AppLyricPresentationSettingsState,
    val lyricOffsets: AppLyricOffsetsSettingsState
)

internal data class AppPlaybackSettingsState(
    val playbackFade: AppPlaybackFadeSettingsState,
    val playbackOutput: AppPlaybackOutputSettingsState,
    val playbackContinuity: AppPlaybackContinuitySettingsState,
    val playbackSources: AppPlaybackSourcesSettingsState,
    val defaultAudioQuality: AppDefaultAudioQualitySettingsState,
    val mobileAudioQuality: AppMobileAudioQualitySettingsState,
    val usbExclusivePreferences: UsbExclusivePreferences
)

internal data class AppOtherSettingsState(
    val homeCards: AppHomeCardsSettingsState,
    val storage: AppStorageSettingsState,
    val internationalizationEnabled: Boolean,
    val contentRegion: ContentRegion = ContentRegion.AUTOMATIC
)

private data class AppPlaybackSettingsCore(
    val fade: AppPlaybackFadeSettingsState,
    val output: AppPlaybackOutputSettingsState,
    val continuity: AppPlaybackContinuitySettingsState,
    val sources: AppPlaybackSourcesSettingsState,
    val quality: AppDefaultAudioQualitySettingsState
)

internal data class AppSettingsRouteState(
    val appearance: AppAppearanceSettingsState,
    val lyrics: AppLyricsSettingsState,
    val playback: AppPlaybackSettingsState,
    val other: AppOtherSettingsState
)

private fun themeSettingsFlow(repo: SettingsRepository): Flow<AppThemeSettingsState> =
    combine(
        repo.dynamicColorFlow,
        repo.devModeEnabledFlow,
        repo.themeSeedColorFlow,
        repo.themeColorPaletteFlow,
        repo.themePaletteStyleFlow
    ) { v0, v1, v2, v3, v4 ->
        AppThemeSettingsState(v0, v1, v2, v3, v4)
    }

private fun visualBlurSettingsFlow(repo: SettingsRepository): Flow<AppVisualBlurSettingsState> =
    combine(
        repo.themeColorSpecFlow,
        repo.advancedBlurEnabledFlow,
        repo.enhancedAdvancedBlurEnabledFlow,
        repo.enhancedAdvancedBlurRadiusDpFlow,
        repo.advancedBlurQualityFlow
    ) { v0, v1, v2, v3, v4 ->
        AppVisualBlurSettingsState(v0, v1, v2, v3, v4)
    }

private fun visualBackgroundSettingsFlow(repo: SettingsRepository): Flow<AppVisualBackgroundSettingsState> =
    combine(
        repo.uiDensityScaleFlow,
        repo.backgroundImageUriFlow,
        repo.backgroundImageBlurFlow,
        repo.customFontPathFlow,
        repo.customFontNameFlow
    ) { v0, v1, v2, v3, v4 ->
        AppVisualBackgroundSettingsState(v0, v1, v2, v3, v4)
    }

private fun lyricPresentationSettingsFlow(repo: SettingsRepository): Flow<AppLyricPresentationSettingsState> =
    combine(
        repo.lyricBlurEnabledFlow,
        repo.lyricBlurAmountFlow,
        repo.floatingLyricsPreferencesFlow,
        repo.lyricFontScalesFlow,
        repo.lyricLineSpacingScaleFlow
    ) { v0, v1, v2, v3, v4 ->
        AppLyricPresentationSettingsState(v0, v1, v2, v3, v4)
    }

private data class LyricOffsetValues(
    val cloudMusic: Long,
    val qqMusic: Long,
    val kugou: Long,
    val lrclib: Long,
    val amllTtml: Long
)

private fun lyricOffsetsSettingsFlow(repo: SettingsRepository): Flow<AppLyricOffsetsSettingsState> =
    combine(
        combine(
            repo.cloudMusicLyricDefaultOffsetMsFlow,
            repo.qqMusicLyricDefaultOffsetMsFlow,
            repo.kugouLyricDefaultOffsetMsFlow,
            repo.lrclibLyricDefaultOffsetMsFlow,
            repo.amllTtmlLyricDefaultOffsetMsFlow
        ) { v0, v1, v2, v3, v4 ->
            LyricOffsetValues(v0, v1, v2, v3, v4)
        },
        repo.biliCcSubtitleLyricDefaultOffsetMsFlow
    ) { offsets, biliCcSubtitle ->
        AppLyricOffsetsSettingsState(
            cloudMusicLyricDefaultOffsetMs = offsets.cloudMusic,
            qqMusicLyricDefaultOffsetMs = offsets.qqMusic,
            kugouLyricDefaultOffsetMs = offsets.kugou,
            lrclibLyricDefaultOffsetMs = offsets.lrclib,
            amllTtmlLyricDefaultOffsetMs = offsets.amllTtml,
            biliCcSubtitleLyricDefaultOffsetMs = biliCcSubtitle
        )
    }

private fun nowPlayingVisualSettingsFlow(repo: SettingsRepository): Flow<AppNowPlayingVisualSettingsState> =
    combine(
        repo.nowPlayingAudioReactiveEnabledFlow,
        repo.nowPlayingDynamicBackgroundEnabledFlow,
        repo.nowPlayingCoverBlurBackgroundEnabledFlow,
        repo.nowPlayingCoverBlurAmountFlow,
        repo.nowPlayingCoverBlurDarkenFlow
    ) { v0, v1, v2, v3, v4 ->
        AppNowPlayingVisualSettingsState(v0, v1, v2, v3, v4)
    }

private fun playbackFadeSettingsFlow(repo: SettingsRepository): Flow<AppPlaybackFadeSettingsState> =
    combine(
        repo.playbackFadeInFlow,
        repo.playbackCrossfadeNextFlow,
        repo.playbackFadeInDurationMsFlow,
        repo.playbackFadeOutDurationMsFlow,
        repo.playbackCrossfadeInDurationMsFlow
    ) { v0, v1, v2, v3, v4 ->
        AppPlaybackFadeSettingsState(v0, v1, v2, v3, v4)
    }

private fun playbackOutputSettingsFlow(repo: SettingsRepository): Flow<AppPlaybackOutputSettingsState> =
    combine(
        repo.playbackCrossfadeOutDurationMsFlow,
        repo.playbackVolumeNormalizationEnabledFlow,
        repo.playbackHighResolutionOutputEnabledFlow,
        repo.playbackVolumeBalanceFlow,
        repo.usbExclusivePlaybackFlow
    ) { v0, v1, v2, v3, v4 ->
        AppPlaybackOutputSettingsState(v0, v1, v2, v3, v4)
    }

private fun playbackContinuitySettingsFlow(repo: SettingsRepository): Flow<AppPlaybackContinuitySettingsState> =
    combine(
        repo.sleepTimerFinishCurrentOnExpiryFlow,
        repo.keepLastPlaybackProgressFlow,
        repo.rememberLongFormPlaybackProgressFlow,
        repo.keepPlaybackModeStateFlow,
        repo.stopOnBluetoothDisconnectFlow
    ) { v0, v1, v2, v3, v4 ->
        AppPlaybackContinuitySettingsState(v0, v1, v2, v3, v4)
    }

private fun playbackSourcesSettingsFlow(repo: SettingsRepository): Flow<AppPlaybackSourcesSettingsState> =
    combine(
        repo.neteaseAutoSourceSwitchFlow,
        repo.neteaseLocalSourceFallbackFlow,
        repo.allowMixedPlaybackFlow,
        repo.preemptAudioFocusFlow
    ) { v0, v1, v2, v3 ->
        AppPlaybackSourcesSettingsState(v0, v1, v2, v3)
    }

private fun defaultAudioQualitySettingsFlow(repo: SettingsRepository): Flow<AppDefaultAudioQualitySettingsState> =
    combine(
        repo.audioQualityFlow,
        repo.youtubeAudioQualityFlow,
        repo.biliAudioQualityFlow,
        repo.mobileDataFollowDefaultAudioQualityFlow
    ) { v0, v1, v2, v3 ->
        AppDefaultAudioQualitySettingsState(v0, v1, v2, v3)
    }

private fun mobileAudioQualitySettingsFlow(repo: SettingsRepository): Flow<AppMobileAudioQualitySettingsState> =
    combine(
        repo.mobileDataNeteaseAudioQualityFlow,
        repo.mobileDataYouTubeAudioQualityFlow,
        repo.mobileDataBiliAudioQualityFlow
    ) { v0, v1, v2 ->
        AppMobileAudioQualitySettingsState(v0, v1, v2)
    }

private fun homeCardsSettingsFlow(repo: SettingsRepository): Flow<AppHomeCardsSettingsState> {
    val baseFlows = combine(
        repo.homeCardContinueFlow,
        repo.homeCardTrendingFlow,
        repo.homeCardRadarFlow,
        repo.homeCardRecommendedFlow,
        repo.homeCardBilibiliFlow
    ) { continueEnabled: Boolean, trending: Boolean, radar: Boolean, recommended: Boolean, bilibili: Boolean ->
        HomeMajorVisibility(
            continueEnabled = continueEnabled,
            trending = trending,
            radar = radar,
            recommended = recommended,
            bilibili = bilibili,
            majorOrder = HomeMajorDefaultOrder
        )
    }
    val majorFlows = combine(
        baseFlows,
        repo.homeMajorOrderFlow,
        repo.homeCardPodcastFlow,
        repo.neteasePodcastEnabledFlow
    ) { base, majorOrder, podcast, podcastEnabled -> base.copy(majorOrder = majorOrder, podcast = podcast, podcastEnabled = podcastEnabled) }
    val trendingFlows = combine(
        repo.homeTrendingOrderFlow,
        repo.homeTrendingHiddenFlow
    ) { order, hidden -> order to hidden }
    val radarFlows = combine(
        repo.homeRadarOrderFlow,
        repo.homeRadarHiddenFlow
    ) { order, hidden -> order to hidden }
    val recommendedFlows = combine(
        repo.homeRecommendedOrderFlow,
        repo.homeRecommendedHiddenFlow
    ) { order, hidden -> order to hidden }
    val podcastFlows = combine(
        repo.homePodcastOrderFlow,
        repo.homePodcastHiddenFlow
    ) { order, hidden -> order to hidden }
    return combine(
        majorFlows,
        trendingFlows,
        radarFlows,
        combine(recommendedFlows, podcastFlows, ::Pair),
        repo.internationalHomeLayoutFlow
    ) { major, trending, radar, (recommended, podcast), internationalLayout ->
        AppHomeCardsSettingsState(
            showHomeContinueCard = major.continueEnabled,
            showHomeTrendingCard = major.trending,
            showHomeRadarCard = major.radar,
            showHomeRecommendedCard = major.recommended,
            showHomePodcastCard = major.podcast,
            podcastEnabled = major.podcastEnabled,
            showHomeBilibiliCard = major.bilibili,
            majorOrder = major.majorOrder,
            trendingOrder = trending.first,
            trendingHidden = trending.second,
            radarOrder = radar.first,
            radarHidden = radar.second,
            recommendedOrder = recommended.first,
            recommendedHidden = recommended.second,
            podcastOrder = podcast.first,
            podcastHidden = podcast.second,
            internationalLayout = internationalLayout
        )
    }
}

private data class HomeMajorVisibility(
    val continueEnabled: Boolean,
    val trending: Boolean,
    val radar: Boolean,
    val recommended: Boolean,
    val bilibili: Boolean,
    val majorOrder: List<String>,
    val podcast: Boolean = true,
    val podcastEnabled: Boolean = true
)

private val HomeMajorDefaultOrder: List<String> =
    moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds.DEFAULT_ORDER

private fun storageSettingsFlow(repo: SettingsRepository): Flow<AppStorageSettingsState> =
    combine(
        repo.bypassProxyFlow,
        repo.downloadDirectoryUriFlow,
        repo.downloadFileNameTemplateFlow,
        repo.maxCacheSizeBytesFlow
    ) { v0, v1, v2, v3 ->
        AppStorageSettingsState(v0, v1, v2, v3)
    }

internal fun appSettingsRouteStateFlow(repo: SettingsRepository): Flow<AppSettingsRouteState> {
    val appearance = combine(themeSettingsFlow(repo), visualBlurSettingsFlow(repo), visualBackgroundSettingsFlow(repo), nowPlayingVisualSettingsFlow(repo)) { theme, visualBlur, visualBackground, nowPlayingVisual ->
        AppAppearanceSettingsState(theme, visualBlur, visualBackground, nowPlayingVisual)
    }
    val lyrics = combine(lyricPresentationSettingsFlow(repo), lyricOffsetsSettingsFlow(repo)) { lyricPresentation, lyricOffsets ->
        AppLyricsSettingsState(lyricPresentation, lyricOffsets)
    }
    val playbackCore = combine(
        playbackFadeSettingsFlow(repo), playbackOutputSettingsFlow(repo),
        playbackContinuitySettingsFlow(repo), playbackSourcesSettingsFlow(repo),
        defaultAudioQualitySettingsFlow(repo)
    ) { fade, output, continuity, sources, quality ->
        AppPlaybackSettingsCore(fade, output, continuity, sources, quality)
    }
    val playback = combine(
        playbackCore, mobileAudioQualitySettingsFlow(repo), repo.usbExclusivePreferencesFlow
    ) { core, mobile, usbPreferences ->
        AppPlaybackSettingsState(
            core.fade, core.output, core.continuity, core.sources, core.quality,
            mobile, usbPreferences
        )
    }
    val other = combine(
        homeCardsSettingsFlow(repo), storageSettingsFlow(repo),
        repo.internationalizationEnabledFlow, repo.contentRegionFlow
    ) { homeCards, storage, internationalizationEnabled, contentRegion ->
        AppOtherSettingsState(homeCards, storage, internationalizationEnabled, contentRegion)
    }
    return combine(appearance, lyrics, playback, other) { appearance, lyrics, playback, other ->
        AppSettingsRouteState(appearance, lyrics, playback, other)
    }
}

internal fun initialAppSettingsRouteState(
    initialThemeSnapshot: ThemePreferenceSnapshot,
    startupPlaybackPreferences: PlaybackPreferenceSnapshot,
    initialAdvancedBlurQuality: AdvancedBlurQuality,
    initialLyricFontScales: LyricFontScales
): AppSettingsRouteState = AppSettingsRouteState(
    appearance = AppAppearanceSettingsState(
        theme = AppThemeSettingsState(
            dynamicColorEnabled = initialThemeSnapshot.dynamicColor,
            devModeEnabled = false,
            themeSeedColor = ThemeDefaults.DEFAULT_SEED_COLOR_HEX,
            themeColorPalette = ThemeDefaults.PRESET_COLORS,
            themePaletteStyleValue = ThemeDefaults.DEFAULT_PALETTE_STYLE
        ),
        visualBlur = AppVisualBlurSettingsState(
            themeColorSpecValue = ThemeDefaults.DEFAULT_COLOR_SPEC,
            advancedBlurEnabled = true,
            enhancedAdvancedBlurEnabled = false,
            enhancedAdvancedBlurRadiusDp = DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP,
            advancedBlurQuality = initialAdvancedBlurQuality
        ),
        visualBackground = AppVisualBackgroundSettingsState(
            uiDensityScale = 1.0f,
            backgroundImageUri = null,
            backgroundImageBlur = 0f,
            customFontPath = initialThemeSnapshot.customFontPath,
            customFontName = initialThemeSnapshot.customFontName
        ),
        nowPlayingVisual = AppNowPlayingVisualSettingsState(
            nowPlayingAudioReactiveEnabled = true,
            nowPlayingDynamicBackgroundEnabled = true,
            nowPlayingCoverBlurBackgroundEnabled = false,
            nowPlayingCoverBlurAmount = 1.5f,
            nowPlayingCoverBlurDarken = 0.2f
        )
    ),
    lyrics = AppLyricsSettingsState(
        lyricPresentation = AppLyricPresentationSettingsState(
            lyricBlurEnabled = true,
            lyricBlurAmount = 1.5f,
            floatingLyricsPreferences = FloatingLyricsPreferences(),
            lyricFontScales = initialLyricFontScales,
            lyricLineSpacingScale = DEFAULT_LYRIC_LINE_SPACING_SCALE
        ),
        lyricOffsets = AppLyricOffsetsSettingsState(
            cloudMusicLyricDefaultOffsetMs = startupPlaybackPreferences.cloudMusicLyricDefaultOffsetMs,
            qqMusicLyricDefaultOffsetMs = startupPlaybackPreferences.qqMusicLyricDefaultOffsetMs,
            kugouLyricDefaultOffsetMs = startupPlaybackPreferences.kugouLyricDefaultOffsetMs,
            lrclibLyricDefaultOffsetMs = startupPlaybackPreferences.lrclibLyricDefaultOffsetMs,
            amllTtmlLyricDefaultOffsetMs = startupPlaybackPreferences.amllTtmlLyricDefaultOffsetMs,
            biliCcSubtitleLyricDefaultOffsetMs =
                startupPlaybackPreferences.biliCcSubtitleLyricDefaultOffsetMs
        )
    ),
    playback = AppPlaybackSettingsState(
        playbackFade = AppPlaybackFadeSettingsState(
            playbackFadeIn = startupPlaybackPreferences.playbackFadeIn,
            playbackCrossfadeNext = startupPlaybackPreferences.playbackCrossfadeNext,
            playbackFadeInDurationMs = 500L,
            playbackFadeOutDurationMs = 500L,
            playbackCrossfadeInDurationMs = 500L
        ),
        playbackOutput = AppPlaybackOutputSettingsState(
            playbackCrossfadeOutDurationMs = 500L,
            playbackVolumeNormalizationEnabled = startupPlaybackPreferences.playbackVolumeNormalizationEnabled,
            playbackHighResolutionOutputEnabled = startupPlaybackPreferences.playbackHighResolutionOutputEnabled,
            playbackVolumeBalance = startupPlaybackPreferences.playbackVolumeBalance,
            usbExclusivePlayback = startupPlaybackPreferences.usbExclusivePlayback
        ),
        playbackContinuity = AppPlaybackContinuitySettingsState(
            sleepTimerFinishCurrentOnExpiry = startupPlaybackPreferences.sleepTimerFinishCurrentOnExpiry,
            keepLastPlaybackProgress = true,
            rememberLongFormPlaybackProgress = startupPlaybackPreferences.rememberLongFormPlaybackProgress,
            keepPlaybackModeState = true,
            stopOnBluetoothDisconnect = true
        ),
        playbackSources = AppPlaybackSourcesSettingsState(
            neteaseAutoSourceSwitch = startupPlaybackPreferences.neteaseAutoSourceSwitch,
            neteaseLocalSourceFallback = startupPlaybackPreferences.neteaseLocalSourceFallback,
            allowMixedPlayback = false,
            preemptAudioFocus = startupPlaybackPreferences.preemptAudioFocus
        ),
        defaultAudioQuality = AppDefaultAudioQualitySettingsState(
            preferredQuality = "exhigh",
            youtubePreferredQuality = "high",
            biliPreferredQuality = "high",
            mobileDataFollowDefaultAudioQuality = startupPlaybackPreferences.mobileDataFollowDefaultAudioQuality
        ),
        mobileAudioQuality = AppMobileAudioQualitySettingsState(
            mobileDataNeteaseAudioQuality = startupPlaybackPreferences.mobileDataNeteaseAudioQuality,
            mobileDataYouTubeAudioQuality = startupPlaybackPreferences.mobileDataYouTubeAudioQuality,
            mobileDataBiliAudioQuality = startupPlaybackPreferences.mobileDataBiliAudioQuality
        ),
        usbExclusivePreferences = UsbExclusivePreferences()
    ),
    other = AppOtherSettingsState(
        homeCards = AppHomeCardsSettingsState(
            showHomeContinueCard = true,
            showHomeTrendingCard = true,
            showHomeRadarCard = true,
            showHomeRecommendedCard = true,
            showHomePodcastCard = true,
            showHomeBilibiliCard = true
        ),
        storage = AppStorageSettingsState(
            bypassProxy = true,
            downloadDirectoryUri = null,
            downloadFileNameTemplate = null,
            maxCacheSizeBytes = startupPlaybackPreferences.maxCacheSizeBytes
        ),
        internationalizationEnabled = false
    )
)
