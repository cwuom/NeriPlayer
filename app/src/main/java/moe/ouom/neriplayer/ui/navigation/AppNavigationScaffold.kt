package moe.ouom.neriplayer.ui.navigation

import moe.ouom.neriplayer.ui.component.focus.FloatingBarFocus
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollHold
import moe.ouom.neriplayer.ui.theme.NeriDesign
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import android.content.res.Resources
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.component.navigation.NeriBottomBar
import moe.ouom.neriplayer.ui.component.navigation.resolveBottomBarSelectionAlpha
import moe.ouom.neriplayer.ui.component.playback.LocalMiniPlayerSubtitle
import moe.ouom.neriplayer.ui.component.playback.NeriMiniPlayer
import moe.ouom.neriplayer.ui.component.playback.NeriMiniPlayerDefaults
import moe.ouom.neriplayer.ui.component.playback.MiniPlayerTabletControls
import moe.ouom.neriplayer.ui.component.playback.resolvePlaybackWaiting
import moe.ouom.neriplayer.ui.component.playlist.selection.LocalRaisedSelectionTrays
import moe.ouom.neriplayer.ui.component.playlist.selection.LocalSelectionTrayLift
import moe.ouom.neriplayer.ui.component.playlist.selection.RaisedSelectionTrays
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassBackdrops
import moe.ouom.neriplayer.ui.effect.glass.captureAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.SnackbarChrome
import moe.ouom.neriplayer.ui.util.hasKnownEmptyLocalCover
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.BottomBarLayoutInsets
import moe.ouom.neriplayer.ui.shouldExtendContentBehindBottomBar
import moe.ouom.neriplayer.ui.banner.MANAGED_LIBRARY_PROCESSING_DRAG_THRESHOLD
import moe.ouom.neriplayer.ui.banner.MANAGED_LIBRARY_PROCESSING_REVEAL_EDGE
import moe.ouom.neriplayer.ui.banner.MANAGED_LIBRARY_PROCESSING_Z_INDEX
import moe.ouom.neriplayer.ui.MINI_PLAYER_OVERLAY_Z_INDEX
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.banner.ManagedLibraryProcessingBanner
import moe.ouom.neriplayer.ui.banner.OfflineModeBottomBanner
import moe.ouom.neriplayer.ui.banner.AppManagedProcessingBannerOwner
import moe.ouom.neriplayer.ui.banner.AppManagedProcessingBannerPresentation
import moe.ouom.neriplayer.ui.banner.managedProcessingRevealGesture
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollReveal
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollSceneSuppressor
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerScrollResetEffect
import moe.ouom.neriplayer.ui.navigation.miniplayer.miniPlayerScrollRevealEnterTransition
import moe.ouom.neriplayer.ui.navigation.miniplayer.miniPlayerScrollSource
import moe.ouom.neriplayer.ui.navigation.miniplayer.miniPlayerScrollStowExitTransition
import moe.ouom.neriplayer.ui.navigation.miniplayer.rememberMiniPlayerScrollVisibilityState
import moe.ouom.neriplayer.util.platform.rememberLayoutUiMode

internal data class AppBottomBarPresentation(
    val items: List<Pair<Destinations, ImageVector>>,
    val currentDestination: () -> NavDestination?,
    val showNowPlaying: () -> Boolean,
    val offlineMode: Boolean,
    val alwaysUseNewTabStyle: Boolean,
    val backgroundImageUri: String?,
    val currentNavigationKey: () -> Any? = { currentDestination()?.route },
    /** 当前页面属于哪个标签，详情页自己的路由里没有 */
    val ownerRoute: () -> String? = { null }
) {
    val hasCustomBackground: Boolean get() = backgroundImageUri != null
}

internal data class AppMiniPlayerPresentation(
    val song: SongItem?,
    val coverUrl: String?,
    val visualCoverUrl: String?,
    val songVisualKey: String?,
    val visualCoverSongKey: String?,
    val enableBlur: Boolean,
    val autoHideOnScroll: Boolean = false
) {
    val hasSong: Boolean get() = song != null

    fun title(resources: Resources): String =
        if (song == null) resources.getString(CoreCommonR.string.nowplaying_no_playback) else song.displayName()

    fun artist(): String = if (song == null) "" else song.displayArtist()
}

internal fun shouldShowMiniPlayer(
    hasSong: Boolean,
    showNowPlaying: Boolean,
    scrollCollapsed: Boolean = false
): Boolean = hasSong && !showNowPlaying && !scrollCollapsed

internal fun shouldSuppressPlaybackNavigation(
    playbackOpen: Boolean,
    backGestureRevealing: Boolean = false
): Boolean =
    // 底栏和迷你播放器与播放页退出同步恢复，避免两段动画串联等待
    !backGestureRevealing && playbackOpen

internal fun playbackSourceNavigationAction(
    sourceRoute: String?,
    navigate: (String) -> Unit
): (() -> Unit)? = sourceRoute?.let { route -> { navigate(route) } }

internal fun reservedMiniPlayerHeight(hasSong: Boolean, showNowPlaying: Boolean, smallestScreenWidthDp: Int) =
    if (shouldShowMiniPlayer(hasSong, showNowPlaying)) {
        if (smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP) {
            NeriMiniPlayerDefaults.TabletHeight
        } else NeriMiniPlayerDefaults.Height
    } else 0.dp

internal fun appSnackbarStartInset(useNavigationRail: Boolean, playbackOverlayVisible: Boolean) =
    if (useNavigationRail && !playbackOverlayVisible) AppNavigationRailWidth else 0.dp

private fun positiveBottomBarHeight(nextHeight: Int, previousHeight: Int): Int =
    if (nextHeight > 0) nextHeight else previousHeight

/** 播放页盖住底下的页面时 [trays] 为空，提示条不用再让着那里的托盘 */
@Composable
private fun AppSnackbarHost(hostState: SnackbarHostState, trays: RaisedSelectionTrays?, start: Dp, bottom: Dp) {
    val lift = trays?.lift ?: LocalSelectionTrayLift.current
    CompositionLocalProvider(LocalSelectionTrayLift provides lift) {
        NeriSnackbarHost(hostState, Modifier.padding(start = start), bottomPadding = bottom)
    }
}

/** [miniPlayer] 每换一首歌要变几次，只在迷你播放器里读，页面内容不跟着重组 */
@Composable
internal fun AppNavigationScaffold(
    bottomBar: AppBottomBarPresentation,
    miniPlayer: () -> AppMiniPlayerPresentation,
    baseBlurRequested: Boolean,
    snackbarHostState: SnackbarHostState,
    onMainTabSelected: (String) -> Unit,
    onExpandNowPlaying: () -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)? = null,
    content: @Composable (BottomBarLayoutInsets) -> Unit
) {
    val configuration = LocalConfiguration.current
    val uiMode = rememberLayoutUiMode()
    val dragBoundsOwner = remember { AppDragBoundsOwner() }
    val yieldsToIme = cleanFloatingChromeYieldsToIme()
    val latestMiniPlayer by rememberUpdatedState(miniPlayer)
    val hasSong by remember { derivedStateOf { latestMiniPlayer().hasSong } }
    val autoHideOnScroll by remember { derivedStateOf { latestMiniPlayer().autoHideOnScroll } }
    val miniPlayerReservesSpace = hasSong && !yieldsToIme
    val trays = remember { RaisedSelectionTrays() }
    // 选歌托盘停在卡片上面，它升起时卡片留在原处，不然托盘下面空出一截，提示条也会盖住托盘
    val trayRaised by remember { derivedStateOf { trays.reserved > 0.dp } }
    val hidesOnScroll = autoHideOnScroll && miniPlayerReservesSpace && !trayRaised
    val scrollVisibility = rememberMiniPlayerScrollVisibilityState(
        active = hidesOnScroll,
        showNowPlaying = bottomBar.showNowPlaying
    )
    val latestOnMainTabSelected by rememberUpdatedState(onMainTabSelected)
    val handleMainTabSelected = remember(scrollVisibility) {
        { route: String ->
            scrollVisibility.reveal()
            latestOnMainTabSelected(route)
        }
    }
    MiniPlayerScrollResetEffect(
        active = hidesOnScroll,
        showNowPlaying = bottomBar.showNowPlaying,
        navigationKey = bottomBar.currentNavigationKey,
        onReveal = scrollVisibility::reveal
    )
    AppFeedbackHostEffect(snackbarHostState)
    BoxWithConstraints(Modifier.fillMaxSize().carNavigationInsets(uiMode, WindowInsets.safeDrawing)) {
        val useNavigationRail = shouldUseAppNavigationRail(
            configuration.smallestScreenWidthDp, maxWidth, uiMode, maxHeight
        )
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            snackbarHost = {
                val showNowPlaying = bottomBar.showNowPlaying()
                AppSnackbarHost(
                    hostState = snackbarHostState,
                    trays = trays.takeUnless { showNowPlaying },
                    start = appSnackbarStartInset(useNavigationRail, showNowPlaying),
                    bottom = reservedMiniPlayerHeight(
                        miniPlayerReservesSpace,
                        showNowPlaying || scrollVisibility.collapsed,
                        configuration.smallestScreenWidthDp
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    AppScaffoldBottomBar(
                        bottomBar = bottomBar,
                        yieldsToIme = yieldsToIme,
                        onMainTabSelected = handleMainTabSelected,
                        onTabBarBoundsChanged = dragBoundsOwner::updateTabBarBounds
                    )
                }
            }
        ) { innerPadding ->
            // pages keep their bottom reserve while Now Playing covers them; dropping it made a
            // list scrolled to its end jump as the player opened
            val pageReservedMiniPlayerHeight = reservedMiniPlayerHeight(
                miniPlayerReservesSpace,
                showNowPlaying = false,
                configuration.smallestScreenWidthDp
            )
            val layoutInsets = resolveAppNavigationLayoutInsets(
                useNavigationRail = useNavigationRail,
                baseBlurRequested = shouldExtendContentBehindBottomBar(
                    baseBlurRequested = baseBlurRequested,
                    floatingBottomBar = NeriDesign.isClean
                ),
                bottomBarInset = innerPadding.calculateBottomPadding().coerceAtLeast(0.dp),
                reservedMiniPlayerHeight = pageReservedMiniPlayerHeight
            )
            AppMiniPlayerSnackbarChrome(
                layoutInsets = layoutInsets,
                start = appSnackbarStartInset(useNavigationRail, playbackOverlayVisible = false),
                tray = { trays.reserved },
                covered = bottomBar.showNowPlaying,
                scrollCollapsed = { scrollVisibility.collapsed }
            )
            // 让拖拽手势按需读取坐标，避免底栏进出场时逐帧重组歌单
            val imeHidesControls by rememberUpdatedState(yieldsToIme)
            val showNowPlaying by rememberUpdatedState(bottomBar.showNowPlaying)
            val dragBounds = remember(dragBoundsOwner, useNavigationRail, scrollVisibility) {
                derivedStateOf {
                    val bounds = dragBoundsOwner.visibleBounds(
                        hasSong = hasSong && !scrollVisibility.collapsed,
                        showNowPlaying = showNowPlaying() || imeHidesControls
                    )
                    if (useNavigationRail) bounds.copy(bottomTabBar = null) else bounds
                }
            }
            CompositionLocalProvider(
                LocalMiniPlayerHeight provides layoutInsets.screenBottomInset,
                LocalAppDragBounds provides dragBounds,
                LocalRaisedSelectionTrays provides trays,
                LocalMiniPlayerScrollReveal provides (scrollVisibility::reveal).takeIf { autoHideOnScroll },
                LocalMiniPlayerScrollSceneSuppressor provides
                    (scrollVisibility::suppressNextPostScroll).takeIf { autoHideOnScroll },
                LocalMiniPlayerScrollHold provides (scrollVisibility::hold).takeIf { autoHideOnScroll }
            ) {
                AppAdaptiveNavigationContent(
                    useNavigationRail = useNavigationRail,
                    showNowPlaying = bottomBar.showNowPlaying,
                    offlineMode = bottomBar.offlineMode,
                    railContent = { AppNavigationRail(bottomBar, handleMainTabSelected) },
                    modifier = Modifier.fillMaxSize()
                ) {
                    AppManagedProcessingLayer(
                        layoutInsets = layoutInsets,
                        miniPlayer = miniPlayer,
                        showNowPlaying = bottomBar.showNowPlaying,
                        scrollSource = if (autoHideOnScroll) {
                            Modifier.miniPlayerScrollSource(scrollVisibility)
                        } else {
                            Modifier
                        },
                        scrollCollapsed = { scrollVisibility.collapsed },
                        offlineMode = bottomBar.offlineMode,
                        onExpandNowPlaying = onExpandNowPlaying,
                        onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
                        onMiniPlayerBoundsChanged = dragBoundsOwner::updateMiniPlayerBounds,
                        content = content
                    )
                }
            }
        }
    }
}

@Composable
private fun AppMiniPlayerSnackbarChrome(
    layoutInsets: BottomBarLayoutInsets,
    start: Dp,
    tray: () -> Dp,
    covered: () -> Boolean,
    scrollCollapsed: () -> Boolean
) {
    val bottom = if (scrollCollapsed()) {
        layoutInsets.navContentBottomPadding + layoutInsets.miniPlayerBottomPadding
    } else {
        layoutInsets.navContentBottomPadding + layoutInsets.screenBottomInset
    }
    SnackbarChrome(
        bottom = bottom,
        start = start,
        tray = tray,
        covered = covered
    )
}

/**
 * The clean floating tab bar and mini player sit over a fullscreen glass backdrop; when the IME
 * resizes the window they would ride above the keyboard with a stale blur region, so they step
 * aside until it closes, like iOS does.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun cleanFloatingChromeYieldsToIme(): Boolean =
    NeriDesign.isClean && WindowInsets.isImeVisible

@Composable
private fun floatingPlaybackChromeVisible(requested: Boolean): Boolean =
    shouldShowFloatingPlaybackChrome(requested, cleanFloatingChromeYieldsToIme())

internal fun shouldShowFloatingPlaybackChrome(requested: Boolean, yieldsToIme: Boolean): Boolean =
    requested && !yieldsToIme

private fun bottomBarVisibilityTarget(visible: Boolean): Float =
    if (visible) 1f else 0f

private fun bottomBarVisibilityDuration(visible: Boolean): Int =
    if (visible) 280 else 220

// 按下底栏时玻璃透镜会高出底栏顶边，裁剪区向上留出这段余量
private val BottomBarLensHeadroom = 16.dp

/** Clips like clipToBounds on three sides but lets content rise [headroom] above the top. */
private fun Modifier.clipToBoundsWithTopHeadroom(headroom: Dp): Modifier = drawWithContent {
    clipRect(top = -headroom.toPx()) { this@drawWithContent.drawContent() }
}

private fun Modifier.collapseBottomBarSlot(collapsed: Boolean): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    // 保留自然测量和动画实例，只释放隐藏chrome占用的Scaffold槽位
    layout(placeable.width, if (collapsed) 0 else placeable.height) {
        placeable.placeRelative(0, 0)
    }
}

@Composable
private fun AppScaffoldBottomBar(
    bottomBar: AppBottomBarPresentation,
    yieldsToIme: Boolean,
    onMainTabSelected: (String) -> Unit,
    onTabBarBoundsChanged: (Rect) -> Unit
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val tabInsets = NavigationBarDefaults.windowInsets
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    var navigationBarHeightPx by remember { mutableIntStateOf(0) }
    val barVisible = shouldShowFloatingPlaybackChrome(!bottomBar.showNowPlaying(), yieldsToIme)
    val visibilityProgress by animateFloatAsState(
        targetValue = bottomBarVisibilityTarget(barVisible),
        animationSpec = tween(
            durationMillis = bottomBarVisibilityDuration(barVisible),
            easing = FastOutSlowInEasing
        ),
        label = "bottom_bar_visibility"
    )
    val selectAlpha = resolveBottomBarSelectionAlpha(
        hasCustomBackground = bottomBar.hasCustomBackground,
        alwaysUseNewTabStyle = bottomBar.alwaysUseNewTabStyle
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBoundsWithTopHeadroom(BottomBarLensHeadroom)
            .collapseBottomBarSlot(yieldsToIme)
            .onGloballyPositioned { coordinates ->
                if (!yieldsToIme) {
                    // 拖拽目标使用未位移的槽位，避免IME关闭时入场动画的空边界覆盖目标
                    val slotBounds = coordinates.boundsInRoot()
                    val navigationBounds = slotBounds.copy(
                        top = (slotBounds.bottom - navigationBarHeightPx).coerceAtLeast(slotBounds.top)
                    )
                    onTabBarBoundsChanged(
                        resolveBottomTabDragBounds(
                            navigationBounds,
                            tabInsets.getLeft(density, layoutDirection),
                            tabInsets.getRight(density, layoutDirection),
                            tabInsets.getBottom(density)
                        )
                    )
                }
            }
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { size ->
                    bottomBarHeightPx = positiveBottomBarHeight(size.height, bottomBarHeightPx)
                }
                .graphicsLayer {
                    translationY = (1f - visibilityProgress) * bottomBarHeightPx.toFloat()
                    alpha = visibilityProgress
                }
        ) {
            AnimatedVisibility(visible = bottomBar.offlineMode) {
                OfflineModeBottomBanner()
            }
            NeriBottomBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("appBottomNavigation")
                    .onSizeChanged { navigationBarHeightPx = it.height },
                selectAlpha = selectAlpha,
                items = bottomBar.items,
                currentDestination = bottomBar.currentDestination(),
                ownerRoute = bottomBar.ownerRoute(),
                onItemSelected = { onMainTabSelected(it.route) }
            )
        }
    }
}

@Composable
private fun rememberManagedProcessingBannerSession(): Pair<
        AppManagedProcessingBannerOwner,
        AppManagedProcessingBannerPresentation
> {
    val currentState by ManagedLibraryProcessingCoordinator.state.collectAsStateWithLifecycle()
    val currentProgress by ManagedDownloadStorage.migrationProgressFlow.collectAsStateWithLifecycle()
    val collapsedState = rememberSaveable { mutableStateOf(false) }
    val owner = remember(collapsedState) { AppManagedProcessingBannerOwner(collapsedState) }
    LaunchedEffect(currentState, currentProgress) {
        owner.observe(currentState, currentProgress)
    }
    LaunchedEffect(currentState.operationId) {
        owner.onOperationChanged(currentState)
    }
    return owner to owner.presentation(currentState, currentProgress)
}

@Composable
private fun AppManagedProcessingLayer(
    layoutInsets: BottomBarLayoutInsets,
    miniPlayer: () -> AppMiniPlayerPresentation,
    showNowPlaying: () -> Boolean,
    scrollSource: Modifier,
    scrollCollapsed: () -> Boolean,
    offlineMode: Boolean,
    onExpandNowPlaying: () -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)?,
    onMiniPlayerBoundsChanged: (Rect) -> Unit,
    content: @Composable (BottomBarLayoutInsets) -> Unit
) {
    val (owner, presentation) = rememberManagedProcessingBannerSession()
    val backdrops = LocalAdvancedGlassBackdrops.current
    val contentCaptureModifier = if (backdrops == null) {
        Modifier
    } else {
        Modifier.captureAdvancedGlassBackdrop(backdrops.content)
    }.then(scrollSource)
    val edgePx = with(LocalDensity.current) { MANAGED_LIBRARY_PROCESSING_REVEAL_EDGE.toPx() }
    val thresholdPx = with(LocalDensity.current) { MANAGED_LIBRARY_PROCESSING_DRAG_THRESHOLD.toPx() }
    val barFocus = remember { FloatingBarFocus() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = layoutInsets.navContentBottomPadding)
            .clipToBounds()
            .managedProcessingRevealGesture(
                collapsed = presentation.revealGestureEnabled,
                edgePx = edgePx,
                thresholdPx = thresholdPx,
                onExpand = owner::expand
            )
    ) {
        AppManagedProcessingBanner(presentation, owner::collapse)
        Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
            // 页面和拖拽歌曲一起进入底栏模糊取样，播放器自身保持在取样层外
            AppDragOverlayHost(modifier = barFocus.page.fillMaxSize().then(contentCaptureModifier)) {
                content(layoutInsets)
            }
            AppMiniPlayerOverlay(
                miniPlayer = miniPlayer,
                showNowPlaying = showNowPlaying,
                scrollCollapsed = scrollCollapsed,
                offlineMode = offlineMode,
                bottomPadding = layoutInsets.miniPlayerBottomPadding,
                onExpandNowPlaying = onExpandNowPlaying,
                onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource,
                onBoundsChanged = onMiniPlayerBoundsChanged,
                modifier = barFocus.bar
            )
        }
    }
}

private fun managedProcessingBannerEnterTransition() =
    fadeIn(animationSpec = tween(durationMillis = 180)) +
        slideInVertically(
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
            initialOffsetY = { -it / 2 }
        ) +
        expandVertically(
            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top
        )

private fun managedProcessingBannerExitTransition() =
    fadeOut(animationSpec = tween(durationMillis = 160)) +
        slideOutVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            targetOffsetY = { -it / 2 }
        ) +
        shrinkVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top
        )

@Composable
private fun BoxScope.AppManagedProcessingBanner(
    presentation: AppManagedProcessingBannerPresentation,
    onCollapsedChange: (Boolean) -> Unit
) {
    AnimatedVisibility(
        visible = presentation.visible,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .zIndex(MANAGED_LIBRARY_PROCESSING_Z_INDEX),
        enter = managedProcessingBannerEnterTransition(),
        exit = managedProcessingBannerExitTransition()
    ) {
        ManagedLibraryProcessingBanner(
            state = presentation.state,
            migrationProgress = presentation.progress,
            modifier = Modifier,
            interactive = presentation.visible,
            onCollapsedChange = onCollapsedChange
        )
    }
}

private data class AppMiniPlayerPlaybackControls(
    val playbackRequested: Boolean,
    val playing: Boolean,
    val usbPreparing: Boolean,
    val routeMuted: Boolean
)

@Composable
private fun rememberMiniPlayerPlaybackControls(): AppMiniPlayerPlaybackControls {
    val playbackRequested by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val usbPreparing by PlayerManager.usbExclusivePlaybackPreparingFlow.collectAsStateWithLifecycle()
    val routeMuted by PlayerManager.audioRouteMuteSuppressedFlow.collectAsStateWithLifecycle()
    return AppMiniPlayerPlaybackControls(
        playbackRequested = playbackRequested,
        playing = playing,
        usbPreparing = usbPreparing,
        routeMuted = routeMuted
    )
}

@Composable
private fun rememberAdaptiveMiniPlayerActions(
    visible: Boolean,
    offlineMode: Boolean,
    onOpenCurrentPlaybackSource: (() -> Unit)?
): MiniPlayerTabletControls? {
    if (LocalConfiguration.current.smallestScreenWidthDp < PHONE_SMALLEST_SCREEN_WIDTH_DP) {
        return null
    }
    return rememberMiniPlayerTabletActions(
        visible = visible,
        offlineMode = offlineMode,
        onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource
    )
}

@Composable
private fun AppMiniPlayerOverlay(
    miniPlayer: () -> AppMiniPlayerPresentation,
    showNowPlaying: () -> Boolean,
    scrollCollapsed: () -> Boolean,
    offlineMode: Boolean,
    bottomPadding: Dp,
    onExpandNowPlaying: () -> Unit,
    onOpenCurrentPlaybackSource: (() -> Unit)?,
    onBoundsChanged: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val presentation = miniPlayer()
    val controls = rememberMiniPlayerPlaybackControls()
    val lanControls = moe.ouom.neriplayer.ui.component.playback.lan.rememberLanPlaybackControls()
    val resources = LocalResources.current
    val nowPlayingShown = showNowPlaying()
    val collapsedByScroll = scrollCollapsed()
    val coverFlight = LocalSharedCoverFlight.current
    SideEffect { coverFlight?.miniPlayerStowed = collapsedByScroll }
    val miniPlayerVisible = floatingPlaybackChromeVisible(
        requested = shouldShowMiniPlayer(presentation.hasSong, nowPlayingShown, collapsedByScroll)
    )
    var useScrollStowTransition by remember { mutableStateOf(false) }
    if (collapsedByScroll && !nowPlayingShown) {
        useScrollStowTransition = true
    } else if (!miniPlayerVisible) {
        // 播放页覆盖或软键盘避让时沿用原有过渡，不套用滚动收纳曲线
        useScrollStowTransition = false
    }
    val tabletControls = rememberAdaptiveMiniPlayerActions(
        visible = miniPlayerVisible,
        offlineMode = offlineMode,
        onOpenCurrentPlaybackSource = onOpenCurrentPlaybackSource
    )
    val enterTransition = if (useScrollStowTransition) {
        miniPlayerScrollRevealEnterTransition()
    } else {
        slideInVertically(
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            initialOffsetY = { it / 2 }
        ) + fadeIn(animationSpec = tween(durationMillis = 180))
    }
    val exitTransition = if (useScrollStowTransition) {
        miniPlayerScrollStowExitTransition()
    } else {
        slideOutVertically(
            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            targetOffsetY = { it / 2 }
        ) + fadeOut(animationSpec = tween(durationMillis = 120))
    }
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = miniPlayerVisible,
            modifier = modifier
                .align(Alignment.BottomStart)
                .padding(bottom = bottomPadding)
                .zIndex(MINI_PLAYER_OVERLAY_Z_INDEX),
            enter = enterTransition,
            exit = exitTransition
        ) {
            CompositionLocalProvider(LocalMiniPlayerSubtitle provides presentation.song?.subtitle) {
                NeriMiniPlayer(
                    title = presentation.title(resources),
                    artist = presentation.artist(),
                    coverUrl = presentation.coverUrl,
                    visualCoverUrl = presentation.visualCoverUrl,
                    coverIdentityKey = presentation.songVisualKey,
                    visualCoverIdentityKey = presentation.visualCoverSongKey,
                    hasCurrentSong = presentation.hasSong,
                    clearCover = presentation.song.hasKnownEmptyLocalCover(),
                    isPlaying = controls.playbackRequested,
                    playPauseEnabled = !controls.usbPreparing && lanControls.permissions.playPause,
                    skipEnabled = lanControls.permissions.seek,
                    modifier = Modifier.testTag("appMiniPlayer")
                        .onGloballyPositioned { coordinates ->
                            onBoundsChanged(coordinates.boundsInRoot())
                        },
                    onPlayPause = { PlayerManager.togglePlayPause() },
                    onPrevious = { PlayerManager.previous() },
                    onNext = { PlayerManager.next() },
                    onExpand = onExpandNowPlaying,
                    enableBlur = presentation.enableBlur,
                    offlineMode = offlineMode,
                    isPlaybackWaiting = resolvePlaybackWaiting(
                        playbackRequested = controls.playbackRequested,
                        isPlaying = controls.playing,
                        usbPlaybackPreparing = controls.usbPreparing,
                        lanPreparing = lanControls.preparing
                    ),
                    immediatePlaybackWaiting = lanControls.preparing,
                    isAudioRouteMuted = controls.routeMuted,
                    tabletControls = tabletControls
                )
            }
        }
    }
}
