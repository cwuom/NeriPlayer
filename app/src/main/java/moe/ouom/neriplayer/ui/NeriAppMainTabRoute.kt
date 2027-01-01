package moe.ouom.neriplayer.ui

import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.navigation.NavHostController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.debug.appDebugCrashActionOwner
import moe.ouom.neriplayer.ui.navigation.AppNavigationSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.biliPlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.localPlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteaseAlbumSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteasePlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.selectMainTabRouteContent
import moe.ouom.neriplayer.ui.screen.debug.DebugHomeScreen
import moe.ouom.neriplayer.ui.screen.host.ExploreHostScreen
import moe.ouom.neriplayer.ui.screen.host.HomeHostRuntimeState
import moe.ouom.neriplayer.ui.screen.host.HomeHostScreen
import moe.ouom.neriplayer.ui.screen.host.LibraryHostScreen
import moe.ouom.neriplayer.ui.screen.playlist.importer.LocalOpenPlaylistImport
import moe.ouom.neriplayer.ui.screen.recognition.LocalOpenSongRecognition
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LocalPlayLyricHits
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.route.AppSettingsHostEnvironment
import moe.ouom.neriplayer.ui.settings.route.AppSettingsRoute
import moe.ouom.neriplayer.ui.settings.route.isAppSettingsVisible
import moe.ouom.neriplayer.ui.navigation.SettingsShortcut
import moe.ouom.neriplayer.ui.navigation.settingsShortcutReturnRoute
import moe.ouom.neriplayer.R as AppR

/** 主标签页各自的页面入口；页面层按路由保留，这里只负责把主界面的能力接到各页面 */
@Composable
internal fun AppMainTabRoute(
    route: String,
    prefs: NeriAppPreferences,
    home: AppHomeAvailability,
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    sceneTheme: AppSceneTheme,
    startup: AppStartupSnapshots,
    mainTabs: AppMainTabNavigator,
    detail: AppDetailNavigator,
    navController: NavHostController,
    navigationSceneRenderer: AppNavigationSceneRenderer,
    homeHostRuntimeState: HomeHostRuntimeState,
    settingsShortcut: SettingsShortcut,
    currentDefaultStartDestination: String,
    showHomeTab: Boolean,
    offlineMode: Boolean,
    coherentFeedbackEnabled: Boolean,
    snackbarHostState: SnackbarHostState,
    repo: SettingsRepository,
    scope: CoroutineScope,
    context: Context,
    composeResources: Resources,
    navigateToMainTab: (String) -> Unit,
    onBackgroundImageAlphaPreview: (Float?) -> Unit,
    onLanguageChanged: (LanguageManager.Language) -> Unit
) {
    val mainTabReselectDispatcher = mainTabs.reselectDispatcher
    val homeContent: @Composable () -> Unit = {
        HomeHostScreen(
            onOpenHomeSettings = { page ->
                settingsShortcut.open(page, Destinations.Home.route)
                navigateToMainTab(Destinations.Settings.route)
            },
            onYouTubeCreatorClick = detail::navigateToYouTubeMusicCreator,
            showContinueCard = prefs.showHomeContinueCard,
            showTrendingCard = prefs.showHomeTrendingCard,
            showRadarCard = prefs.showHomeRadarCard,
            showRecommendedCard = prefs.showHomeRecommendedCard,
            showBilibiliCard = prefs.showHomeBilibiliCard,
            homeUsageEntries = home.usageSnapshot.entries,
            homeUsageLoaded = home.usageSnapshot.isLoaded,
            offlineMode = home.homeOffline(offlineMode),
            runtimeState = homeHostRuntimeState,
            reselectRequests = mainTabReselectDispatcher.requestsFor(Destinations.Home.route),
            onSongClick = playback::playSongsAndOpenNowPlaying,
            onSongClickWithSourceRoute = playback::playSongsAndOpenNowPlaying,
            onPlayBiliAudioWithSourceRoute = playback::playBiliAudioAndOpenNowPlayingWithSource,
            onPlayBiliPartsWithSourceRoute = playback::playBiliPartsAndOpenNowPlayingWithSource,
            neteasePlaylistSourceRoute = ::neteasePlaylistSourceRoute,
            neteaseAlbumSourceRoute = ::neteaseAlbumSourceRoute,
            biliPlaylistSourceRoute = ::biliPlaylistSourceRoute,
            localPlaylistSourceRoute = ::localPlaylistSourceRoute,
            coherentFeedbackEnabled = coherentFeedbackEnabled,
            renderScene = { sceneMotion, sceneDepth, sceneContent ->
                navigationSceneRenderer.RenderMainTabNavigationScene(sceneMotion, sceneDepth, sceneContent)
            }
        )
    }
    val exploreContent: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalOpenSongRecognition provides { navController.navigate(Destinations.SongRecognition.route) }
        ) {
            ExploreHostScreen(
                onOpenAccounts = {
                    settingsShortcut.open(SettingsPage.Accounts, Destinations.Explore.route)
                    navigateToMainTab(Destinations.Settings.route)
                },
                onOpenYouTubePlaylist = detail::navigateToYouTubeMusicPlaylist,
                onOpenYouTubeCreator = detail::navigateToYouTubeMusicCreator,
                onBiliUploaderClick = detail::navigateToBiliUploader,
                offlineMode = home.exploreOffline(offlineMode),
                onSongClick = playback::playSongsAndOpenNowPlaying,
                onSongClickWithSourceRoute = playback::playSongsAndOpenNowPlaying,
                neteasePlaylistSourceRoute = ::neteasePlaylistSourceRoute,
                onSongPlayPreservingQueue =
                    playback::playSongPreservingQueueAndOpenNowPlaying,
                onSongPlayNext = playback::addSongToQueueNextFromSearch,
                onSongAddToQueueEnd = playback::addSongToQueueEndFromSearch,
                onPlayParts = playback::playBiliPartsAndOpenNowPlaying,
                reselectRequests = mainTabReselectDispatcher.requestsFor(Destinations.Explore.route),
                coherentFeedbackEnabled = coherentFeedbackEnabled,
                renderScene = { sceneMotion, sceneDepth, sceneContent ->
                    navigationSceneRenderer.RenderMainTabNavigationScene(sceneMotion, sceneDepth, sceneContent)
                }
            )
        }
    }
    val libraryContent: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalOpenPlaylistImport provides { navController.navigate(Destinations.PlaylistImport.route) },
            LocalPlayLyricHits provides playback::playSongsAndOpenNowPlaying
        ) {
            LibraryHostScreen(
                onSongClick = playback::playSongsAndOpenNowPlaying,
                onSongClickWithSourceRoute = playback::playSongsAndOpenNowPlaying,
                onPlayBiliAudioWithSourceRoute = playback::playBiliAudioAndOpenNowPlayingWithSource,
                onPlayBiliPartsWithSourceRoute = playback::playBiliPartsAndOpenNowPlayingWithSource,
                neteasePlaylistSourceRoute = ::neteasePlaylistSourceRoute,
                neteaseAlbumSourceRoute = ::neteaseAlbumSourceRoute,
                biliPlaylistSourceRoute = ::biliPlaylistSourceRoute,
                localPlaylistSourceRoute = ::localPlaylistSourceRoute,
                onOpenRecent = {
                    navController.navigate(Destinations.Recent.route)
                },
                onOpenStats = {
                    navController.navigate(Destinations.PlaybackStats.route)
                },
                reselectRequests = mainTabReselectDispatcher.requestsFor(Destinations.Library.route),
                offlineMode = offlineMode,
                coherentFeedbackEnabled = coherentFeedbackEnabled,
                renderScene = { sceneMotion, sceneDepth, sceneContent ->
                    navigationSceneRenderer.RenderMainTabNavigationScene(sceneMotion, sceneDepth, sceneContent)
                }
            )
        }
    }
    val settingsContent: @Composable () -> Unit = {
        AppSettingsRoute(
            repo = repo,
            application = AppContainer.applicationContext,
            initialThemeSnapshot = startup.theme,
            startupPlaybackPreferences = startup.playbackPreferences,
            environment = AppSettingsHostEnvironment(
                isDarkTheme = sceneTheme.isDark,
                themeMode = sceneTheme.themeMode,
                onThemeToggleRequest = sceneTheme.themeModeRequester::requestThemeToggle,
                onThemeModeRequest = sceneTheme.themeModeRequester::requestThemeModeChange,
                backgroundImageAlpha = sceneTheme.effectiveBackgroundImageAlpha,
                defaultStartDestination = currentDefaultStartDestination,
                homeHasRecentUsage = home.hasRecentUsage,
                onBeforeLanguageRestart = sceneTheme.themeReveal::clear,
                onLanguageChanged = onLanguageChanged,
                coherentFeedbackEnabled = coherentFeedbackEnabled,
                requestedPage = settingsShortcut.page,
                onPageRequestConsumed = settingsShortcut::consume,
                onReturnFromShortcut = { navigateToMainTab(settingsShortcutReturnRoute(settingsShortcut.origin, showHomeTab)) },
                settingsVisible = { isAppSettingsVisible(mainTabs.selectedRoute, nowPlaying.show) }
            ),
            onBackgroundImageAlphaPreview = onBackgroundImageAlphaPreview,
            snackbarHostState = snackbarHostState,
            reselectRequests = mainTabReselectDispatcher.requestsFor(Destinations.Settings.route),
            renderScene = { sceneMotion, sceneDepth, sceneContent ->
                navigationSceneRenderer.RenderMainTabNavigationScene(sceneMotion, sceneDepth, sceneContent)
            }
        )
    }
    val debugContent: @Composable () -> Unit = {
        AppDebugTabContent(
            reselectRequests = mainTabReselectDispatcher.requestsFor(Destinations.Debug.route),
            navigationSceneRenderer = navigationSceneRenderer,
            alwaysRecordLogsEnabled = prefs.alwaysRecordLogsEnabled,
            navController = navController,
            repo = repo,
            scope = scope,
            context = context,
            composeResources = composeResources
        )
    }
    selectMainTabRouteContent(
        route = route,
        home = homeContent,
        explore = exploreContent,
        library = libraryContent,
        settings = settingsContent,
        debug = debugContent
    )?.invoke()
}

/** 调试标签页：调试入口列表，仅开发者模式可见 */
@Composable
internal fun AppDebugTabContent(
    reselectRequests: MainTabReselectRequests,
    navigationSceneRenderer: AppNavigationSceneRenderer,
    alwaysRecordLogsEnabled: Boolean,
    navController: NavHostController,
    repo: SettingsRepository,
    scope: CoroutineScope,
    context: Context,
    composeResources: Resources
) {
    val debugHomeScrollState = rememberScrollState()
    MainTabReselectEffect(
        reselectRequests
    ) {
        debugHomeScrollState.scrollToTopForReselect()
    }
    val crashActionOwner = remember(context, composeResources) {
        appDebugCrashActionOwner(context) {
            composeResources.getString(AppR.string.test_exception_message)
        }
    }
    navigationSceneRenderer.RenderMainTabNavigationScene(
        revealTopFraction = 0f,
        contentTranslationYFraction = 0f,
        contentScale = 1f,
        sceneDepth = 0
    ) {
        DebugHomeScreen(
        scrollState = debugHomeScrollState,
        alwaysRecordLogsEnabled = alwaysRecordLogsEnabled,
        onAlwaysRecordLogsChange = { enabled ->
            scope.launch { repo.setAlwaysRecordLogsEnabled(enabled) }
        },
        onOpenListenTogetherDebug = {
            navController.navigate(Destinations.DebugListenTogether.route)
        },
        onOpenUsbExclusiveDebug = {
            navController.navigate(Destinations.DebugUsbExclusive.route)
        },
        onOpenSpatialAudioDebug = {
            navController.navigate(Destinations.DebugSpatialAudio.route)
        },
        onOpenYouTubeDebug = {
            navController.navigate(Destinations.DebugYouTube.route)
        },
        onOpenBiliDebug = {
            navController.navigate(Destinations.DebugBili.route)
        },
        onOpenNeteaseDebug = {
            navController.navigate(Destinations.DebugNetease.route)
        },
        onOpenSearchDebug = {
            navController.navigate(Destinations.DebugSearch.route)
        },
        onOpenLogs = {
            navController.navigate(Destinations.DebugLogsList.route)
        },
        onOpenCrashLogs = {
            navController.navigate(Destinations.DebugCrashLogsList.route)
        },
        onTestExceptionHandler = crashActionOwner::dispatch,
        onHideDebugMode = {
            scope.launch { repo.setDevModeEnabled(false) }
            navController.navigate(Destinations.Settings.route) {
                popUpTo(Destinations.Debug.route) { inclusive = true }
                launchSingleTop = true
            }
        }
        )
    }
}
