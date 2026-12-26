package moe.ouom.neriplayer.ui.tv.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.AppGlobalDialogs
import moe.ouom.neriplayer.ui.AppHomeAvailability
import moe.ouom.neriplayer.ui.AppLauncherShortcutEffect
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.AppPlaybackVisuals
import moe.ouom.neriplayer.ui.NeriAppGlobalDialogs
import moe.ouom.neriplayer.ui.NeriAppPreferences
import moe.ouom.neriplayer.ui.car.CarApp
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLineSpacingScale
import moe.ouom.neriplayer.ui.tv.home.TvHomeModules
import moe.ouom.neriplayer.ui.tv.settings.LocalTvLanguageChange

/** 把应用根部的状态接到电视或车机界面上，对应手机的 NeriAppNavigationHost */
@Composable
internal fun TvAppHost(
    car: Boolean,
    prefs: NeriAppPreferences,
    home: AppHomeAvailability,
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    visuals: AppPlaybackVisuals,
    globalDialogs: AppGlobalDialogs,
    repo: SettingsRepository,
    scope: CoroutineScope,
    lifecycleResumed: Boolean,
    offlineMode: Boolean,
    launcherShortcutRequest: LauncherShortcutRequest?,
    playbackBootstrapReady: Boolean,
    onLauncherShortcutRequestConsumed: (LauncherShortcutRequest) -> Unit,
    onLanguageChanged: (LanguageManager.Language) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state = TvAppState(
        usage = home.usageSnapshot,
        modules = prefs.tvHomeModules(),
        nowPlaying = nowPlaying,
        playback = playback,
        visual = visuals.visual,
        offlineMode = offlineMode,
        lifecycleResumed = lifecycleResumed,
        keepScreenOn = prefs.nowPlayingKeepScreenOn
    )
    CompositionLocalProvider(
        LocalLyricLineSpacingScale provides prefs.lyricLineSpacingScale,
        LocalTvLanguageChange provides { language ->
            LanguageManager.setLanguage(context, language)
            onLanguageChanged(language)
        }
    ) {
        val shortcuts: @Composable ((String) -> Unit) -> Unit = { navigate ->
            AppLauncherShortcutEffect(
                launcherShortcutRequest = launcherShortcutRequest,
                playbackBootstrapReady = playbackBootstrapReady,
                nowPlaying = nowPlaying,
                playback = playback,
                context = context,
                composeResources = resources,
                navigateToMainTab = navigate,
                onRequestConsumed = onLauncherShortcutRequestConsumed
            )
        }
        val dialogs = @Composable { NeriAppGlobalDialogs(globalDialogs, context, scope, repo) }
        if (car) CarApp(state, shortcuts, dialogs) else TvApp(state, shortcuts, dialogs)
    }
}

internal fun NeriAppPreferences.tvHomeModules(): TvHomeModules {
    val international = internationalHomeLayout.takeIf { internationalizationEnabled == true }
    if (international != null) {
        val visible = international.visibleSections
        return TvHomeModules(
            showContinue = InternationalHomeSectionIds.CONTINUE in visible,
            showInternationalFeed = InternationalHomeSectionIds.FEED in visible || InternationalHomeSectionIds.SPOTLIGHT in visible
        )
    }
    return TvHomeModules(
        showContinue = showHomeContinueCard,
        visible = buildSet {
            if (showHomeTrendingCard) add(HomeMajorSectionIds.TRENDING)
            if (showHomeRadarCard) add(HomeMajorSectionIds.RADAR)
            if (showHomeRecommendedCard) add(HomeMajorSectionIds.RECOMMENDED)
            if (showHomePodcastCard) add(HomeMajorSectionIds.PODCAST)
            if (showHomeBilibiliCard) add(HomeMajorSectionIds.BILIBILI)
        }
    )
}
