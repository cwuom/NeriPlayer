package moe.ouom.neriplayer.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.navigation.NavHostController
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.MainTabLayerTransitionState
import moe.ouom.neriplayer.ui.navigation.MainTabNavigationMotionState
import moe.ouom.neriplayer.ui.navigation.MainTabReselectDispatcher
import moe.ouom.neriplayer.ui.navigation.isMainTabReselect
import moe.ouom.neriplayer.ui.navigation.mainTabDetailContentOffsetEasing
import moe.ouom.neriplayer.ui.navigation.modPageSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteaseAlbumSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteasePlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.rememberMainTabLayerTransitionState
import moe.ouom.neriplayer.ui.navigation.resolveMainTabBackgroundMotionDurationMillis
import moe.ouom.neriplayer.ui.navigation.resolveMainTabNavigationMotionState
import moe.ouom.neriplayer.ui.navigation.resolveMainTabNavigationMotionTarget
import moe.ouom.neriplayer.ui.navigation.shouldAcceptObservedMainTabRoute
import moe.ouom.neriplayer.ui.navigation.shouldDispatchMainTabNavigation
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

/**
 * 主标签页的选中项、尚未被导航栈确认的跳转和重复点击分发
 *
 * 当前路由在点击时向导航栈现取，不由调用方传入：捕获了路由的局部函数引用按函数名判等，
 * Compose 会一直沿用首次组合的那份。展开折叠屏时侧栏新建于首页，旧引用便永远以为当前在首页，
 * 再点首页只换了内容、没有导航，高亮停在上一个标签
 */
@Stable
internal class AppMainTabNavigator(
    selectedRoute: MutableState<String>,
    pendingRoute: MutableState<String?>,
    /** 返回栈最底下的标签，切换标签时退回到它再打开新的 */
    val rootRoute: MutableState<String>,
    val transitionState: MainTabLayerTransitionState,
    val reselectDispatcher: MainTabReselectDispatcher,
    private val navController: NavHostController
) {
    var selectedRoute by selectedRoute
    var pendingRoute by pendingRoute

    private val currentRoute: String? get() = navController.currentDestination?.route

    fun navigate(route: String) {
        if (selectedRoute != route) {
            selectedRoute = route
        }
        transitionState.request(route)
        if (
            !shouldDispatchMainTabNavigation(
                currentRoute = currentRoute,
                pendingRoute = pendingRoute,
                targetRoute = route
            )
        ) {
            return
        }
        pendingRoute = route
        navController.navigate(route) {
            popUpTo(rootRoute.value) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 只有底栏/侧栏点击才区分重复点击，快捷方式等程序化跳转保持原有切换语义
    fun onClicked(route: String) {
        if (
            isMainTabReselect(
                selectedRoute = selectedRoute,
                currentRoute = currentRoute,
                pendingRoute = pendingRoute,
                targetRoute = route
            )
        ) {
            reselectDispatcher.dispatch(route)
            return
        }
        navigate(route)
    }
}

/** 选中项随导航起点保存；导航栈确认目标路由后清除待定跳转 */
@Composable
internal fun rememberAppMainTabNavigator(
    navController: NavHostController,
    navHostStartDestination: String,
    currentRoute: () -> String?
): AppMainTabNavigator {
    val selectedRoute = rememberSaveable(navHostStartDestination) {
        mutableStateOf(navHostStartDestination)
    }
    val rootRoute = rememberSaveable(navHostStartDestination) {
        mutableStateOf(navHostStartDestination)
    }
    val pendingRoute = remember(navHostStartDestination) {
        mutableStateOf<String?>(null)
    }
    val transitionState = rememberMainTabLayerTransitionState(
        // 只取起始标签，不订阅之后的切换
        remember(selectedRoute) { Snapshot.withoutReadObservation { selectedRoute.value } }
    )
    MainTabRouteConfirmation(currentRoute, selectedRoute, pendingRoute)
    val reselectDispatcher = remember { MainTabReselectDispatcher() }
    return remember(selectedRoute, pendingRoute, rootRoute, transitionState, reselectDispatcher, navController) {
        AppMainTabNavigator(
            selectedRoute = selectedRoute,
            pendingRoute = pendingRoute,
            rootRoute = rootRoute,
            transitionState = transitionState,
            reselectDispatcher = reselectDispatcher,
            navController = navController
        )
    }
}

@Composable
private fun MainTabRouteConfirmation(
    currentRoute: () -> String?,
    selectedRoute: MutableState<String>,
    pendingRoute: MutableState<String?>
) {
    val observedRoute = currentRoute()
    // 同一帧内切走又切回时路由没有变化，也要靠待定跳转自身的变化来确认，否则它会一直挂着
    LaunchedEffect(observedRoute, pendingRoute.value, selectedRoute) {
        if (shouldAcceptObservedMainTabRoute(observedRoute = observedRoute, pendingRoute = pendingRoute.value)) {
            selectedRoute.value = checkNotNull(observedRoute)
            if (pendingRoute.value == observedRoute) {
                pendingRoute.value = null
            }
        }
    }
}

/** 进入详情页；从播放页跳回播放来源时先收起播放页和歌词页 */
internal class AppDetailNavigator(
    private val navController: NavHostController,
    private val nowPlaying: AppNowPlayingState
) {
    fun navigateToNeteaseAlbum(
        album: AlbumSummary,
        afterNavigate: () -> Unit = {}
    ) {
        navController.navigate(neteaseAlbumSourceRoute(album)) {
            launchSingleTop = true
        }
        afterNavigate()
    }

    fun navigateToNeteasePlaylist(playlist: PlaylistSummary) {
        if (playlist.id <= 0L) return
        navController.navigate(neteasePlaylistSourceRoute(playlist)) {
            launchSingleTop = true
        }
    }

    /** 连点两下只打开一次。同一个模组的另一页要叠上去，不能替换现在这页 */
    fun navigateToModPage(link: ModPageLink) {
        // 就在这一页上时，播放页可能正盖着它
        nowPlaying.showLyrics = false
        nowPlaying.show = false
        val opened = navController.currentBackStackEntry?.arguments?.getString("link")
        if (opened == link.encode()) return
        navController.navigate(modPageSourceRoute(link))
    }

    fun navigateToPlaybackSourceRoute(route: String) {
        nowPlaying.showLyrics = false
        nowPlaying.show = false
        navController.navigate(route) {
            launchSingleTop = true
        }
    }

    fun navigateToHeadphoneCalibration() = navigateToPlaybackSourceRoute(Destinations.HeadphoneCalibration.route)
    fun navigateToHeadFit() = navigateToPlaybackSourceRoute(Destinations.HeadFit.route)

    fun navigateToNeteaseArtist(artist: NeteaseArtistSummary) = navController.navigateToNeteaseArtist(artist)
    fun navigateToBiliUploader(uploader: BiliUploaderSummary) = navController.navigateToBiliUploader(uploader)
    fun navigateToYouTubeMusicCreator(creator: YouTubeMusicCreatorSummary) =
        navController.navigateToYouTubeMusicCreator(creator)
    fun navigateToYouTubeMusicPlaylist(playlist: YouTubeMusicPlaylist) =
        navController.navigateToYouTubeMusicPlaylist(playlist)
}

/** 主标签页与详情页之间的背景交接进度；绘制阶段通过返回的函数读取 */
@Composable
internal fun rememberMainTabNavigationMotion(
    visibility: State<AppNavigationVisibility>,
    coherentFeedbackEnabled: Boolean
): () -> MainTabNavigationMotionState {
    // 标签页之间切换不改变目标，派生之后就不会惊动调用方
    val mainTabMotionTarget by remember(visibility, coherentFeedbackEnabled) {
        derivedStateOf(structuralEqualityPolicy()) {
            resolveMainTabNavigationMotionTarget(
                currentRoute = visibility.value.currentRoute,
                visibleRoutes = visibility.value.routes,
                coherentFeedbackEnabled = coherentFeedbackEnabled
            )
        }
    }
    val mainTabBackgroundProgress = animateFloatAsState(
        targetValue = mainTabMotionTarget.targetProgress,
        animationSpec = tween(
            durationMillis = resolveMainTabBackgroundMotionDurationMillis(
                targetProgress = mainTabMotionTarget.targetProgress,
                coherentFeedbackEnabled = coherentFeedbackEnabled,
                debugSceneVisible = mainTabMotionTarget.debugSceneVisible
            ),
            easing = mainTabDetailContentOffsetEasing()
        ),
        label = "main_tab_detail_content_handoff"
    )
    return remember(
        mainTabMotionTarget.backgroundMotion,
        mainTabBackgroundProgress
    ) {
        {
            resolveMainTabNavigationMotionState(
                backgroundMotion = mainTabMotionTarget.backgroundMotion,
                progress = mainTabBackgroundProgress.value
            )
        }
    }
}

/** 从歌词页进入专辑后，返回离开专辑页时重新打开歌词页 */
@Composable
internal fun LyricsAlbumReturnEffect(
    observedRoute: () -> String?,
    nowPlaying: AppNowPlayingState
) {
    val currentRoute = observedRoute()
    LaunchedEffect(currentRoute, nowPlaying.restoreLyricsAfterAlbumBack) {
        if (!nowPlaying.restoreLyricsAfterAlbumBack) {
            nowPlaying.lyricsAlbumRouteObserved = false
            return@LaunchedEffect
        }
        if (currentRoute == Destinations.NeteaseAlbumDetail.route) {
            nowPlaying.lyricsAlbumRouteObserved = true
            return@LaunchedEffect
        }
        if (nowPlaying.lyricsAlbumRouteObserved) {
            nowPlaying.restoreLyricsAfterAlbumBack = false
            nowPlaying.lyricsAlbumRouteObserved = false
            nowPlaying.showLyrics = true
            nowPlaying.show = true
        }
    }
}
