package moe.ouom.neriplayer.ui.screen.host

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
 * File: moe.ouom.neriplayer.ui.screen.host/ExploreHostScreen
 * Created: 2025/8/11
 */

import androidx.compose.animation.AnimatedContent
import moe.ouom.neriplayer.ui.navigation.HostSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.PassThroughHostSceneRenderer
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSection
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.ui.navigation.animateMainTabDetailCloseRootRevealFraction
import moe.ouom.neriplayer.ui.navigation.clipMainTabDetailCloseRoot
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.effect.glass.advancedGlassHostNavigationTransition
import moe.ouom.neriplayer.ui.effect.glass.animateAdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.navigation.rememberMainTabSceneRestoredEntry
import moe.ouom.neriplayer.ui.screen.artist.NeteaseArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.YouTubeMusicCreatorDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.YouTubeMusicCreatorItemsScreen
import moe.ouom.neriplayer.ui.screen.playlist.BiliPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteaseAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteasePlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.YouTubeMusicPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.ServerArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.serverArtistDetailKey
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreScreen
import moe.ouom.neriplayer.ui.navigation.shouldSuppressRestoredMainTabHostEntry
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

// 探索页选中项
internal sealed class ExploreSelectedItem {
    data class Netease(val playlist: PlaylistSummary) : ExploreSelectedItem()
    data class NeteaseArtist(val artist: NeteaseArtistSummary) : ExploreSelectedItem()
    data class NeteaseArtistAlbum(
        val artist: NeteaseArtistSummary,
        val album: AlbumSummary
    ) : ExploreSelectedItem()
    data class Bilibili(val playlist: BiliPlaylist) : ExploreSelectedItem()
    data class YouTubeMusic(
        val playlist: YouTubeMusicPlaylist,
        val parentCreator: YouTubeMusicCreatorSummary? = null
    ) : ExploreSelectedItem()
    data class YouTubeMusicCreator(
        val creator: YouTubeMusicCreatorSummary,
        val parentCreator: YouTubeMusicCreatorSummary? = null
    ) : ExploreSelectedItem()
    data class YouTubeMusicCreatorItems(
        val creator: YouTubeMusicCreatorSummary,
        val section: YouTubeMusicCreatorSection
    ) : ExploreSelectedItem()
    data class ServerAlbumDetail(val album: ServerAlbum) : ExploreSelectedItem()
    data class ServerArtistDetail(val artist: ServerArtist) : ExploreSelectedItem()
    data class ServerArtistAlbumDetail(
        val artist: ServerArtist,
        val album: ServerAlbum
    ) : ExploreSelectedItem()
}

internal fun youtubeMusicCreatorDetailStateKey(
    creator: YouTubeMusicCreatorSummary
): String {
    return "youtube_music_creator_detail_${creator.browseId}"
}

private val ExploreSelectedItem?.navigationDepth: Int
    get() = when (this) {
        null -> 0
        is ExploreSelectedItem.NeteaseArtistAlbum -> 2
        is ExploreSelectedItem.YouTubeMusicCreatorItems -> 2
        is ExploreSelectedItem.ServerArtistAlbumDetail -> 2
        is ExploreSelectedItem.YouTubeMusic -> if (parentCreator == null) 1 else 2
        is ExploreSelectedItem.YouTubeMusicCreator -> if (parentCreator == null) 1 else 2
        else -> 1
    }

internal fun resolveExploreSelectedDetailBackTarget(
    selected: ExploreSelectedItem?
): ExploreSelectedItem? {
    return when (selected) {
        is ExploreSelectedItem.NeteaseArtistAlbum -> {
            ExploreSelectedItem.NeteaseArtist(selected.artist)
        }
        is ExploreSelectedItem.ServerArtistAlbumDetail -> {
            ExploreSelectedItem.ServerArtistDetail(selected.artist)
        }
        is ExploreSelectedItem.YouTubeMusicCreatorItems -> {
            ExploreSelectedItem.YouTubeMusicCreator(selected.creator)
        }
        is ExploreSelectedItem.YouTubeMusic -> {
            selected.parentCreator?.let { creator ->
                ExploreSelectedItem.YouTubeMusicCreator(creator)
            }
        }
        is ExploreSelectedItem.YouTubeMusicCreator -> {
            selected.parentCreator?.let { creator ->
                ExploreSelectedItem.YouTubeMusicCreator(creator)
            }
        }
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExploreHostScreen(
    onOpenYouTubePlaylist: (YouTubeMusicPlaylist) -> Unit,
    onOpenYouTubeCreator: (YouTubeMusicCreatorSummary) -> Unit,
    onBiliUploaderClick: (BiliUploaderSummary) -> Unit,
    offlineMode: Boolean = false,
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onSongClickWithSourceRoute: (List<SongItem>, Int, String?) -> Unit = { songs, index, _ ->
        onSongClick(songs, index)
    },
    neteasePlaylistSourceRoute: (PlaylistSummary) -> String? = { null },
    onSongPlayPreservingQueue: (SongItem) -> Unit = {},
    onSongPlayNext: (SongItem) -> Unit = {},
    onSongAddToQueueEnd: (SongItem) -> Unit = {},
    onPlayParts: (VideoBasicInfo, Int, String) -> Unit = { _, _, _ -> },
    reselectRequests: MainTabReselectRequests? = null,
    coherentFeedbackEnabled: Boolean = false,
    renderScene: HostSceneRenderer = PassThroughHostSceneRenderer
) {
    var selected by remember { mutableStateOf<ExploreSelectedItem?>(null) }

    fun openExploreSelectedItem(item: ExploreSelectedItem) {
        selected = item
    }

    fun closeSelectedDetail() {
        selected = resolveExploreSelectedDetailBackTarget(selected)
    }

    LaunchedEffect(offlineMode) {
        if (offlineMode) {
            selected = null
        }
    }

    // 根页面才知道当前展示的是哪条列表（歌单网格 / YouTube 网格 / 搜索结果），回顶交给它处理
    val exploreRootReselectRequests = remember { MainTabReselectRequests() }
    MainTabReselectEffect(reselectRequests) {
        if (selected != null) {
            selected = null
        } else {
            exploreRootReselectRequests.dispatch()
        }
    }

    val gridStateSaver: Saver<LazyGridState, *> = LazyGridState.Saver
    val gridState = rememberSaveable(saver = gridStateSaver) {
        LazyGridState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val searchListStateSaver: Saver<LazyListState, *> = LazyListState.Saver
    val searchListState = rememberSaveable(saver = searchListStateSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val serverListState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val detailStateHolder = rememberSaveableStateHolder()
    val topAppBarState = rememberTopAppBarState()
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchScrollContextKey by rememberSaveable { mutableStateOf<String?>(null) }
    var serverScrollContextKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGridRestoreIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingGridRestoreOffset by rememberSaveable { mutableIntStateOf(0) }
    var pendingTopAppBarHeightOffset by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var pendingTopAppBarContentOffset by rememberSaveable { mutableFloatStateOf(Float.NaN) }

    fun captureExploreScrollPosition() {
        val position = gridState.captureHostScrollPosition()
        pendingGridRestoreIndex = position.index
        pendingGridRestoreOffset = position.offset
        pendingTopAppBarHeightOffset = topAppBarState.heightOffset
        pendingTopAppBarContentOffset = topAppBarState.contentOffset
    }

    val navigationTransition = rememberHostPredictiveBackTransition(
        targetState = selected,
        backEnabled = selected != null,
        backTargetState = resolveExploreSelectedDetailBackTarget(selected),
        onBack = { closeSelectedDetail() },
        label = "explore_host_switch"
    )

    LaunchedEffect(selected, pendingGridRestoreIndex) {
        val restoreIndex = pendingGridRestoreIndex ?: return@LaunchedEffect
        if (selected != null) return@LaunchedEffect
        gridState.restoreHostScrollPosition(
            HostScrollPosition(
                index = restoreIndex,
                offset = pendingGridRestoreOffset
            )
        )
        if (!pendingTopAppBarHeightOffset.isNaN()) {
            topAppBarState.heightOffset = pendingTopAppBarHeightOffset
        }
        if (!pendingTopAppBarContentOffset.isNaN()) {
            topAppBarState.contentOffset = pendingTopAppBarContentOffset
        }
        pendingGridRestoreIndex = null
        pendingGridRestoreOffset = 0
        pendingTopAppBarHeightOffset = Float.NaN
        pendingTopAppBarContentOffset = Float.NaN
    }
    val suppressRestoredSceneEntry = rememberMainTabSceneRestoredEntry()
    val detailCloseRootRevealFraction =
        navigationTransition.animateMainTabDetailCloseRootRevealFraction(
            navigationDepth = { item -> item.navigationDepth },
            label = "explore_host_detail_close"
        )

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
        navigationTransition.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            contentKey = { item ->
                when (item) {
                    is ExploreSelectedItem.NeteaseArtist -> "netease_artist_${item.artist.id}"
                    is ExploreSelectedItem.YouTubeMusicCreator -> youtubeMusicCreatorDetailStateKey(item.creator)
                    is ExploreSelectedItem.ServerAlbumDetail -> "server_album_${item.album.profileId}_${item.album.id}"
                    is ExploreSelectedItem.ServerArtistDetail -> serverArtistDetailKey(item.artist)
                    is ExploreSelectedItem.ServerArtistAlbumDetail -> "server_artist_album_${item.album.profileId}_${item.album.id}"
                    else -> item
                }
            },
            transitionSpec = {
                if (
                    shouldSuppressRestoredMainTabHostEntry(
                        restoredEntry = suppressRestoredSceneEntry,
                        initialDepth = initialState.navigationDepth,
                        targetDepth = targetState.navigationDepth
                    )
                ) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    advancedGlassHostNavigationTransition(
                        forward = targetState.navigationDepth > initialState.navigationDepth,
                        coherentFeedbackEnabled = coherentFeedbackEnabled,
                        targetContentZIndex = targetState.navigationDepth.toFloat()
                    )
                }.using(SizeTransform(clip = true))
            }
        ) { current ->
            val suppressRestoredSceneMotion = shouldSuppressRestoredMainTabHostEntry(
                restoredEntry = suppressRestoredSceneEntry,
                initialDepth = navigationTransition.currentState.navigationDepth,
                targetDepth = navigationTransition.targetState.navigationDepth
            )
            val sceneMotion = if (suppressRestoredSceneMotion) {
                AdvancedGlassSceneMotion.None
            } else {
                navigationTransition.animateAdvancedGlassSceneMotion(
                    sceneState = current,
                    coherentFeedbackEnabled = coherentFeedbackEnabled,
                    navigationDepth = { item -> item.navigationDepth },
                    label = "explore_host_scene"
                )
            }
            renderScene(sceneMotion, current.navigationDepth) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (current == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clipMainTabDetailCloseRoot(
                                    detailCloseRootRevealFraction
                                )
                        ) {
                            ExploreScreen(
                                gridState = gridState,
                                topAppBarState = topAppBarState,
                                reselectRequests = exploreRootReselectRequests,
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                searchListState = searchListState,
                                searchScrollContextKey = searchScrollContextKey,
                                onSearchScrollContextKeyChange = {
                                    searchScrollContextKey = it
                                },
                                serverListState = serverListState,
                                serverScrollContextKey = serverScrollContextKey,
                                onServerScrollContextKeyChange = {
                                    serverScrollContextKey = it
                                },
                                offlineMode = offlineMode,
                                onPlay = { pl ->
                                    if (selected != null) return@ExploreScreen
                                    captureExploreScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = pl.id,
                                            name = pl.name,
                                            picUrl = pl.picUrl,
                                            trackCount = pl.trackCount,
                                            source = "netease"
                                        )
                                    }
                                    openExploreSelectedItem(ExploreSelectedItem.Netease(pl))
                                },
                                onBiliPlaylistClick = { playlist ->
                                    captureExploreScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = playlist.mediaId,
                                            name = playlist.title,
                                            picUrl = playlist.coverUrl,
                                            trackCount = playlist.count,
                                            source = "bili",
                                            fid = playlist.fid,
                                            mid = playlist.mid,
                                            subtype = playlist.kind.name,
                                            subtitle = playlist.subtitle
                                        )
                                    }
                                    openExploreSelectedItem(ExploreSelectedItem.Bilibili(playlist))
                                },
                                onYouTubeMusicPlaylistClick = { pl ->
                                    captureExploreScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = stableYouTubeMusicId(
                                                pl.playlistId.ifBlank { pl.browseId }
                                            ),
                                            name = pl.title,
                                            picUrl = pl.coverUrl,
                                            trackCount = pl.trackCount,
                                            source = "youtubeMusic",
                                            browseId = pl.browseId,
                                            playlistId = pl.playlistId
                                        )
                                    }
                                    openExploreSelectedItem(ExploreSelectedItem.YouTubeMusic(pl))
                                },
                                onYouTubeCreatorClick = { creator ->
                                    captureExploreScrollPosition()
                                    openExploreSelectedItem(
                                        ExploreSelectedItem.YouTubeMusicCreator(creator)
                                    )
                                },
                                onBiliUploaderClick = onBiliUploaderClick,
                                onNeteaseArtistClick = { artist ->
                                    captureExploreScrollPosition()
                                    openExploreSelectedItem(ExploreSelectedItem.NeteaseArtist(artist))
                                },
                                onSongClick = onSongClick,
                                onSongPlayPreservingQueue = onSongPlayPreservingQueue,
                                onSongPlayNext = onSongPlayNext,
                                onSongAddToQueueEnd = onSongAddToQueueEnd,
                                onPlayParts = onPlayParts,
                                onServerAlbumClick = { album ->
                                    captureExploreScrollPosition()
                                    openExploreSelectedItem(ExploreSelectedItem.ServerAlbumDetail(album))
                                },
                                onServerArtistClick = { artist ->
                                    captureExploreScrollPosition()
                                    openExploreSelectedItem(ExploreSelectedItem.ServerArtistDetail(artist))
                                }
                            )
                        }
                    } else {
                        when (current) {
                            is ExploreSelectedItem.Netease -> {
                                NeteasePlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(
                                            songs,
                                            index,
                                            neteasePlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.NeteaseArtist -> {
                                detailStateHolder.SaveableStateProvider(
                                    "netease_artist_${current.artist.id}"
                                ) {
                                    NeteaseArtistDetailScreen(
                                        artist = current.artist,
                                        onBack = ::closeSelectedDetail,
                                        onSongClick = onSongClick,
                                        onAlbumClick = { album ->
                                            if (selected != current) return@NeteaseArtistDetailScreen
                                            openExploreSelectedItem(
                                                ExploreSelectedItem.NeteaseArtistAlbum(
                                                    artist = current.artist,
                                                    album = album
                                                )
                                            )
                                        },
                                        offlineMode = offlineMode
                                    )
                                }
                            }

                            is ExploreSelectedItem.NeteaseArtistAlbum -> {
                                NeteaseAlbumDetailScreen(
                                    album = current.album,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.Bilibili -> {
                                BiliPlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = ::closeSelectedDetail,
                                    onPlayAudio = { videos, index ->
                                        onSongClick(videos.map(BiliVideoItem::toExploreSongItem), index)
                                    },
                                    onPlayParts = onPlayParts,
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.YouTubeMusic -> {
                                YouTubeMusicPlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.YouTubeMusicCreator -> {
                                detailStateHolder.SaveableStateProvider(
                                    key = youtubeMusicCreatorDetailStateKey(current.creator)
                                ) {
                                    YouTubeMusicCreatorDetailScreen(
                                        creator = current.creator,
                                        onBack = ::closeSelectedDetail,
                                        onSongClick = onSongClick,
                                        onPlaylistClick = { playlist ->
                                            openExploreSelectedItem(
                                                ExploreSelectedItem.YouTubeMusic(
                                                    playlist = playlist.copy(
                                                        creatorName = playlist.creatorName.ifBlank {
                                                            current.creator.title
                                                        }
                                                    ),
                                                    parentCreator = current.creator
                                                )
                                            )
                                        },
                                        onCreatorClick = { creator ->
                                            openExploreSelectedItem(
                                                ExploreSelectedItem.YouTubeMusicCreator(
                                                    creator = creator,
                                                    parentCreator = current.creator
                                                )
                                            )
                                        },
                                        onSectionMoreClick = { section ->
                                            openExploreSelectedItem(
                                                ExploreSelectedItem.YouTubeMusicCreatorItems(
                                                    creator = current.creator,
                                                    section = section
                                                )
                                            )
                                        },
                                        offlineMode = offlineMode
                                    )
                                }
                            }

                            is ExploreSelectedItem.YouTubeMusicCreatorItems -> {
                                YouTubeMusicCreatorItemsScreen(
                                    section = current.section,
                                    creatorName = current.creator.title,
                                    onPlaylistClick = onOpenYouTubePlaylist,
                                    onCreatorClick = onOpenYouTubeCreator,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.ServerAlbumDetail -> {
                                ServerAlbumDetailScreen(
                                    album = current.album,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is ExploreSelectedItem.ServerArtistDetail -> {
                                detailStateHolder.SaveableStateProvider(
                                    key = serverArtistDetailKey(current.artist)
                                ) {
                                    ServerArtistDetailScreen(
                                        artist = current.artist,
                                        onBack = ::closeSelectedDetail,
                                        onAlbumClick = { album ->
                                            if (selected != current) return@ServerArtistDetailScreen
                                            openExploreSelectedItem(
                                                ExploreSelectedItem.ServerArtistAlbumDetail(
                                                    artist = current.artist,
                                                    album = album
                                                )
                                            )
                                        },
                                        offlineMode = offlineMode
                                    )
                                }
                            }

                            is ExploreSelectedItem.ServerArtistAlbumDetail -> {
                                ServerAlbumDetailScreen(
                                    album = current.album,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun BiliVideoItem.toExploreSongItem(): SongItem {
    return SongItem(
        id = id,
        name = title,
        artist = uploader,
        album = buildBiliSongAlbum(bvid = bvid),
        albumId = 0L,
        durationMs = durationSec * 1000L,
        coverUrl = coverUrl,
        channelId = "bilibili",
        audioId = id.toString()
    )
}
