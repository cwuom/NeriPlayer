package moe.ouom.neriplayer.ui

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui/NeriApp
 * Created: 2025/8/8
 */

import android.app.Application
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import coil.Coil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.startup.player.PlayerStartupAudioFocusRefresher
import moe.ouom.neriplayer.core.startup.theme.StartupThemeResolver
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.navigation.StartDestinationSnapshot
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.dialog.LocalPromptsHeldBack
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.captureAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.haptic.syncHapticFeedbackSetting
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.theme.background.CustomBackground
import moe.ouom.neriplayer.ui.theme.rememberActualSystemDarkTheme
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.platform.rememberAppInterface

private val EmptyLauncherShortcutRequestFlow =
    MutableStateFlow<LauncherShortcutRequest?>(null)
internal const val MAIN_TAB_LAYER_Z_INDEX = 0f
internal const val NAV_HOST_LAYER_Z_INDEX = 1f
internal const val MINI_PLAYER_OVERLAY_Z_INDEX = 2f
internal data class BottomBarLayoutInsets(
    val navContentBottomPadding: Dp,
    val screenBottomInset: Dp,
    val miniPlayerBottomPadding: Dp
)

/** 简洁风格的底栏始终是悬浮胶囊, 关闭模糊也要让内容延伸到底栏后面; Material 底栏只在模糊开启时悬浮 */
internal fun shouldExtendContentBehindBottomBar(
    baseBlurRequested: Boolean,
    floatingBottomBar: Boolean
): Boolean = baseBlurRequested || floatingBottomBar

internal fun resolveBottomBarLayoutInsets(
    baseBlurRequested: Boolean,
    bottomBarInset: Dp,
    reservedMiniPlayerHeight: Dp
): BottomBarLayoutInsets = if (baseBlurRequested) {
    BottomBarLayoutInsets(
        navContentBottomPadding = 0.dp,
        screenBottomInset = reservedMiniPlayerHeight + bottomBarInset,
        miniPlayerBottomPadding = bottomBarInset
    )
} else {
    BottomBarLayoutInsets(
        navContentBottomPadding = bottomBarInset,
        screenBottomInset = reservedMiniPlayerHeight,
        miniPlayerBottomPadding = 0.dp
    )
}

internal fun localPlaylistIdFromSourceRoute(sourceRoute: String?): Long? {
    return sourceRoute
        ?.takeIf { it.startsWith("local_playlist_detail/") }
        ?.removePrefix("local_playlist_detail/")
        ?.toLongOrNull()
}

/**
 * 应用主界面入口.
 *
 * @param initialThemeSnapshot 启动时同步读到的主题偏好, 让首帧就用正确的明暗与样式.
 * @param initialStartDestinationSnapshot 启动时同步读到的启动页偏好.
 *   缓存未就绪时等待已保存的设置，再确定首次导航的起点
 * @param themedOverlay 在应用主题内组合的弹窗，让它跟随用户主题色与界面风格
 */
@Composable
fun NeriApp(
    initialThemeSnapshot: ThemePreferenceSnapshot = ThemePreferenceSnapshot(),
    initialStartDestinationSnapshot: StartDestinationSnapshot? = null,
    launcherShortcutRequestFlow: StateFlow<LauncherShortcutRequest?> =
        EmptyLauncherShortcutRequestFlow,
    onLauncherShortcutRequestConsumed: (LauncherShortcutRequest) -> Unit = {},
    onIsDarkChanged: (Boolean) -> Unit = {},
    onNowPlayingVisibilityChanged: (Boolean) -> Unit = {},
    onNowPlayingOpenChanged: (Boolean) -> Unit = {},
    onPhoneLandscapeBack: (() -> Unit)? = null,
    onLanguageChanged: (LanguageManager.Language) -> Unit = {},
    onGlobalDialogVisibilityChanged: (Boolean) -> Unit = {},
    canShowGlobalDialogs: Boolean = true,
    themedOverlay: @Composable () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        AppContentMountGate(
            modifier = Modifier.fillMaxSize()
        ) {
            NeriAppContent(
                initialThemeSnapshot = initialThemeSnapshot,
                initialStartDestinationSnapshot = initialStartDestinationSnapshot,
                launcherShortcutRequestFlow = launcherShortcutRequestFlow,
                onLauncherShortcutRequestConsumed = onLauncherShortcutRequestConsumed,
                onIsDarkChanged = onIsDarkChanged,
                onNowPlayingVisibilityChanged = onNowPlayingVisibilityChanged,
                onNowPlayingOpenChanged = onNowPlayingOpenChanged,
                onPhoneLandscapeBack = onPhoneLandscapeBack,
                onLanguageChanged = onLanguageChanged,
                onGlobalDialogVisibilityChanged = onGlobalDialogVisibilityChanged,
                canShowGlobalDialogs = canShowGlobalDialogs,
                themedOverlay = themedOverlay
            )
        }
    }
}

@Composable
internal fun AppContentMountGate(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    // mount the interactive tree immediately; storage and recovery work run
    // from lifecycle coroutines after the first usable frame
    Box(modifier = modifier) {
        content()
    }
}

@Composable
internal fun AppUnderlayBackScope(
    enabled: () -> Boolean,
    content: @Composable () -> Unit
) {
    val parentOwner = LocalNavigationEventDispatcherOwner.current
    if (parentOwner == null) {
        content()
        return
    }
    val underlayOwner = rememberNavigationEventDispatcherOwner(enabled = enabled(), parent = parentOwner)
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides underlayOwner, content = content)
}

/**
 * 用同步快照填补偏好 Flow 首次发射前的首帧，之后以持久偏好驱动界面
 * 导航图起点随导航状态保存，重建时保留已恢复栈的起点，避免启动页偏好变化破坏返回路径
 */
@Composable
private fun NeriAppContent(
    initialThemeSnapshot: ThemePreferenceSnapshot,
    initialStartDestinationSnapshot: StartDestinationSnapshot?,
    launcherShortcutRequestFlow: StateFlow<LauncherShortcutRequest?>,
    onLauncherShortcutRequestConsumed: (LauncherShortcutRequest) -> Unit,
    onIsDarkChanged: (Boolean) -> Unit,
    onNowPlayingVisibilityChanged: (Boolean) -> Unit,
    onNowPlayingOpenChanged: (Boolean) -> Unit,
    onPhoneLandscapeBack: (() -> Unit)?,
    onLanguageChanged: (LanguageManager.Language) -> Unit,
    onGlobalDialogVisibilityChanged: (Boolean) -> Unit,
    canShowGlobalDialogs: Boolean,
    themedOverlay: @Composable () -> Unit
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val composeResources = LocalResources.current
    val launcherShortcutRequest by launcherShortcutRequestFlow.collectAsStateWithLifecycle()
    val offlineModeState = rememberOfflineModeState()
    val offlineMode by offlineModeState
    val rootView = LocalView.current
    val repo = remember { AppContainer.settingsRepo }
    val systemDark = rememberActualSystemDarkTheme()
    val application = remember(context) { context.applicationContext as Application }
    SideEffect {
        // 播放点击可能早于启动预加载完成, 先绑定上下文避免懒初始化缺入口
        PlayerManager.bindApplication(application)
    }
    val startupPlaybackPreferences = remember(application) {
        readStartupPlaybackPreferences(application)
    }
    val coverArtImageLoader = remember(context) { Coil.imageLoader(context) }

    // 偏好与页面状态
    val prefs = rememberNeriAppPreferences(repo, context, initialThemeSnapshot, startupPlaybackPreferences)
    val style = rememberAppStylePreferences(repo, initialThemeSnapshot.uiStyle)
    val nowPlaying = rememberAppNowPlayingState(onNowPlayingOpenChanged)
    val themePalette = rememberAppThemePalette(prefs)
    val home = rememberAppHomeAvailability(context, prefs)
    val themeReveal = remember { AppThemeRevealState() }
    val pendingBackgroundImageAlphaState = remember { mutableStateOf<Float?>(null) }
    var coverArtRefreshToken by rememberSaveable { mutableIntStateOf(0) }
    val usbBackgroundPrompt = rememberUsbBackgroundPermissionPromptState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleResumedState = rememberLifecycleResumedState(lifecycleOwner)
    val lifecycleResumed by lifecycleResumedState
    val startupAudioFocusRefresher = remember(context) {
        PlayerStartupAudioFocusRefresher(context)
    }
    UsbBackgroundPermissionPromptEffect(usbBackgroundPrompt, prefs, lifecycleResumedState, context)

    val followSystemDark = themeReveal.resolveFollowSystemDark(prefs.storedFollowSystemDark)
    val forceDark = themeReveal.resolveForceDark(prefs.storedForceDark)
    val themeMode = remember(followSystemDark, forceDark) {
        ThemeMode.fromPreferenceFlags(forceDark = forceDark, followSystemDark = followSystemDark)
    }
    val effectiveBackgroundImageAlpha = resolveEffectiveBackgroundImageAlpha(
        pendingAlpha = pendingBackgroundImageAlphaState.value,
        storedAlpha = prefs.backgroundImageAlpha
    )
    val visuals = remember { AppPlaybackVisuals() }

    // 全局弹窗门控
    val scope = rememberStorageSafeScope()
    var pendingTrafficRiskDownloadRequest by rememberTrafficRiskDownloadRequestState()
    val downloadQualityRequest = rememberDownloadQualityRequest(repo)
    // 在组合期读取待确认状态，让父级门控随弹窗请求更新
    val globalDialogVisible = usbBackgroundPrompt.blocksGlobalDialogs(
        prefs = prefs,
        lifecycleResumed = lifecycleResumed,
        trafficRiskRequest = pendingTrafficRiskDownloadRequest,
        downloadQualityRequest = downloadQualityRequest
    )
    SideEffect { onGlobalDialogVisibilityChanged(globalDialogVisible) }

    // 播放器启动与服务同步
    val playbackStartup = rememberAppPlaybackStartup(
        application = application,
        context = context,
        lifecycleOwner = lifecycleOwner,
        scope = scope,
        prefs = prefs,
        startupAudioFocusRefresher = startupAudioFocusRefresher
    )

    PendingAppearanceWriteEffects(prefs, themeReveal, pendingBackgroundImageAlphaState)

    AppPlaybackVisualSource(
        visuals = visuals,
        coverArtRefreshToken = { coverArtRefreshToken },
        nowPlaying = nowPlaying,
        prefs = prefs,
        offlineModeState = offlineModeState,
        context = context,
        coverArtImageLoader = coverArtImageLoader
    )

    // 同步触感反馈设置
    LaunchedEffect(prefs.hapticFeedbackEnabled) {
        syncHapticFeedbackSetting(prefs.hapticFeedbackEnabled)
    }

    // 主题、玻璃效果与主题切换揭示
    val isDark = StartupThemeResolver.resolveModeUseDark(mode = themeMode, systemDark = systemDark)
    val glass = rememberAppGlassEffects(prefs, style, nowPlaying)
    val sharedCoverFlight = remember { SharedCoverFlightState() }
    val themeModeRequester = rememberAppThemeModeRequester(
        reveal = themeReveal,
        repo = repo,
        scope = scope,
        activity = activity,
        rootView = rootView,
        lifecycleOwner = lifecycleOwner,
        themeMode = themeMode,
        isDark = isDark,
        systemDark = systemDark,
        onIsDarkChanged = onIsDarkChanged
    )

    AppForegroundLifecycleEffect(
        lifecycleOwner = lifecycleOwner,
        preemptAudioFocus = prefs.preemptAudioFocus,
        allowMixedPlayback = prefs.allowMixedPlayback,
        usbExclusivePlayback = prefs.usbExclusivePlayback,
        startupAudioFocusRefresher = startupAudioFocusRefresher,
        updateStartupAudioFocus = playbackStartup.updateStartupAudioFocus,
        onResumed = { coverArtRefreshToken += 1 },
        clearThemeRevealState = themeReveal::clear
    )

    LaunchedEffect(rootView, prefs.backgroundImageUri) {
        themeReveal.clear()
    }

    val playback = remember(nowPlaying, playbackStartup.scheduleAudioServiceStart) {
        AppPlaybackActions(nowPlaying, playbackStartup.scheduleAudioServiceStart)
    }

    val appInterface = rememberAppInterface()
    val bigScreen = rememberAppBigScreenState(appInterface.isCar, watched = lifecycleResumed)
    val sceneTheme = AppSceneTheme(
        isDark = isDark,
        themeMode = themeMode,
        themeModeRequester = themeModeRequester,
        themeReveal = themeReveal,
        effectiveBackgroundImageAlpha = effectiveBackgroundImageAlpha,
        palette = themePalette,
        glass = glass,
        sharedCoverFlight = sharedCoverFlight
    )

    AppPlaybackTheme(
        visuals = visuals,
        scene = sceneTheme,
        uiStyle = style.uiStyle,
        followSystemDark = appInterface.followsSystemDark(followSystemDark),
        forceDark = appInterface.forcesDark(forceDark),
        systemDark = systemDark,
        nowPlaying = nowPlaying
    ) {
        val startup = AppStartupSnapshots(
            theme = initialThemeSnapshot,
            startDestination = initialStartDestinationSnapshot,
            playbackPreferences = startupPlaybackPreferences
        )
        val globalDialogs = AppGlobalDialogs(
            trafficRiskRequest = pendingTrafficRiskDownloadRequest,
            onTrafficRiskRequestHandled = { pendingTrafficRiskDownloadRequest = null },
            downloadQualityRequest = downloadQualityRequest,
            usbBackgroundPrompt = usbBackgroundPrompt,
            canShow = canShowGlobalDialogs
        )
        if (!appInterface.isTouch) AppBigScreenHost(
            screen = bigScreen,
            prefs = prefs,
            home = home,
            nowPlaying = nowPlaying,
            playback = playback,
            visuals = visuals,
            globalDialogs = globalDialogs,
            repo = repo,
            scope = scope,
            lifecycleResumed = lifecycleResumed,
            offlineMode = offlineMode,
            launcherShortcutRequest = launcherShortcutRequest,
            playbackBootstrapReady = playbackStartup.bootstrapReady,
            onLauncherShortcutRequestConsumed = onLauncherShortcutRequestConsumed,
            onLanguageChanged = onLanguageChanged
        ) else NeriAppNavigationHost(
            prefs = prefs,
            style = style,
            home = home,
            nowPlaying = nowPlaying,
            playback = playback,
            visuals = visuals,
            sceneTheme = sceneTheme,
            startup = startup,
            globalDialogs = globalDialogs,
            repo = repo,
            scope = scope,
            context = context,
            composeResources = composeResources,
            lifecycleOwner = lifecycleOwner,
            lifecycleResumed = lifecycleResumed,
            offlineMode = offlineMode,
            launcherShortcutRequest = launcherShortcutRequest,
            playbackBootstrapReady = playbackStartup.bootstrapReady,
            onLauncherShortcutRequestConsumed = onLauncherShortcutRequestConsumed,
            onBackgroundImageAlphaPreview = { pendingBackgroundImageAlphaState.value = it },
            onNowPlayingVisibilityChanged = onNowPlayingVisibilityChanged,
            onPhoneLandscapeBack = onPhoneLandscapeBack,
            onLanguageChanged = onLanguageChanged
        )
        CompositionLocalProvider(
            LocalPromptsHeldBack provides bigScreen.holdsPrompts,
            LocalPageSongPlayer provides remember(playback) { playback.pageSongs() },
            content = themedOverlay
        )
    }
}

/** 封面取色只在这里读，换歌时外层不重组；颜色没变的页面也能整个跳过 */
@Composable
private fun AppPlaybackTheme(
    visuals: AppPlaybackVisuals,
    scene: AppSceneTheme,
    uiStyle: UiStyle,
    followSystemDark: Boolean,
    forceDark: Boolean,
    systemDark: Boolean,
    nowPlaying: AppNowPlayingState,
    content: @Composable () -> Unit
) {
    val seed = visuals.themeSeed
    NeriTheme(
        followSystemDark = followSystemDark,
        forceDark = forceDark,
        dynamicColor = seed.useSystemDynamic,
        seedColorHex = seed.seedHex,
        paletteStyle = scene.palette.paletteStyle,
        colorSpec = scene.palette.colorSpec,
        systemDark = systemDark,
        uiStyle = uiStyle,
        liquidGlass = scene.glass.controller.isLiquidGlassEnabled,
        enhancedEffects = scene.glass.enhancedVisualEffectsActive,
        // 揭示快照完全遮住界面，颜色直接落到目标值，避免与扩散动画争抢帧
        animateColors = scene.themeReveal.animatesThemeColors,
        // 播放页展开时主界面被完全盖住，换歌取色直接落到目标值，不再逐帧重组看不见的页面
        colorsHidden = { nowPlaying.coversApp(scene.sharedCoverFlight) },
        content = content
    )
}

/** 背景层单独采样给玻璃效果；内容层的采样由导航脚手架负责 */
@Composable
internal fun AppSceneBackground(
    backgroundGlassBackdrop: AdvancedGlassBackdrop,
    imageUri: String?,
    blur: Float,
    alpha: Float
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .captureAdvancedGlassBackdrop(backgroundGlassBackdrop)
            // 有背景图时 CustomBackground 自己会铺同样的底色，不用整屏画两遍
            .then(
                if (imageUri == null) Modifier.background(MaterialTheme.colorScheme.background) else Modifier
            )
    ) {
        CustomBackground(
            imageUri = imageUri,
            blur = blur,
            alpha = alpha
        )
    }
}
