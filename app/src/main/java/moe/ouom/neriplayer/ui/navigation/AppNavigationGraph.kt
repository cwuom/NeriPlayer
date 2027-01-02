package moe.ouom.neriplayer.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.google.gson.Gson
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.download.DownloadManagerScreen
import moe.ouom.neriplayer.ui.screen.download.DownloadProgressScreen
import moe.ouom.neriplayer.ui.screen.debug.BiliApiProbeScreen
import moe.ouom.neriplayer.ui.screen.debug.CrashLogListScreen
import moe.ouom.neriplayer.ui.screen.debug.ListenTogetherDebugScreen
import moe.ouom.neriplayer.ui.screen.debug.LogListScreen
import moe.ouom.neriplayer.ui.screen.debug.NeteaseApiProbeScreen
import moe.ouom.neriplayer.ui.screen.debug.SearchApiProbeScreen
import moe.ouom.neriplayer.ui.screen.debug.SpatialAudioDebugScreen
import moe.ouom.neriplayer.ui.screen.debug.UsbExclusiveDebugScreen
import moe.ouom.neriplayer.ui.screen.debug.YouTubeApiProbeScreen
import moe.ouom.neriplayer.ui.viewmodel.debug.LogViewerScreen
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.NAV_HOST_LAYER_Z_INDEX
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.screen.calibration.registerHeadFitRoute
import moe.ouom.neriplayer.ui.screen.calibration.registerHeadphoneCalibrationRoute
import moe.ouom.neriplayer.ui.screen.recognition.registerSongRecognitionRoute

internal val navigationGson: Gson by lazy(LazyThreadSafetyMode.PUBLICATION) { Gson() }

internal fun neteasePlaylistSourceRoute(playlist: PlaylistSummary): String {
    return "playlist_detail/${Uri.encode(navigationGson.toJson(playlist))}"
}

internal fun neteaseAlbumSourceRoute(album: AlbumSummary): String {
    return "netease_album_detail/${Uri.encode(navigationGson.toJson(album))}"
}

internal fun biliPlaylistSourceRoute(playlist: BiliPlaylist): String {
    return "bili_playlist_detail/${Uri.encode(navigationGson.toJson(playlist))}"
}

internal fun biliUploaderSourceRoute(uploader: BiliUploaderSummary): String {
    return "bili_uploader_detail/${Uri.encode(navigationGson.toJson(uploader))}"
}

internal fun localPlaylistSourceRoute(id: Long): String {
    return "local_playlist_detail/$id"
}

internal fun modPageSourceRoute(link: ModPageLink): String {
    return "mod_page/${Uri.encode(link.encode())}"
}

internal class AppNavigationGraphPresentation(
    val startDestination: String,
    val coherentFeedbackEnabled: Boolean,
    val offlineMode: Boolean,
    val renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
)

internal class AppNavigationMediaActions(
    val playSongs: (List<SongItem>, Int, String?) -> Unit,
    val playBiliAudio: (List<BiliVideoItem>, Int, String?) -> Unit,
    val playBiliParts: (VideoBasicInfo, Int, String, String?) -> Unit,
    val onNeteaseAlbumClick: (AlbumSummary) -> Unit,
    val onYouTubePlaylistClick: (YouTubeMusicPlaylist) -> Unit,
    val onYouTubeCreatorClick: (YouTubeMusicCreatorSummary) -> Unit
) {
    val onSongClick: (List<SongItem>, Int) -> Unit = { songs, index ->
        playSongs(songs, index, null)
    }
}

internal class AppNavigationGraphOwner(
    val navController: NavHostController,
    val presentation: AppNavigationGraphPresentation,
    val mediaActions: AppNavigationMediaActions
) {
    fun NavGraphBuilder.registerRoutes() {
        registerDiscoveryAndMediaRoutes(
            navController, presentation, mediaActions, mediaActions.onSongClick
        )
        registerLibraryAndUtilityRoutes(
            navController, presentation, mediaActions, mediaActions.onSongClick
        )
    }
}


@Composable
internal fun AppNavigationGraph(
    owner: AppNavigationGraphOwner
) {
    val graphOwner = rememberAppNavigationGraphOwner(owner)
    val builder: NavGraphBuilder.() -> Unit = remember(graphOwner) {
        { graphOwner.run { registerRoutes() } }
    }
    val coherent = graphOwner.presentation.coherentFeedbackEnabled
    val motion = LocalMainTabReturnMotion.current
    NavHost(
        navController = owner.navController,
        startDestination = owner.presentation.startDestination,
        modifier = Modifier
            .fillMaxSize()
            .zIndex(NAV_HOST_LAYER_Z_INDEX)
            .then(motion?.hostModifier ?: Modifier),
        // 预测返回有独立的默认缩放，必须和松手后使用同一套页面转场
        predictivePopEnterTransition = {
            when {
                isMainTabRoute(targetState.destination.route) -> mainTabEnterTransition(coherent)
                isDebugChildRoute(targetState.destination.route) -> debugNavigationEnterTransition(coherent)
                else -> transparentDetailPopEnterTransition(coherent)
            }
        },
        predictivePopExitTransition = {
            when {
                isMainTabRoute(initialState.destination.route) -> mainTabExitTransition(coherent)
                isDebugChildRoute(initialState.destination.route) -> debugNavigationExitTransition(coherent)
                else -> transparentDetailPopExitTransition(coherent)
            }
        },
        builder = builder
    )
}

@Composable
internal fun rememberAppNavigationGraphOwner(
    owner: AppNavigationGraphOwner
): AppNavigationGraphOwner {
    val latestOwner = rememberUpdatedState(owner)
    val presentation = owner.presentation
    // TAB 重组只更新回调，避免重新构建整张导航图和路由正则
    return remember(
        owner.navController,
        presentation.startDestination,
        presentation.coherentFeedbackEnabled,
        presentation.offlineMode
    ) {
        AppNavigationGraphOwner(
            navController = owner.navController,
            presentation = AppNavigationGraphPresentation(
                startDestination = presentation.startDestination,
                coherentFeedbackEnabled = presentation.coherentFeedbackEnabled,
                offlineMode = presentation.offlineMode,
                renderScene = { route, content ->
                    latestOwner.value.presentation.renderScene(this, route, content)
                }
            ),
            mediaActions = AppNavigationMediaActions(
                playSongs = { songs, index, sourceRoute ->
                    latestOwner.value.mediaActions.playSongs(songs, index, sourceRoute)
                },
                playBiliAudio = { videos, index, sourceRoute ->
                    latestOwner.value.mediaActions.playBiliAudio(videos, index, sourceRoute)
                },
                playBiliParts = { videoInfo, index, coverUrl, sourceRoute ->
                    latestOwner.value.mediaActions.playBiliParts(videoInfo, index, coverUrl, sourceRoute)
                },
                onNeteaseAlbumClick = { album ->
                    latestOwner.value.mediaActions.onNeteaseAlbumClick(album)
                },
                onYouTubePlaylistClick = { playlist ->
                    latestOwner.value.mediaActions.onYouTubePlaylistClick(playlist)
                },
                onYouTubeCreatorClick = { creator ->
                    latestOwner.value.mediaActions.onYouTubeCreatorClick(creator)
                }
            )
        )
    }
}

private fun NavGraphBuilder.registerDiscoveryAndMediaRoutes(
    navController: NavHostController,
    presentation: AppNavigationGraphPresentation,
    mediaActions: AppNavigationMediaActions,
    onSongClick: (List<SongItem>, Int) -> Unit,
) {
    registerHomeTabRoutes(presentation.coherentFeedbackEnabled)
    registerNeteaseDetailRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.offlineMode,
        mediaActions.playSongs, onSongClick, mediaActions.onNeteaseAlbumClick,
        presentation.renderScene
    )
    registerYouTubeDetailRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.offlineMode,
        onSongClick, mediaActions.onYouTubePlaylistClick,
        mediaActions.onYouTubeCreatorClick, presentation.renderScene
    )
    registerBiliDetailRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.offlineMode,
        mediaActions.playBiliAudio, mediaActions.playBiliParts,
        presentation.renderScene
    )
}

private fun NavGraphBuilder.registerLibraryAndUtilityRoutes(
    navController: NavHostController,
    presentation: AppNavigationGraphPresentation,
    mediaActions: AppNavigationMediaActions,
    onSongClick: (List<SongItem>, Int) -> Unit,
) {
    registerExploreLibraryTabsRoutes(presentation.coherentFeedbackEnabled)
    registerLibraryDetailRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.offlineMode,
        mediaActions.playSongs, mediaActions.playBiliParts, onSongClick, presentation.renderScene
    )
    registerSongRecognitionRoute(navController, presentation)
    registerHeadphoneCalibrationRoute(navController, presentation)
    registerHeadFitRoute(navController, presentation)
    registerModRoutes(navController, presentation)
    registerSettingsTabRoutes(presentation.coherentFeedbackEnabled)
    registerDownloadRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.offlineMode,
        presentation.renderScene
    )
    registerDebugTabRoutes(presentation.coherentFeedbackEnabled)
    registerDebugToolRoutes(
        navController, presentation.coherentFeedbackEnabled, presentation.renderScene
    )
}

private fun NavGraphBuilder.registerSettingsTabRoutes(
    coherentFeedbackEnabled: Boolean
) {
    composable(
        Destinations.Settings.route,
        enterTransition = {
            mainTabEnterTransition(coherentFeedbackEnabled)
        },
        exitTransition = {
            mainTabExitTransition(coherentFeedbackEnabled)
        },
        popEnterTransition = {
            mainTabEnterTransition(coherentFeedbackEnabled)
        },
        popExitTransition = {
            mainTabExitTransition(coherentFeedbackEnabled)
        }
    ) { BindMainTabReturnMotion() }

}

private fun NavGraphBuilder.registerDownloadRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.DownloadManager.route,
        enterTransition = {
            transparentDetailEnterTransition(coherentFeedbackEnabled)
        },
        exitTransition = {
            transparentDetailExitTransition(coherentFeedbackEnabled)
        },
        popEnterTransition = {
            transparentDetailPopEnterTransition(coherentFeedbackEnabled)
        },
        popExitTransition = {
            transparentDetailPopExitTransition(coherentFeedbackEnabled)
        }
    ) {
        val downloadManagerListState = rememberSaveable(
            saver = LazyListState.Saver
        ) { LazyListState() }
        renderScene(Destinations.DownloadManager.route) {
            DownloadManagerScreen(
                onBack = { navController.popBackStack() },
                onOpenDownloadProgress = {
                    navController.navigate(
                        Destinations.DownloadProgress.route
                    )
                },
                listState = downloadManagerListState,
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.DownloadProgress.route,
        enterTransition = {
            transparentDetailEnterTransition(coherentFeedbackEnabled)
        },
        exitTransition = {
            transparentDetailExitTransition(coherentFeedbackEnabled)
        },
        popEnterTransition = {
            transparentDetailPopEnterTransition(coherentFeedbackEnabled)
        },
        popExitTransition = {
            transparentDetailPopExitTransition(coherentFeedbackEnabled)
        }
    ) {
        val downloadProgressListState = rememberSaveable(
            saver = LazyListState.Saver
        ) { LazyListState() }
        renderScene(Destinations.DownloadProgress.route) {
            DownloadProgressScreen(
                onBack = { navController.popBackStack() },
                listState = downloadProgressListState
            )
        }
    }

}

private fun NavGraphBuilder.registerDebugTabRoutes(
    coherentFeedbackEnabled: Boolean
) {
    composable(
        Destinations.Debug.route,
        enterTransition = {
            mainTabEnterTransition(coherentFeedbackEnabled)
        },
        exitTransition = {
            mainTabExitTransition(coherentFeedbackEnabled)
        },
        popEnterTransition = {
            mainTabEnterTransition(coherentFeedbackEnabled)
        },
        popExitTransition = {
            mainTabExitTransition(coherentFeedbackEnabled)
        }
    ) { BindMainTabReturnMotion() }

}

private fun NavGraphBuilder.registerDebugToolRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    fun tool(destination: Destinations, page: @Composable () -> Unit) = composable(
        route = destination.route,
        enterTransition = { debugNavigationEnterTransition(coherentFeedbackEnabled) },
        exitTransition = { debugNavigationExitTransition(coherentFeedbackEnabled) },
        popEnterTransition = { debugNavigationEnterTransition(coherentFeedbackEnabled) },
        popExitTransition = { debugNavigationExitTransition(coherentFeedbackEnabled) }
    ) { renderScene(destination.route, page) }
    val openLog: (String) -> Unit = { navController.navigate(Destinations.DebugLogViewer.createRoute(it)) }

    tool(Destinations.DebugListenTogether) { ListenTogetherDebugScreen() }
    tool(Destinations.DebugUsbExclusive) { UsbExclusiveDebugScreen() }
    tool(Destinations.DebugSpatialAudio) { SpatialAudioDebugScreen() }
    tool(Destinations.DebugYouTube) { YouTubeApiProbeScreen() }
    tool(Destinations.DebugBili) { BiliApiProbeScreen() }
    tool(Destinations.DebugNetease) { NeteaseApiProbeScreen() }
    tool(Destinations.DebugSearch) { SearchApiProbeScreen() }
    tool(Destinations.DebugLogsList) { LogListScreen(onBack = { navController.popBackStack() }, onLogFileClick = openLog) }
    tool(Destinations.DebugCrashLogsList) { CrashLogListScreen(onBack = { navController.popBackStack() }, onLogFileClick = openLog) }

    composable(
        route = Destinations.DebugLogViewer.route,
        arguments = listOf(navArgument("filePath") { type = NavType.StringType }),
        enterTransition = {
            debugNavigationEnterTransition(coherentFeedbackEnabled)
        },
        exitTransition = {
            debugNavigationExitTransition(coherentFeedbackEnabled)
        },
        popEnterTransition = {
            debugNavigationEnterTransition(coherentFeedbackEnabled)
        },
        popExitTransition = {
            debugNavigationExitTransition(coherentFeedbackEnabled)
        }
    ) { backStackEntry ->
        val filePath = debugLogViewerFilePath(backStackEntry.arguments?.getString("filePath"))
        renderScene(Destinations.DebugLogViewer.route) {
            LogViewerScreen(
                filePath = filePath,
                onBack = { navController.popBackStack() }
            )
        }
    }

}

internal fun previousNavigationRoute(navController: NavHostController): String? =
    navController.previousBackStackEntry?.let { it.destination.route }

internal fun debugLogViewerFilePath(path: String?): String = path.orEmpty()
