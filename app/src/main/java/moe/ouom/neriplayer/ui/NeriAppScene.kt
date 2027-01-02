package moe.ouom.neriplayer.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import moe.ouom.neriplayer.ui.animation.LocalPlayingBarsCovered
import moe.ouom.neriplayer.ui.animation.LocalUnderFullPlayer
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.component.focus.focusUnderlay
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLineSpacingScale
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.component.song.LocalFavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.LocalShowSongSubtitles
import moe.ouom.neriplayer.ui.component.song.rememberFavoriteHeartLook
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassHost
import moe.ouom.neriplayer.ui.navigation.AppStartupDestinationEffect
import moe.ouom.neriplayer.ui.navigation.LocalPredictiveBackPreviewEnabled
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.reveal.AppThemeRevealOverlayHost
import moe.ouom.neriplayer.ui.theme.reveal.appThemeRevealPresentation
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex
import androidx.navigation.NavHostController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.dialog.AppTrafficRiskDialogHost
import moe.ouom.neriplayer.ui.dialog.AppUsbBackgroundPermissionDialogHost
import moe.ouom.neriplayer.ui.dialog.DownloadQualityDialogHost
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppMiniPlayerPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraph
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphOwner
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationMediaActions
import moe.ouom.neriplayer.ui.navigation.AppNavigationScaffold
import moe.ouom.neriplayer.ui.navigation.AppNavigationSceneRenderer
import moe.ouom.neriplayer.ui.navigation.LocalMainTabReturnMotion
import moe.ouom.neriplayer.ui.navigation.MainTabLayerHost
import moe.ouom.neriplayer.ui.navigation.MainTabNavigationMotionState
import moe.ouom.neriplayer.ui.navigation.MainTabPredictiveBackHandler
import moe.ouom.neriplayer.ui.navigation.MainTabReturnMotion
import moe.ouom.neriplayer.ui.navigation.PredictiveBackPreviewGate
import moe.ouom.neriplayer.ui.navigation.miniplayer.suppressInactiveMiniPlayerScroll
import moe.ouom.neriplayer.ui.navigation.shouldSuppressPlaybackNavigation
import moe.ouom.neriplayer.ui.navigation.shouldUseAdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.playback.visual.AppNowPlayingOverlay
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayCover
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.calibration.HeadphoneCalibrationPrompt
import moe.ouom.neriplayer.ui.screen.calibration.LocalOpenHeadFit
import moe.ouom.neriplayer.ui.screen.calibration.LocalOpenHeadphoneCalibration
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.screen.mod.page.ModPageOpener
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingScreen
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.util.platform.openAppBackgroundSettings
import moe.ouom.neriplayer.util.platform.readBackgroundBehaviorAllowance
import moe.ouom.neriplayer.util.platform.requestIgnoreBatteryOptimizationsCompat
import moe.ouom.neriplayer.ui.navigation.AppInteractionQuiet
import moe.ouom.neriplayer.ui.navigation.rememberAppMainTabRetention
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingPreparation
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals

/**
 * 主界面场景：背景层、导航层、播放页覆盖层、主题揭示和全局弹窗按层级叠放，
 * 共享封面飞行、自定义背景和预测性返回预览通过 CompositionLocal 提供给整棵场景
 */
@Composable
internal fun NeriAppScene(
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    nowPlaying: AppNowPlayingState,
    visuals: AppPlaybackVisuals,
    sceneTheme: AppSceneTheme,
    globalDialogs: AppGlobalDialogs,
    playback: AppPlaybackActions,
    detail: AppDetailNavigator,
    mainTabs: AppMainTabNavigator,
    navController: NavHostController,
    navigationVisibility: State<AppNavigationVisibility>,
    navHostStartDestination: String,
    effectiveStartDestination: String,
    showHomeTab: Boolean,
    activeAdvancedGlassOwners: State<Set<Any>>,
    bottomBarItems: List<Pair<Destinations, ImageVector>>,
    snackbarHostState: SnackbarHostState,
    navigationSceneRenderer: AppNavigationSceneRenderer,
    mainTabNavigationMotion: () -> MainTabNavigationMotionState,
    mainTabDetailContentHeightPx: MutableIntState,
    backgroundMode: NowPlayingBackgroundMode,
    offlineMode: Boolean,
    coherentFeedbackEnabled: Boolean,
    onMainTabClicked: (String) -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)?,
    onNowPlayingVisibilityChanged: (Boolean) -> Unit,
    onPhoneLandscapeBack: (() -> Unit)?,
    repo: SettingsRepository,
    scope: CoroutineScope,
    context: Context,
    mainTabContent: @Composable (String) -> Unit
) {
    val latestOnNowPlayingVisibilityChanged by rememberUpdatedState(
        onNowPlayingVisibilityChanged
    )
    val interactionQuiet = remember { AppInteractionQuiet() }
    CompositionLocalProvider(
        LocalMainTabReturnMotion provides remember(mainTabNavigationMotion) {
            MainTabReturnMotion(mainTabNavigationMotion)
        },
        LocalLyricLineSpacingScale provides prefs.lyricLineSpacingScale,
        LocalShowSongSubtitles provides prefs.showSongSubtitles,
        LocalFavoriteHeartLook provides rememberFavoriteHeartLook(repo, AppContainer.neteaseFavoriteSync.favorites),
        LocalSharedCoverFlight provides sceneTheme.sharedCoverFlight,
        LocalHasCustomBackground provides prefs.hasCustomBackground,
        LocalPredictiveBackPreviewEnabled provides style.predictiveBackPreviewEnabled,
        LocalPageSongPlayer provides remember(playback) { playback.pageSongs() },
        LocalOpenHeadphoneCalibration provides detail::navigateToHeadphoneCalibration,
        LocalOpenHeadFit provides detail::navigateToHeadFit
    ) {
    ModPageOpener(detail::navigateToModPage)
    HeadphoneCalibrationPrompt({ navigationVisibility.value.currentRoute }, detail::navigateToHeadphoneCalibration)
    AppGlassHost(sceneTheme.glass, activeAdvancedGlassOwners, prefs.hasCustomBackground) {
        Box(modifier = Modifier.fillMaxSize().then(interactionQuiet.observer)) {
            AppSceneBackground(
                backgroundGlassBackdrop = sceneTheme.glass.backgroundBackdrop,
                imageUri = prefs.backgroundImageUri,
                blur = prefs.backgroundImageBlur,
                alpha = sceneTheme.effectiveBackgroundImageAlpha
            )

            AppStartupDestinationEffect(
                navController = navController,
                observedRoute = { navigationVisibility.value.currentRoute },
                showHomeTab = showHomeTab,
                effectiveStartDestination = effectiveStartDestination,
                defaultStartDestination = prefs.defaultStartDestination,
                navHostStartDestination = navHostStartDestination,
                rootRoute = mainTabs.rootRoute,
                showExploreTab = bottomBarItems.any { (tab, _) -> tab == Destinations.Explore }
            )

            // 播放层退场结束前，底层重建的页面也不能抢走系统返回
            AppUnderlayBackScope(enabled = { !nowPlaying.show && !nowPlaying.overlayMounted }) {
                AppMainNavigationLayer(
                    nowPlaying = nowPlaying,
                    playback = playback,
                    detail = detail,
                    mainTabs = mainTabs,
                    sharedCoverFlight = sceneTheme.sharedCoverFlight,
                    bottomBarItems = bottomBarItems,
                    navigationVisibility = navigationVisibility,
                    offlineMode = offlineMode,
                    backgroundImageUri = prefs.backgroundImageUri,
                    visuals = visuals,
                    enableMiniPlayerBlur = prefs.effectiveAdvancedBlurEnabled,
                    autoHideMiniPlayerOnScroll = prefs.miniPlayerAutoHideOnScroll,
                    baseBlurRequested = sceneTheme.glass.controller.isBaseBlurRequested,
                    snackbarHostState = snackbarHostState,
                    onMainTabSelected = onMainTabClicked,
                    onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
                    predictiveBackPreviewEnabled = style.predictiveBackPreviewEnabled,
                    navController = navController,
                    navHostStartDestination = navHostStartDestination,
                    coherentFeedbackEnabled = coherentFeedbackEnabled,
                    navigationSceneRenderer = navigationSceneRenderer,
                    mainTabNavigationMotion = mainTabNavigationMotion,
                    mainTabDetailContentHeightPx = mainTabDetailContentHeightPx,
                    interactionQuiet = interactionQuiet,
                    mainTabContent = mainTabContent
                )
            }

            AppNowPlayingLayer(
                nowPlaying = nowPlaying,
                visuals = visuals,
                prefs = prefs,
                style = style,
                sceneTheme = sceneTheme,
                backgroundMode = backgroundMode,
                offlineMode = offlineMode,
                preparation = rememberNowPlayingPreparation(visuals, interactionQuiet),
                onVisibilityChanged = { mounted ->
                    nowPlaying.overlayMounted = mounted
                    latestOnNowPlayingVisibilityChanged(mounted)
                },
                onPhoneLandscapeBack = onPhoneLandscapeBack,
                onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
                onEnterAlbum = { album ->
                    val shouldRestoreLyrics = nowPlaying.showLyrics
                    detail.navigateToNeteaseAlbum(album) {
                        if (shouldRestoreLyrics) {
                            nowPlaying.restoreLyricsAfterAlbumBack = true
                        }
                    }
                },
                onEnterArtist = detail::navigateToNeteaseArtist,
                onEnterBiliUploader = detail::navigateToBiliUploader,
                onEnterYouTubeCreator = detail::navigateToYouTubeMusicCreator,
                onEnterPlaylist = detail::navigateToNeteasePlaylist,
                onLyricFontScaleChange = { target, scale ->
                    scope.launch { repo.setLyricFontScale(target, scale) }
                }
            )

            AppThemeRevealOverlayHost(
                presentation = appThemeRevealPresentation(
                    sceneTheme.themeReveal.originWindow,
                    sceneTheme.themeReveal.fallbackColorArgb,
                    sceneTheme.themeReveal.captureToken,
                    sceneTheme.themeReveal.reverse
                ),
                snapshot = sceneTheme.themeReveal.snapshot,
                startRadiusPx = sceneTheme.themeReveal.startRadiusPx,
                onFinished = sceneTheme.themeReveal::finish
            )

            NeriAppGlobalDialogs(
                dialogs = globalDialogs,
                context = context,
                scope = scope,
                repo = repo
            )
        }
    }
    }
}

/** 当前归属在切换页面时变化，只在这里读取，场景内容不跟着重组 */
@Composable
private fun AppGlassHost(
    glass: AppGlassEffects,
    activeOwners: State<Set<Any>>,
    disableStretchOverscroll: Boolean,
    content: @Composable () -> Unit
) {
    AdvancedGlassHost(
        controller = glass.controller,
        backgroundBackdrop = glass.backgroundBackdrop,
        contentBackdrop = glass.contentBackdrop,
        activeNavigationOwners = activeOwners.value,
        disableStretchOverscroll = disableStretchOverscroll,
        content = content
    )
}

/**
 * 播放页之下的导航层：底栏与迷你播放器、导航图，以及按主标签页保留的页面层
 * 播放页打开时底层向后退并让出系统返回
 */
@Composable
internal fun AppMainNavigationLayer(
    nowPlaying: AppNowPlayingState,
    playback: AppPlaybackActions,
    detail: AppDetailNavigator,
    mainTabs: AppMainTabNavigator,
    sharedCoverFlight: SharedCoverFlightState,
    bottomBarItems: List<Pair<Destinations, ImageVector>>,
    navigationVisibility: State<AppNavigationVisibility>,
    offlineMode: Boolean,
    backgroundImageUri: String?,
    visuals: AppPlaybackVisuals,
    enableMiniPlayerBlur: Boolean,
    autoHideMiniPlayerOnScroll: Boolean,
    baseBlurRequested: Boolean,
    snackbarHostState: SnackbarHostState,
    onMainTabSelected: (String) -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)?,
    predictiveBackPreviewEnabled: Boolean,
    navController: NavHostController,
    navHostStartDestination: String,
    coherentFeedbackEnabled: Boolean,
    navigationSceneRenderer: AppNavigationSceneRenderer,
    mainTabNavigationMotion: () -> MainTabNavigationMotionState,
    mainTabDetailContentHeightPx: MutableIntState,
    interactionQuiet: AppInteractionQuiet,
    mainTabContent: @Composable (String) -> Unit
) {
    Box(
        Modifier.fillMaxSize()
            .focusUnderlay { nowPlaying.show }
            .nowPlayingBackdropRecede(sharedCoverFlight)
            .drawNowPlayingUnderlay(
                flight = sharedCoverFlight,
                playbackVisible = { nowPlaying.show },
                backProgress = { nowPlaying.dismissState.progress }
            )
    ) {
    ProvideUnderlayPlayingBarsVisibility(nowPlaying, sharedCoverFlight) {
    AppNavigationScaffold(
        bottomBar = AppBottomBarPresentation(
            items = bottomBarItems,
            currentDestination = { navigationVisibility.value.destination },
            showNowPlaying = {
                shouldSuppressPlaybackNavigation(
                    nowPlaying.show,
                    backGestureRevealing = nowPlaying.backRevealing.value
                )
            },
            offlineMode = offlineMode,
            alwaysUseNewTabStyle = true,
            backgroundImageUri = backgroundImageUri,
            currentNavigationKey = {
                val visibility = navigationVisibility.value
                visibility.currentEntry ?: visibility.currentRoute
            },
            ownerRoute = { mainTabs.selectedRoute }
        ),
        miniPlayer = {
            visuals.visual.miniPlayerPresentation(
                enableBlur = enableMiniPlayerBlur,
                autoHideOnScroll = autoHideMiniPlayerOnScroll
            )
        },
        baseBlurRequested = baseBlurRequested,
        snackbarHostState = snackbarHostState,
        onMainTabSelected = onMainTabSelected,
        onExpandNowPlaying = {
            nowPlaying.show = true
        },
        onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
        ) {
            AppNavigationHandoff(navigationVisibility) {
                PredictiveBackPreviewGate(previewEnabled = predictiveBackPreviewEnabled) {
                AppNavigationGraph(
                    owner = AppNavigationGraphOwner(
                        navController = navController,
                        presentation = AppNavigationGraphPresentation(
                            navHostStartDestination,
                            coherentFeedbackEnabled,
                            offlineMode
                        ) { route, content ->
                            navigationSceneRenderer.run {
                                RenderNavHostScene(route, content)
                            }
                        },
                        mediaActions = AppNavigationMediaActions(
                            playSongs = { songs, index, sourceRoute ->
                                playback.playSongsAndOpenNowPlaying(
                                    songs,
                                    index,
                                    sourceRoute
                                )
                            },
                            playBiliAudio = playback::playBiliAudioAndOpenNowPlayingWithSource,
                            playBiliParts = playback::playBiliPartsAndOpenNowPlayingWithSource,
                            onNeteaseAlbumClick = { detail.navigateToNeteaseAlbum(it) },
                            onYouTubePlaylistClick = detail::navigateToYouTubeMusicPlaylist,
                            onYouTubeCreatorClick = detail::navigateToYouTubeMusicCreator
                        )
                    )
                )
                }
            }
            AppMainTabLayer(
                nowPlaying = nowPlaying,
                mainTabs = mainTabs,
                tabRoutes = remember(bottomBarItems) { bottomBarItems.map { (tab, _) -> tab.route } },
                navController = navController,
                navigationVisibility = navigationVisibility,
                mainTabNavigationMotion = mainTabNavigationMotion,
                contentHeightPx = mainTabDetailContentHeightPx,
                interactionQuiet = interactionQuiet,
                content = mainTabContent
            )
        }
    }
    }
    }
}

@Composable
internal fun ProvideUnderlayPlayingBarsVisibility(
    nowPlaying: AppNowPlayingState,
    flight: SharedCoverFlightState,
    content: @Composable () -> Unit
) {
    // 只有指示条订阅遮挡变化，拖动进度不应带着整个导航层重组
    val covered = remember(nowPlaying, flight) {
        derivedStateOf(structuralEqualityPolicy()) {
            isNowPlayingUnderlayCovered(
                playbackVisible = nowPlaying.show,
                backProgress = nowPlaying.dismissState.progress,
                dragOpenProgress = flight.dragOpenProgress,
                linked = flight.linked,
                morphProgress = flight.nowPlayingMorphProgressState?.value
            )
        }
    }
    val underPlayer = remember(nowPlaying, flight) { derivedStateOf(structuralEqualityPolicy()) { nowPlaying.coversApp(flight) } }
    CompositionLocalProvider(
        LocalPlayingBarsCovered provides covered,
        LocalUnderFullPlayer provides underPlayer,
        content = content
    )
}

@Composable
private fun AppNavigationHandoff(
    navigationVisibility: State<AppNavigationVisibility>,
    content: @Composable () -> Unit
) {
    AdvancedGlassNavigationHandoff(
        enabled = shouldUseAdvancedGlassNavigationHandoff(navigationVisibility.value.routes),
        content = content
    )
}

/** 主标签页层；选中项、路由和播放页开合都在这里读，切换时重组止步于此 */
@Composable
private fun AppMainTabLayer(
    nowPlaying: AppNowPlayingState,
    mainTabs: AppMainTabNavigator,
    tabRoutes: List<String>,
    navController: NavHostController,
    navigationVisibility: State<AppNavigationVisibility>,
    mainTabNavigationMotion: () -> MainTabNavigationMotionState,
    contentHeightPx: MutableIntState,
    interactionQuiet: AppInteractionQuiet,
    content: @Composable (String) -> Unit
) {
    val selectedRoute = mainTabs.selectedRoute
    val returnMotion = checkNotNull(LocalMainTabReturnMotion.current)
    val tabOnTop = navigationVisibility.value.currentRoute == selectedRoute
    MainTabPredictiveBackHandler(
        navController, mainTabs.transitionState, selectedRoute,
        enabled = !nowPlaying.show && !nowPlaying.overlayMounted && mainTabs.pendingRoute == null,
        onBackCommitted = { mainTabs.selectedRoute = it }
    )
    MainTabLayerHost(
        selectedRoute = selectedRoute,
        transitionState = mainTabs.transitionState,
        backHandlingEnabled = tabOnTop,
        retention = rememberAppMainTabRetention(tabRoutes),
        isQuiet = { !nowPlaying.show && !nowPlaying.overlayMounted && interactionQuiet.isQuiet() },
        modifier = Modifier
            // 详情页盖住标签页后，标签页剩余的惯性滚动不能收起播放卡片
            .suppressInactiveMiniPlayerScroll(!tabOnTop)
            .fillMaxSize()
            .onSizeChanged { size ->
                if (size.height > 0) contentHeightPx.intValue = size.height
            }
            .offset { returnMotion.offsetFor(contentHeightPx.intValue) }
            .graphicsLayer {
                val tabLayerTransform = mainTabNavigationMotion().tabLayerTransform
                scaleX = tabLayerTransform.scale
                scaleY = tabLayerTransform.scale
                alpha = tabLayerTransform.alpha
                transformOrigin = TransformOrigin.Center
            }
            .zIndex(MAIN_TAB_LAYER_Z_INDEX),
        content = content
    )
}

private fun AppPlaybackVisual.miniPlayerPresentation(
    enableBlur: Boolean,
    autoHideOnScroll: Boolean
) = AppMiniPlayerPresentation(
    song = song,
    coverUrl = displayCoverUrl,
    visualCoverUrl = coverUrl,
    songVisualKey = songVisualKey,
    visualCoverSongKey = coverState.ownerSongKey,
    enableBlur = enableBlur,
    autoHideOnScroll = autoHideOnScroll
)

/** 有歌可放时才提前搭播放页；内存紧张的设备不搭 */
@Composable
private fun rememberNowPlayingPreparation(
    visuals: AppPlaybackVisuals,
    interactionQuiet: AppInteractionQuiet
): NowPlayingPreparation {
    val retention = rememberAppMainTabRetention()
    val hasSong by remember(visuals) { derivedStateOf { visuals.visual.song != null } }
    return remember(hasSong, retention, interactionQuiet) {
        NowPlayingPreparation(
            enabled = hasSong && retention.keepsHiddenPages,
            isQuiet = interactionQuiet::isQuiet
        )
    }
}

/** 播放页覆盖层；封面、取色和背景偏好都从主界面状态传入 */
@Composable
internal fun AppNowPlayingLayer(
    nowPlaying: AppNowPlayingState,
    visuals: AppPlaybackVisuals,
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    sceneTheme: AppSceneTheme,
    backgroundMode: NowPlayingBackgroundMode,
    offlineMode: Boolean,
    preparation: NowPlayingPreparation,
    onVisibilityChanged: (Boolean) -> Unit,
    onPhoneLandscapeBack: (() -> Unit)?,
    onOpenCurrentPlaybackSource: (() -> Unit)?,
    onEnterAlbum: (AlbumSummary) -> Unit,
    onEnterArtist: (NeteaseArtistSummary) -> Unit,
    onEnterBiliUploader: (BiliUploaderSummary) -> Unit,
    onEnterYouTubeCreator: (YouTubeMusicCreatorSummary) -> Unit,
    onEnterPlaylist: (PlaylistSummary) -> Unit,
    onLyricFontScaleChange: (LyricFontScaleTarget, Float) -> Unit
) {
    val visual = visuals.visual
    AppNowPlayingOverlay(
        shown = { nowPlaying.show },
        cover = NowPlayingOverlayCover(
            url = visual.coverUrl,
            songKey = visual.songVisualKey,
            song = visual.song,
            assetRefreshKey = visual.coverAssetRefreshKey,
            assetRefresh = visual.coverAssetRefresh
        ),
        queueFlow = PlayerManager.currentQueueFlow,
        theme = NowPlayingOverlayTheme(
            dynamicColorEnabled = prefs.dynamicColorEnabled,
            activeCoverSeedHex = visuals.themeSeed.activeCoverSeedHex,
            seedColorHex = prefs.themeSeedColor,
            paletteStyle = sceneTheme.palette.paletteStyle,
            colorSpec = sceneTheme.palette.colorSpec,
            uiStyle = style.uiStyle,
            liquidGlass = sceneTheme.glass.controller.isLiquidGlassEnabled,
            enhancedEffects = sceneTheme.glass.enhancedVisualEffectsActive,
            mod = LocalModVisuals.current?.appearance?.theme
        ),
        background = NowPlayingOverlayBackground(
            blurEnabled = prefs.nowPlayingCoverBlurBackgroundEnabled,
            blurAmount = prefs.nowPlayingCoverBlurAmount,
            blurDarken = prefs.nowPlayingCoverBlurDarken,
            dynamicEnabled = backgroundMode.dynamic,
            offlineMode = offlineMode
        ),
        onVisibilityChanged = onVisibilityChanged,
        onClose = { nowPlaying.show = false },
        dismissState = nowPlaying.dismissState,
        preparation = preparation
    ) {
        NowPlayingScreen(
            onNavigateUp = { nowPlaying.show = false },
            onPhoneLandscapeBack = onPhoneLandscapeBack,
            onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
            showLyricsScreen = { nowPlaying.showLyrics },
            onShowLyricsScreenChange = { nowPlaying.showLyrics = it },
            onEnterAlbum = onEnterAlbum,
            onEnterArtist = onEnterArtist,
            onEnterBiliUploader = onEnterBiliUploader,
            onEnterYouTubeCreator = onEnterYouTubeCreator,
            onEnterPlaylist = onEnterPlaylist,
            lyricBlurEnabled = prefs.lyricBlurEnabled,
            lyricBlurAmount = prefs.lyricBlurAmount,
            lyricFontScales = prefs.lyricFontScales,
            onLyricFontScaleChange = onLyricFontScaleChange,
            advancedLyricsEnabled = prefs.advancedLyricsEnabled,
            showCoverSourceBadge = prefs.showCoverSourceBadge,
            showLyricTranslation = prefs.showLyricTranslation,
            offlineMode = offlineMode,
            resolvedCoverUrl = visual.displayCoverUrl,
            visualCoverUrl = visual.coverUrl,
            playbackSongKey = visual.songVisualKey,
            playbackSongKeyAliases = visual.songVisualKeyAliases,
            visualCoverSongKey = visual.coverState.ownerSongKey
        )
    }
}

/** 流量风险确认最先，其次是下载前询问音质，最后是 USB 独占后台权限提示，都受外层启动弹窗门控 */
@Composable
internal fun NeriAppGlobalDialogs(
    dialogs: AppGlobalDialogs,
    context: Context,
    scope: CoroutineScope,
    repo: SettingsRepository
) {
    val usbBackgroundPrompt = dialogs.usbBackgroundPrompt
    AppTrafficRiskDialogHost(
        request = dialogs.trafficRiskRequest.takeIf { dialogs.canShow },
        onConfirm = { request ->
            dialogs.onTrafficRiskRequestHandled()
            GlobalDownloadManager.confirmTrafficRiskDownload(context, request)
        },
        onDismiss = dialogs.onTrafficRiskRequestHandled
    )
    DownloadQualityDialogHost(dialogs.shownDownloadQualityRequest, context)

    AppUsbBackgroundPermissionDialogHost(
        visible = usbBackgroundPrompt.dialogVisible && dialogs.canShow &&
            dialogs.trafficRiskRequest == null && dialogs.downloadQualityRequest == null,
        readBatteryOptimizationAllowed = {
            context.readBackgroundBehaviorAllowance().ignoringBatteryOptimizations
        },
        onRequestBatteryOptimization = {
            usbBackgroundPrompt.dialogVisible = false
            context.requestIgnoreBatteryOptimizationsCompat()
        },
        onOpenAppSettings = {
            usbBackgroundPrompt.dialogVisible = false
            context.openAppBackgroundSettings()
        },
        onNeverShowAgain = {
            usbBackgroundPrompt.dialogVisible = false
            scope.launch {
                repo.setUsbExclusiveBackgroundPermissionPromptSuppressed(true)
            }
        },
        onDismiss = { usbBackgroundPrompt.dialogVisible = false }
    )
}
