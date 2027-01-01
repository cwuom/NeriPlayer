package moe.ouom.neriplayer.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import android.content.Context
import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutAction
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.navigation.StartDestinationSnapshot
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.navigation.launcherShortcutMainTabRoute
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.navigation.AppNavigationSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabGlassOwner
import moe.ouom.neriplayer.ui.navigation.localPlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.playbackSourceNavigationAction
import moe.ouom.neriplayer.ui.navigation.rememberStartupNavigationRoutes
import moe.ouom.neriplayer.ui.navigation.resolveMainStartDestination
import moe.ouom.neriplayer.ui.navigation.shownMainTabRoute
import moe.ouom.neriplayer.ui.screen.host.rememberHomeHostRuntimeState
import moe.ouom.neriplayer.ui.navigation.rememberSettingsShortcut
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.R as AppR

private const val LAUNCHER_SHORTCUT_PLAYLIST_READY_TIMEOUT_MS = 5000L

/** 主题与玻璃效果在场景里的呈现参数；不含随歌曲变化的取色，否则换歌会带着所有标签页一起重组 */
@Stable
internal data class AppSceneTheme(
    val isDark: Boolean,
    val themeMode: ThemeMode,
    val themeModeRequester: AppThemeModeRequester,
    val themeReveal: AppThemeRevealState,
    val effectiveBackgroundImageAlpha: Float,
    val palette: AppThemePalette,
    val glass: AppGlassEffects,
    val sharedCoverFlight: SharedCoverFlightState
)

/** 主界面级弹窗的请求；只有外层允许时才真正显示 */
internal data class AppGlobalDialogs(
    val trafficRiskRequest: TrafficRiskDownloadRequest?,
    val onTrafficRiskRequestHandled: () -> Unit,
    val downloadQualityRequest: DownloadQualityRequest?,
    val usbBackgroundPrompt: UsbBackgroundPermissionPromptState,
    val canShow: Boolean
) {
    /** 现在该显示的音质选择，流量提醒开着时先等它 */
    val shownDownloadQualityRequest: DownloadQualityRequest?
        get() = downloadQualityRequest.takeIf { canShow && trafficRiskRequest == null }
}

/** 启动时同步读到的快照，只用作首帧和设置页的初值 */
@Immutable
internal data class AppStartupSnapshots(
    val theme: ThemePreferenceSnapshot,
    val startDestination: StartDestinationSnapshot?,
    val playbackPreferences: PlaybackPreferenceSnapshot
)

/**
 * 主题内的导航宿主：恢复导航起点、维护主标签页选择、处理启动器快捷方式，
 * 再把场景交给 [NeriAppScene]，主标签页内容交给 [AppMainTabRoute]
 */
@Composable
internal fun NeriAppNavigationHost(
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    home: AppHomeAvailability,
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    visuals: AppPlaybackVisuals,
    sceneTheme: AppSceneTheme,
    startup: AppStartupSnapshots,
    globalDialogs: AppGlobalDialogs,
    repo: SettingsRepository,
    scope: CoroutineScope,
    context: Context,
    composeResources: Resources,
    lifecycleOwner: LifecycleOwner,
    lifecycleResumed: Boolean,
    offlineMode: Boolean,
    launcherShortcutRequest: LauncherShortcutRequest?,
    playbackBootstrapReady: Boolean,
    onLauncherShortcutRequestConsumed: (LauncherShortcutRequest) -> Unit,
    onBackgroundImageAlphaPreview: (Float?) -> Unit,
    onNowPlayingVisibilityChanged: (Boolean) -> Unit,
    onPhoneLandscapeBack: (() -> Unit)?,
    onLanguageChanged: (LanguageManager.Language) -> Unit
) {
    val coherentFeedbackEnabled = prefs.coherentFeedbackEnabled
    val showHomeTab = home.showHomeTab
    // 恢复导航栈时保留原起点，避免启动页偏好变化后 popUpTo 找不到栈内目标
    val routes = rememberStartupNavigationRoutes(
        prefs.defaultStartDestination, startup.startDestination, home.available, prefs.devModeEnabled, home.showExploreTab
    ) ?: return
    val navHostStartDestination = routes.graphRoot
    val currentDefaultStartDestination = routes.preferred
    val navController = rememberNavController()
    // 切换标签页和打开播放页时本函数不应重组，路由和播放页开合只传读取方式，由用到它的地方去读
    val navigationVisibility = rememberAppNavigationVisibility(navController, lifecycleOwner)
    val currentRoute = remember(navigationVisibility) { { navigationVisibility.value.currentRoute } }
    val mainTabNavigationMotion = rememberMainTabNavigationMotion(navigationVisibility, coherentFeedbackEnabled)
    val mainTabDetailContentHeightPx = remember {
        mutableIntStateOf(0)
    }
    val effectiveStartDestination = remember(
        currentDefaultStartDestination,
        showHomeTab,
        home.showExploreTab,
        prefs.devModeEnabled
    ) {
        resolveMainStartDestination(
            preferredRoute = currentDefaultStartDestination,
            showHomeTab = showHomeTab,
            devModeEnabled = prefs.devModeEnabled,
            showExploreTab = home.showExploreTab
        )
    }
    val mainTabs = rememberAppMainTabNavigator(navController, navHostStartDestination, currentRoute)
    val openMainTab: (String) -> Unit = {
        mainTabs.navigate(shownMainTabRoute(it, home.showExploreTab, effectiveStartDestination))
    }
    val activeAdvancedGlassOwners = remember(navigationVisibility, mainTabs) {
        derivedStateOf(structuralEqualityPolicy()) {
            navigationVisibility.value.owners +
                mainTabs.transitionState.visibleGlassOwners +
                MainTabGlassOwner(mainTabs.selectedRoute)
        }
    }
    AppLauncherShortcutEffect(
        launcherShortcutRequest = launcherShortcutRequest,
        playbackBootstrapReady = playbackBootstrapReady,
        nowPlaying = nowPlaying,
        playback = playback,
        context = context,
        composeResources = composeResources,
        navigateToMainTab = openMainTab,
        onRequestConsumed = onLauncherShortcutRequestConsumed
    )
    val detail = remember(navController, nowPlaying) {
        AppDetailNavigator(navController, nowPlaying)
    }
    LyricsAlbumReturnEffect(currentRoute, nowPlaying)
    PageTraceEffect(currentRoute, mainTabs, nowPlaying, offlineMode)
    val bottomBarItems = remember(showHomeTab, home.showExploreTab, prefs.devModeEnabled) {
        appMainTabItems(showHomeTab, prefs.devModeEnabled, home.showExploreTab)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val homeHostRuntimeState = rememberHomeHostRuntimeState()
    // 首页没有留在后面时也要停，它的数据比页面活得久
    LaunchedEffect(showHomeTab) { if (!showHomeTab) homeHostRuntimeState.stage.pause() }
    val settingsShortcut = rememberSettingsShortcut()

    val navigationSceneRenderer = remember(
        sceneTheme.glass.controller,
        prefs.backgroundImageUri,
        prefs.backgroundImageBlur,
        sceneTheme.effectiveBackgroundImageAlpha,
        coherentFeedbackEnabled,
        navigationVisibility,
        mainTabNavigationMotion
    ) {
        AppNavigationSceneRenderer(
            advancedGlassController = sceneTheme.glass.controller,
            backgroundImageUri = prefs.backgroundImageUri,
            backgroundImageBlur = prefs.backgroundImageBlur,
            effectiveBackgroundImageAlpha = sceneTheme.effectiveBackgroundImageAlpha,
            coherentFeedbackEnabled = coherentFeedbackEnabled,
            currentRoute = currentRoute,
            visibleNavigationRoutes = { navigationVisibility.value.routes },
            mainTabNavigationMotion = mainTabNavigationMotion
        )
    }

    val backgroundMode = resolveNowPlayingBackgroundMode(
        prefs.nowPlayingDynamicBackgroundEnabled,
        prefs.nowPlayingCoverBlurBackgroundEnabled,
        prefs.nowPlayingAudioReactiveEnabled
    )

    NowPlayingPresentationEffects(
        nowPlayingShown = { nowPlaying.show },
        lifecycleResumed = lifecycleResumed,
        audioReactiveEnabled = backgroundMode.audioReactive,
        keepScreenOn = prefs.nowPlayingKeepScreenOn,
        overlayMounted = { nowPlaying.overlayMounted }
    )

    val onOpenCurrentPlaybackSource = playbackSourceNavigationAction(
        nowPlaying.sourceRoute,
        detail::navigateToPlaybackSourceRoute
    )

    NeriAppScene(
        prefs = prefs,
        style = style,
        nowPlaying = nowPlaying,
        visuals = visuals,
        sceneTheme = sceneTheme,
        globalDialogs = globalDialogs,
        playback = playback,
        detail = detail,
        mainTabs = mainTabs,
        navController = navController,
        navigationVisibility = navigationVisibility,
        navHostStartDestination = navHostStartDestination,
        effectiveStartDestination = effectiveStartDestination,
        showHomeTab = showHomeTab,
        activeAdvancedGlassOwners = activeAdvancedGlassOwners,
        bottomBarItems = bottomBarItems,
        snackbarHostState = snackbarHostState,
        navigationSceneRenderer = navigationSceneRenderer,
        mainTabNavigationMotion = mainTabNavigationMotion,
        mainTabDetailContentHeightPx = mainTabDetailContentHeightPx,
        backgroundMode = backgroundMode,
        offlineMode = offlineMode,
        coherentFeedbackEnabled = coherentFeedbackEnabled,
        onMainTabClicked = mainTabs::onClicked,
        onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
        onNowPlayingVisibilityChanged = onNowPlayingVisibilityChanged,
        onPhoneLandscapeBack = onPhoneLandscapeBack,
        repo = repo,
        scope = scope,
        context = context
    ) { route ->
        AppMainTabRoute(
            route = route,
            prefs = prefs,
            home = home,
            nowPlaying = nowPlaying,
            playback = playback,
            sceneTheme = sceneTheme,
            startup = startup,
            mainTabs = mainTabs,
            detail = detail,
            navController = navController,
            navigationSceneRenderer = navigationSceneRenderer,
            homeHostRuntimeState = homeHostRuntimeState,
            settingsShortcut = settingsShortcut,
            currentDefaultStartDestination = currentDefaultStartDestination,
            showHomeTab = showHomeTab,
            offlineMode = offlineMode,
            coherentFeedbackEnabled = coherentFeedbackEnabled,
            snackbarHostState = snackbarHostState,
            repo = repo,
            scope = scope,
            context = context,
            composeResources = composeResources,
            navigateToMainTab = openMainTab,
            onBackgroundImageAlphaPreview = onBackgroundImageAlphaPreview,
            onLanguageChanged = onLanguageChanged
        )
    }
}

/** 路由是不带参数的模板，按顺序记下来就能还原用户走到问题现场的路径 */
@Composable
private fun PageTraceEffect(
    currentRoute: () -> String?,
    mainTabs: AppMainTabNavigator,
    nowPlaying: AppNowPlayingState,
    offlineMode: Boolean
) {
    val route = currentRoute()
    val mainTab = mainTabs.selectedRoute
    val nowPlayingShown = nowPlaying.show
    LaunchedEffect(route, mainTab, nowPlayingShown, offlineMode) {
        NPLogger.d("NERI-App", "Page shown: route=$route, tab=$mainTab, nowPlaying=$nowPlayingShown, offline=$offlineMode")
    }
}

/**
 * 处理启动器快捷方式：等播放器引导完成后切换主标签页、继续播放或随机播放收藏
 * 收藏歌单最多等待 [LAUNCHER_SHORTCUT_PLAYLIST_READY_TIMEOUT_MS]，未就绪按空歌单处理
 */
@Composable
internal fun AppLauncherShortcutEffect(
    launcherShortcutRequest: LauncherShortcutRequest?,
    playbackBootstrapReady: Boolean,
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    context: Context,
    composeResources: Resources,
    navigateToMainTab: (String) -> Unit,
    onRequestConsumed: (LauncherShortcutRequest) -> Unit
) {
    val latestOnLauncherShortcutRequestConsumed by rememberUpdatedState(onRequestConsumed)
    // 收藏歌单最长要等几秒，期间用户可能切了标签页，导航要按切换后的当前路由判断
    val latestNavigateToMainTab by rememberUpdatedState(navigateToMainTab)
    fun showLauncherShortcutToast(messageRes: Int) {
        AppFeedback.showToast(
            context = context,
            message = composeResources.getString(messageRes)
        )
    }
    LaunchedEffect(launcherShortcutRequest, playbackBootstrapReady) {
        val request = launcherShortcutRequest ?: return@LaunchedEffect
        if (!playbackBootstrapReady) return@LaunchedEffect

        NPLogger.i("NERI-App", "Handling launcher shortcut: action=${request.action}, hasItems=${PlayerManager.hasItems()}")
        launcherShortcutMainTabRoute(request.action)?.let { route ->
            // 播放页盖着时不收起来，就看不到要打开的那一页
            nowPlaying.show = false
            latestNavigateToMainTab(route)
            latestOnLauncherShortcutRequestConsumed(request)
            return@LaunchedEffect
        }

        when (request.action) {
            LauncherShortcutAction.ContinuePlayback -> {
                if (PlayerManager.hasItems()) {
                    nowPlaying.show = true
                    PlayerManager.play()
                    playback.scheduleAudioServiceStart(
                        "launcher_shortcut_continue_playback",
                        true
                    )
                } else {
                    latestNavigateToMainTab(Destinations.Library.route)
                    showLauncherShortcutToast(
                        AppR.string.launcher_shortcut_no_resumable_queue
                    )
                }
            }
            LauncherShortcutAction.ShuffleFavorites -> {
                val playlistsReady = withTimeoutOrNull(
                    LAUNCHER_SHORTCUT_PLAYLIST_READY_TIMEOUT_MS.milliseconds
                ) {
                    PlayerManager.localPlaylistsReadyFlow.first { ready -> ready }
                } == true
                val favoritesSongs = if (playlistsReady) {
                    FavoritesPlaylist
                        .firstOrNull(PlayerManager.playlistsFlow.value, context)
                        ?.songs
                        .orEmpty()
                } else {
                    emptyList()
                }
                NPLogger.i("NERI-App", "Shuffle favorites shortcut: playlistsReady=$playlistsReady, songs=${favoritesSongs.size}")
                if (favoritesSongs.isEmpty()) {
                    latestNavigateToMainTab(Destinations.Library.route)
                    showLauncherShortcutToast(
                        AppR.string.launcher_shortcut_favorites_empty
                    )
                } else {
                    PlayerManager.setShuffle(true)
                    playback.playSongsAndOpenNowPlaying(
                        songs = favoritesSongs,
                        index = playAllStartIndex(favoritesSongs, shuffled = true),
                        sourceRoute = localPlaylistSourceRoute(
                            FavoritesPlaylist.SYSTEM_ID
                        )
                    )
                }
            }
            LauncherShortcutAction.OpenExplore,
            LauncherShortcutAction.OpenLibrary,
            LauncherShortcutAction.OpenSettings -> Unit
        }

        latestOnLauncherShortcutRequestConsumed(request)
    }
}
