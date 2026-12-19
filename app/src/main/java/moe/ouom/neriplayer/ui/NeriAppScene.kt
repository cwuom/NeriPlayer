package moe.ouom.neriplayer.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLineSpacingScale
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
import androidx.compose.ui.unit.IntOffset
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
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppMiniPlayerPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraph
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphOwner
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationMediaActions
import moe.ouom.neriplayer.ui.navigation.AppNavigationScaffold
import moe.ouom.neriplayer.ui.navigation.AppNavigationSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabLayerHost
import moe.ouom.neriplayer.ui.navigation.MainTabNavigationMotionState
import moe.ouom.neriplayer.ui.navigation.MainTabPredictiveBackHandler
import moe.ouom.neriplayer.ui.navigation.PredictiveBackPreviewGate
import moe.ouom.neriplayer.ui.navigation.shouldSuppressPlaybackNavigation
import moe.ouom.neriplayer.ui.navigation.shouldUseAdvancedGlassNavigationHandoff
import moe.ouom.neriplayer.ui.playback.visual.AppNowPlayingOverlay
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayCover
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingScreen
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.util.platform.openAppBackgroundSettings
import moe.ouom.neriplayer.util.platform.readBackgroundBehaviorAllowance
import moe.ouom.neriplayer.util.platform.requestIgnoreBatteryOptimizationsCompat
import kotlin.math.roundToInt

/**
 * 主界面场景：背景层、导航层、播放页覆盖层、主题揭示和全局弹窗按层级叠放，
 * 共享封面飞行、自定义背景和预测性返回预览通过 CompositionLocal 提供给整棵场景
 */
@Composable
internal fun NeriAppScene(
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    nowPlaying: AppNowPlayingState,
    visual: AppPlaybackVisual,
    sceneTheme: AppSceneTheme,
    globalDialogs: AppGlobalDialogs,
    playback: AppPlaybackActions,
    detail: AppDetailNavigator,
    mainTabs: AppMainTabNavigator,
    navController: NavHostController,
    navigationVisibility: AppNavigationVisibility,
    navHostStartDestination: String,
    effectiveStartDestination: String,
    showHomeTab: Boolean,
    activeAdvancedGlassOwners: Set<Any>,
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
    CompositionLocalProvider(
        LocalSharedCoverFlight provides sceneTheme.sharedCoverFlight,
        LocalHasCustomBackground provides prefs.hasCustomBackground,
        LocalPredictiveBackPreviewEnabled provides style.predictiveBackPreviewEnabled,
        LocalLyricLineSpacingScale provides prefs.lyricLineSpacingScale
    ) {
    AdvancedGlassHost(
        controller = sceneTheme.glass.controller,
        backgroundBackdrop = sceneTheme.glass.backgroundBackdrop,
        contentBackdrop = sceneTheme.glass.contentBackdrop,
        activeNavigationOwners = activeAdvancedGlassOwners,
        disableStretchOverscroll = prefs.hasCustomBackground
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AppSceneBackground(
                backgroundGlassBackdrop = sceneTheme.glass.backgroundBackdrop,
                imageUri = prefs.backgroundImageUri,
                blur = prefs.backgroundImageBlur,
                alpha = sceneTheme.effectiveBackgroundImageAlpha
            )

            AppStartupDestinationEffect(
                navController = navController,
                currentRoute = navigationVisibility.currentRoute,
                showHomeTab = showHomeTab,
                effectiveStartDestination = effectiveStartDestination,
                defaultStartDestination = prefs.defaultStartDestination,
                navHostStartDestination = navHostStartDestination
            )

            // 播放层退场结束前，底层重建的页面也不能抢走系统返回
            AppUnderlayBackScope(enabled = !nowPlaying.show && !nowPlaying.overlayMounted) {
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
                    visual = visual,
                    enableMiniPlayerBlur = prefs.effectiveAdvancedBlurEnabled,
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
                    mainTabContent = mainTabContent
                )
            }

            AppNowPlayingLayer(
                nowPlaying = nowPlaying,
                visual = visual,
                prefs = prefs,
                style = style,
                sceneTheme = sceneTheme,
                backgroundMode = backgroundMode,
                offlineMode = offlineMode,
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
    navigationVisibility: AppNavigationVisibility,
    offlineMode: Boolean,
    backgroundImageUri: String?,
    visual: AppPlaybackVisual,
    enableMiniPlayerBlur: Boolean,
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
    mainTabContent: @Composable (String) -> Unit
) {
    Box(
        Modifier.fillMaxSize()
            .nowPlayingBackdropRecede(sharedCoverFlight)
            .drawNowPlayingUnderlay(
                flight = sharedCoverFlight,
                playbackVisible = { nowPlaying.show },
                backProgress = { nowPlaying.dismissState.progress }
            )
    ) {
    AppNavigationScaffold(
        bottomBar = AppBottomBarPresentation(
            items = bottomBarItems,
            currentDestination = navigationVisibility.destination,
            showNowPlaying = shouldSuppressPlaybackNavigation(
                nowPlaying.show,
                backGestureRevealing = nowPlaying.backRevealing.value
            ),
            offlineMode = offlineMode,
            alwaysUseNewTabStyle = true,
            backgroundImageUri = backgroundImageUri
        ),
        miniPlayer = AppMiniPlayerPresentation(
            song = visual.song,
            coverUrl = visual.displayCoverUrl,
            visualCoverUrl = visual.coverUrl,
            songVisualKey = visual.songVisualKey,
            visualCoverSongKey = visual.coverState.ownerSongKey,
            enableBlur = enableMiniPlayerBlur
        ),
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
            AdvancedGlassNavigationHandoff(
                enabled = shouldUseAdvancedGlassNavigationHandoff(
                    navigationVisibility.routes
                )
            ) {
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
            MainTabPredictiveBackHandler(
                navController, mainTabs.transitionState, mainTabs.selectedRoute,
                enabled = !nowPlaying.show && !nowPlaying.overlayMounted && mainTabs.pendingRoute == null,
                onBackCommitted = { mainTabs.selectedRoute = it }
            )
            MainTabLayerHost(
                selectedRoute = mainTabs.selectedRoute,
                transitionState = mainTabs.transitionState,
                backHandlingEnabled = navigationVisibility.currentRoute == mainTabs.selectedRoute,
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { size ->
                        if (size.height > 0) {
                            mainTabDetailContentHeightPx.intValue = size.height
                        }
                    }
                    .offset {
                        IntOffset(
                            x = 0,
                            y = (
                                    mainTabNavigationMotion().tabLayerTransform
                                        .translationYFraction *
                                            mainTabDetailContentHeightPx.intValue
                                    ).roundToInt()
                        )
                    }
                    .graphicsLayer {
                        val tabLayerTransform = mainTabNavigationMotion().tabLayerTransform
                        scaleX = tabLayerTransform.scale
                        scaleY = tabLayerTransform.scale
                        alpha = tabLayerTransform.alpha
                        transformOrigin = TransformOrigin.Center
                    }
                    .zIndex(MAIN_TAB_LAYER_Z_INDEX),
                onVisibleGlassOwnersChanged = {
                    mainTabs.visibleGlassOwners = it
                },
                content = { route ->
                    mainTabContent(route)
                }
            )
        }
    }
    }
}

/** 播放页覆盖层；封面、取色和背景偏好都从主界面状态传入 */
@Composable
internal fun AppNowPlayingLayer(
    nowPlaying: AppNowPlayingState,
    visual: AppPlaybackVisual,
    prefs: NeriAppPreferences,
    style: AppStylePreferences,
    sceneTheme: AppSceneTheme,
    backgroundMode: NowPlayingBackgroundMode,
    offlineMode: Boolean,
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
    AppNowPlayingOverlay(
        visible = nowPlaying.show,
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
            activeCoverSeedHex = sceneTheme.activeCoverSeedHex,
            seedColorHex = prefs.themeSeedColor,
            paletteStyle = sceneTheme.palette.paletteStyle,
            colorSpec = sceneTheme.palette.colorSpec,
            uiStyle = style.uiStyle,
            liquidGlass = sceneTheme.glass.controller.isLiquidGlassEnabled,
            enhancedEffects = sceneTheme.glass.enhancedVisualEffectsActive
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
        dismissState = nowPlaying.dismissState
    ) {
        NowPlayingScreen(
            onNavigateUp = { nowPlaying.show = false },
            onPhoneLandscapeBack = onPhoneLandscapeBack,
            onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
            showLyricsScreen = nowPlaying.showLyrics,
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

/** 流量风险确认优先于 USB 独占后台权限提示，两者都受外层启动弹窗门控 */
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

    AppUsbBackgroundPermissionDialogHost(
        visible = usbBackgroundPrompt.dialogVisible && dialogs.canShow &&
            dialogs.trafficRiskRequest == null,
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
