package moe.ouom.neriplayer.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.runtime.Composable
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.history.RecentScreen
import moe.ouom.neriplayer.ui.screen.playlist.importer.PlaylistImportScreen
import moe.ouom.neriplayer.ui.screen.history.stats.PlaybackStatsScreen
import moe.ouom.neriplayer.ui.screen.artist.BiliUploaderDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.NeteaseArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.YouTubeMusicCreatorNavigationScreen
import moe.ouom.neriplayer.ui.screen.playlist.BiliPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteaseAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteasePlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.YouTubeMusicPlaylistDetailScreen
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

internal fun NavGraphBuilder.registerHomeTabRoutes(
    coherentFeedbackEnabled: Boolean
) {
    composable(
        Destinations.Home.route,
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

internal fun NavGraphBuilder.registerNeteaseDetailRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    playSongs: (List<SongItem>, Int, String?) -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    onNeteaseAlbumClick: (AlbumSummary) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.PlaylistDetail.route,
        arguments = listOf(navArgument("playlistJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val playlistJson = backStackEntry.arguments?.getString("playlistJson")
        val playlist = navigationGson.fromJson(playlistJson, PlaylistSummary::class.java)
        renderScene(
            Destinations.PlaylistDetail.route
        ) {
            NeteasePlaylistDetailScreen(
                playlist = playlist,
                onBack = { navController.popBackStack() },
                onSongClick = { songs, index ->
                    playSongs(
                        songs,
                        index,
                        neteasePlaylistSourceRoute(playlist)
                    )
                },
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.NeteaseAlbumDetail.route,
        arguments = listOf(navArgument("playlistJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val playlistJson = backStackEntry.arguments?.getString("playlistJson")
        val album = navigationGson.fromJson(playlistJson, AlbumSummary::class.java)
        renderScene(
            Destinations.NeteaseAlbumDetail.route
        ) {
            NeteaseAlbumDetailScreen(
                album = album,
                onBack = { navController.popBackStack() },
                onSongClick = { songs, index ->
                    playSongs(
                        songs,
                        index,
                        neteaseAlbumSourceRoute(album)
                    )
                },
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.NeteaseArtistDetail.route,
        arguments = listOf(navArgument("artistJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val artistJson = backStackEntry.arguments?.getString("artistJson")
        val artist = navigationGson.fromJson(artistJson, NeteaseArtistSummary::class.java)
        renderScene(
            Destinations.NeteaseArtistDetail.route
        ) {
            NeteaseArtistDetailScreen(
                artist = artist,
                onBack = { navController.popBackStack() },
                onSongClick = onSongClick,
                offlineMode = offlineMode,
                onAlbumClick = { album ->
                    onNeteaseAlbumClick(album)
                }
            )
        }
    }

}

internal fun NavGraphBuilder.registerYouTubeDetailRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    onSongClick: (List<SongItem>, Int) -> Unit,
    onYouTubePlaylistClick: (YouTubeMusicPlaylist) -> Unit,
    onYouTubeCreatorClick: (YouTubeMusicCreatorSummary) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.YouTubeMusicCreatorDetail.route,
        arguments = listOf(navArgument("creatorJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val creatorJson = backStackEntry.arguments
            ?.getString("creatorJson")
        val creator = navigationGson.fromJson(
            creatorJson,
            YouTubeMusicCreatorSummary::class.java
        )
        renderScene(
            Destinations.YouTubeMusicCreatorDetail.route
        ) {
            YouTubeMusicCreatorNavigationScreen(
                creator = creator,
                onBack = { navController.popBackStack() },
                onSongClick = onSongClick,
                onPlaylistClick = onYouTubePlaylistClick,
                onCreatorClick = onYouTubeCreatorClick,
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.YouTubeMusicPlaylistDetail.route,
        arguments = listOf(navArgument("playlistJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val playlistJson = backStackEntry.arguments
            ?.getString("playlistJson")
        val playlist = navigationGson.fromJson(
            playlistJson,
            YouTubeMusicPlaylist::class.java
        )
        renderScene(
            Destinations.YouTubeMusicPlaylistDetail.route
        ) {
            YouTubeMusicPlaylistDetailScreen(
                playlist = playlist,
                onBack = { navController.popBackStack() },
                onSongClick = onSongClick,
                offlineMode = offlineMode
            )
        }
    }

}

internal fun NavGraphBuilder.registerBiliDetailRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    playBiliAudio: (List<BiliVideoItem>, Int, String?) -> Unit,
    playBiliParts: (VideoBasicInfo, Int, String, String?) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.BiliPlaylistDetail.route,
        arguments = listOf(navArgument("playlistJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val playlist = navigationGson.fromJson(
            biliPlaylistRouteJson(backStackEntry), BiliPlaylist::class.java
        )
        val suppressBiliPlaylistVisibilityTransition =
            shouldUseInstantBiliUploaderPlaylistTransition(
                initialRoute = previousNavigationRoute(navController),
                targetRoute = Destinations.BiliPlaylistDetail.route
            )
        renderScene(
            Destinations.BiliPlaylistDetail.route
        ) {
            BiliPlaylistDetailScreen(
                playlist = playlist,
                suppressVisibilityTransition =
                    suppressBiliPlaylistVisibilityTransition,
                onBack = { navController.popBackStack() },
                onPlayAudio = { videos, index ->
                    playBiliAudio(
                        videos,
                        index,
                        biliPlaylistSourceRoute(playlist)
                    )
                },
                onPlayParts = { videoInfo, index, coverUrl ->
                    playBiliParts(
                        videoInfo,
                        index,
                        coverUrl,
                        biliPlaylistSourceRoute(playlist)
                    )
                },
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.BiliUploaderDetail.route,
        arguments = listOf(navArgument("uploaderJson") {
            type = NavType.StringType
        }),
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
    ) { backStackEntry ->
        val uploaderJson = backStackEntry.arguments
            ?.getString("uploaderJson")
        val uploader = navigationGson.fromJson(
            uploaderJson,
            BiliUploaderSummary::class.java
        )
        renderScene(
            Destinations.BiliUploaderDetail.route
        ) {
            BiliUploaderDetailScreen(
                uploader = uploader,
                onBack = { navController.popBackStack() },
                onPlayAudio = { videos, index ->
                    playBiliAudio(
                        videos,
                        index,
                        biliUploaderSourceRoute(uploader)
                    )
                },
                onPlayParts = { videoInfo, index, coverUrl ->
                    playBiliParts(
                        videoInfo,
                        index,
                        coverUrl,
                        biliUploaderSourceRoute(uploader)
                    )
                },
                onContentClick = { playlist ->
                    navController.navigate(
                        biliPlaylistSourceRoute(playlist)
                    ) {
                        launchSingleTop = true
                    }
                },
                offlineMode = offlineMode
            )
        }
    }

}

internal fun NavGraphBuilder.registerExploreLibraryTabsRoutes(
    coherentFeedbackEnabled: Boolean
) {
    composable(
        Destinations.Explore.route,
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

    composable(
        Destinations.Library.route,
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

internal fun NavGraphBuilder.registerLibraryDetailRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    playSongs: (List<SongItem>, Int, String?) -> Unit,
    playBiliParts: (VideoBasicInfo, Int, String, String?) -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.LocalPlaylistDetail.route,
        arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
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
    ) { backStackEntry ->
        val id = backStackEntry.arguments?.getLong("playlistId") ?: 0L
        renderScene(
            Destinations.LocalPlaylistDetail.route
        ) {
            LocalPlaylistDetailScreen(
                playlistId = id,
                onBack = { navController.popBackStack() },
                onDeleted = { navController.popBackStack() },
                onSongClick = { songs, index ->
                    playSongs(
                        songs,
                        index,
                        localPlaylistSourceRoute(id)
                    )
                },
                offlineMode = offlineMode,
                onPlayBiliParts = { info, index, coverUrl ->
                    playBiliParts(info, index, coverUrl, localPlaylistSourceRoute(id))
                }
            )
        }
    }

    registerLocalArtistDetailRoute(
        navController, coherentFeedbackEnabled, offlineMode, playSongs, renderScene
    )

    registerLibrarySecondaryRoutes(
        navController, coherentFeedbackEnabled, offlineMode, onSongClick, renderScene
    )
}

private fun NavGraphBuilder.registerLibrarySecondaryRoutes(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    onSongClick: (List<SongItem>, Int) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.Recent.route,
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
        renderScene(Destinations.Recent.route) {
            RecentScreen(
                onBack = { navController.popBackStack() },
                onSongClick = onSongClick,
                offlineMode = offlineMode
            )
        }
    }

    composable(
        route = Destinations.PlaylistImport.route,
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
        renderScene(Destinations.PlaylistImport.route) {
            PlaylistImportScreen(
                onBack = { navController.popBackStack() },
                onOpenPlaylist = { playlistId ->
                    // 导入页用完就退栈，从歌单返回时直接回到媒体库
                    navController.navigate(localPlaylistSourceRoute(playlistId)) {
                        popUpTo(Destinations.PlaylistImport.route) { inclusive = true }
                    }
                }
            )
        }
    }

    composable(
        route = Destinations.PlaybackStats.route,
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
        renderScene(Destinations.PlaybackStats.route) {
            PlaybackStatsScreen(
                onBack = { navController.popBackStack() },
                onSongClick = onSongClick,
                offlineMode = offlineMode
            )
        }
    }

}

internal fun NavGraphBuilder.registerLocalArtistDetailRoute(
    navController: NavHostController,
    coherentFeedbackEnabled: Boolean,
    offlineMode: Boolean,
    playSongs: (List<SongItem>, Int, String?) -> Unit,
    renderScene: @Composable AnimatedContentScope.(String?, @Composable () -> Unit) -> Unit
) {
    composable(
        route = Destinations.LocalArtistDetail.route,
        arguments = listOf(navArgument("artistName") { type = NavType.StringType }),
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
    ) { backStackEntry ->
        val artistName = localArtistRouteName(backStackEntry)
        renderScene(
            Destinations.LocalArtistDetail.route
        ) {
            LocalArtistDetailScreen(
                artistName = artistName,
                onBack = { navController.popBackStack() },
                onSongClick = { songs, index ->
                    playSongs(
                        songs,
                        index,
                        localArtistSourceRoute(artistName)
                    )
                },
                offlineMode = offlineMode
            )
        }
    }
}

internal fun localArtistRouteName(entry: NavBackStackEntry): String =
    entry.arguments?.getString("artistName").orEmpty()

private fun biliPlaylistRouteJson(entry: NavBackStackEntry): String? =
    entry.arguments?.getString("playlistJson")
