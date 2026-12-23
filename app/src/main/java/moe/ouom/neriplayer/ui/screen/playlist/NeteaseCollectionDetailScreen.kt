package moe.ouom.neriplayer.ui.screen.playlist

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
 * File: moe.ouom.neriplayer.ui.screen.playlist/NeteaseCollectionDetailScreen
 * Created: 2025/8/10
 */

import moe.ouom.neriplayer.ui.component.control.ClickableSurface
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlin.random.Random
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.download.startMissingSongDownloads
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.PlaylistLoadErrorDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadErrorText
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticFloatingActionButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.rememberMainTabDetailVisibilityState
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.list.rememberModPlaylist
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectActions
import moe.ouom.neriplayer.ui.screen.mod.place.neteaseCollectionSubject
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToNewLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchToggleSongFavorite
import moe.ouom.neriplayer.ui.screen.playlist.detail.playlistDetailTopBarColors
import moe.ouom.neriplayer.ui.screen.playlist.detail.rememberPlaylistDetailChrome
import moe.ouom.neriplayer.ui.viewmodel.playlist.NeteaseCollectionDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.util.search.playlistSearchValues

/** 专辑和歌单各编各的号，前面加上种类才不会混在一起 */
internal fun shownNeteaseCollection(id: Long, playlistSource: String, title: String?): ShownPlaylist =
    ShownPlaylist("netease", if (playlistSource == "neteaseAlbum") "album-$id" else id.toString(), title.orEmpty())

internal fun isNeteaseCollectionHeaderForRoute(
    header: NeteaseCollectionHeader?,
    playlistId: Long,
    playlistSource: String
): Boolean {
    return header?.id == playlistId &&
        header.isAlbum == (playlistSource == "neteaseAlbum")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NeteasePlaylistDetailScreen(
    playlist: PlaylistSummary,
    onBack: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    val vm: NeteaseCollectionDetailViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = context.applicationContext as Application
                NeteaseCollectionDetailViewModel(app)
            }
        }
    )

    val ui by vm.uiState.collectAsState()
    val pageOwner = remember(playlist.id) { Any() }
    DisposableEffect(vm, pageOwner) {
        vm.startPlaylist(playlist, offlineMode = offlineMode, owner = pageOwner)
        onDispose { vm.stop(pageOwner) }
    }
    LaunchedEffect(vm, pageOwner, offlineMode) { vm.updateOfflineMode(pageOwner, offlineMode) }

    // 保存最新的header数据, 用于在Screen销毁时更新使用记录
    var latestHeader by remember { mutableStateOf<NeteaseCollectionHeader?>(null) }
    LaunchedEffect(ui.header) {
        ui.header?.let { latestHeader = it }
    }

    // 在 Screen 销毁时更新使用记录, 确保返回主页时卡片显示最新信息
    DisposableEffect(Unit) {
        onDispose {
            latestHeader?.let { header ->
                AppContainer.launchBackgroundIo {
                    AppContainer.playlistUsageRepo.updateInfo(
                        id = header.id,
                        name = header.name,
                        picUrl = header.coverUrl,
                        trackCount = header.trackCount,
                        source = "netease"
                    )
                }
            }
        }
    }

    DetailScreen(
        loaded = ui,
        playlistId = playlist.id,
        playlistSource = "netease",
        initialCoverUrl = playlist.picUrl,
        onRetry = {
            if (isNeteaseCollectionHeaderForRoute(vm.uiState.value.header, playlist.id, "netease")) {
                vm.retry(offlineMode = offlineMode, owner = pageOwner)
            }
        },
        onRefresh = {
            if (!offlineMode && isNeteaseCollectionHeaderForRoute(vm.uiState.value.header, playlist.id, "netease")) {
                vm.retry(offlineMode = offlineMode, owner = pageOwner)
            }
        },
        onBack = { vm.stop(pageOwner); onBack() },
        onSongClick = onSongClick,
        offlineMode = offlineMode
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NeteaseAlbumDetailScreen(
    album: AlbumSummary,
    onBack: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    val vm: NeteaseCollectionDetailViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = context.applicationContext as Application
                NeteaseCollectionDetailViewModel(app)
            }
        }
    )

    val ui by vm.uiState.collectAsState()
    val pageOwner = remember(album.id) { Any() }
    DisposableEffect(vm, pageOwner) {
        vm.startAlbum(album, offlineMode = offlineMode, owner = pageOwner)
        onDispose { vm.stop(pageOwner) }
    }
    LaunchedEffect(vm, pageOwner, offlineMode) { vm.updateOfflineMode(pageOwner, offlineMode) }

    // 保存最新的header数据, 用于在Screen销毁时更新使用记录
    var latestHeader by remember { mutableStateOf<NeteaseCollectionHeader?>(null) }
    LaunchedEffect(ui.header) {
        ui.header?.let { latestHeader = it }
    }

    // 在 Screen 销毁时更新使用记录, 确保返回主页时卡片显示最新信息
    DisposableEffect(Unit) {
        onDispose {
            latestHeader?.let { header ->
                AppContainer.launchBackgroundIo {
                    AppContainer.playlistUsageRepo.updateInfo(
                        id = header.id,
                        name = header.name,
                        picUrl = header.coverUrl,
                        trackCount = header.trackCount,
                        source = "neteaseAlbum"
                    )
                }
            }
        }
    }

    DetailScreen(
        loaded = ui,
        playlistId = album.id,
        playlistSource = "neteaseAlbum",
        initialCoverUrl = album.picUrl,
        onRetry = {
            if (isNeteaseCollectionHeaderForRoute(vm.uiState.value.header, album.id, "neteaseAlbum")) {
                vm.retry(offlineMode = offlineMode, owner = pageOwner)
            }
        },
        onRefresh = {
            if (!offlineMode && isNeteaseCollectionHeaderForRoute(vm.uiState.value.header, album.id, "neteaseAlbum")) {
                vm.retry(offlineMode = offlineMode, owner = pageOwner)
            }
        },
        onBack = { vm.stop(pageOwner); onBack() },
        onSongClick = onSongClick,
        offlineMode = offlineMode
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(
    loaded: NeteaseCollectionDetailUiState,
    playlistId: Long,
    playlistSource: String,
    initialCoverUrl: String? = null,
    onRetry: () -> Unit,
    /** 顶栏「强制刷新」入口，为 null 时不显示刷新按钮。 */
    onRefresh: (() -> Unit)? = null,
    onBack: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    // 模组整理过的只拿来显示，收藏时存的是平台给的那一份
    val ui = loaded.copy(tracks = rememberModPlaylist(shownNeteaseCollection(playlistId, playlistSource, loaded.header?.name), loaded.tracks))
    val context = LocalContext.current
    val resources = LocalResources.current
    val loadFailure = ui.error
    if (loadFailure != null && (ui.header == null || isNeteaseCollectionHeaderForRoute(ui.header, playlistId, playlistSource))) {
        PlaylistLoadErrorDialog(
            message = loadFailure,
            onRetry = onRetry,
            onBack = onBack
        )
        return
    }

    // 下载进度
    var showDownloadManager by remember { mutableStateOf(false) }
    val downloadTaskSummary by GlobalDownloadManager.downloadTaskSummary.collectAsState()
    val hasDownloadManagerEntry = downloadTaskSummary.hasDownloadManagerEntry

    val currentSong by PlayerManager.currentSongFlow.collectAsState()
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsState()
    val isPlaying by PlayerManager.isPlayingFlow.collectAsState()
    val shuffleEnabled by PlayerManager.shuffleModeFlow.collectAsState()
    val repeatMode by PlayerManager.repeatModeFlow.collectAsState()
    val listState = rememberSaveable(playlistId, saver = LazyListState.Saver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val scope = rememberCoroutineScope()
    val searchUiState = rememberPlaylistSearchUiState()
    var showSearch by searchUiState.visible
    var searchQuery by searchUiState.query
    var headerSearchFocused by remember { mutableStateOf(false) }
    var dockedSearchFocused by remember { mutableStateOf(false) }
    val searchInputState = rememberPlaylistSearchInputState(
        query = searchQuery,
        onQueryChange = { searchQuery = it }
    )
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // 多选与导出到本地歌单
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val allPlaylists by repo.playlists.collectAsState()
    val favoriteSongLookup by rememberLazyFavoriteSongLookup(allPlaylists, context)
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    fun toggleSelect(id: Long) {
        selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
    }
    fun clearSelection() { selectedIds = emptySet() }
    fun selectAll() { selectedIds = ui.tracks.map { it.id }.toSet() }
    fun exitSelection() { selectionMode = false; clearSelection();}

    // 收藏歌单
    val favoriteRepo = remember(context) { FavoritePlaylistRepository.getInstance(context) }
    val favorites by favoriteRepo.favorites.collectAsState()
    val savedFavorite = remember(favorites, playlistId, playlistSource) {
        favoriteRepo.getFavorite(playlistId, playlistSource)
    }
    val isFavorite = savedFavorite != null

    LaunchedEffect(isFavorite, ui.header, loaded.tracks) {
        if (!isFavorite) return@LaunchedEffect
        val header = ui.header ?: return@LaunchedEffect
        favoriteRepo.updateFavoriteMeta(
            id = header.id,
            name = header.name,
            coverUrl = header.coverUrl,
            trackCount = header.trackCount,
            source = playlistSource,
            songs = loaded.tracks
        )
    }

    var showExportSheet by remember { mutableStateOf(false) }
    var showExportAllSheet by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val favoriteAddedText = stringResource(CoreCommonR.string.favorite_added)
    val favoriteRemovedText = stringResource(CoreCommonR.string.favorite_removed)
    fun toggleSongFavorite(song: SongItem, isFavoriteSong: Boolean) {
        scope.launchToggleSongFavorite(
            operation = "toggleNeteaseDetailSongFavorite",
            repository = repo,
            snackbarHostState = snackbarHostState,
            song = song,
            isFavoriteSong = isFavoriteSong,
            successMessage = if (isFavoriteSong) favoriteRemovedText else favoriteAddedText
        )
    }
    val routeHeader = ui.header?.takeIf { header ->
        isNeteaseCollectionHeaderForRoute(
            header = header,
            playlistId = playlistId,
            playlistSource = playlistSource
        )
    }
    val subject = with(routeHeader) {
        neteaseCollectionSubject(playlistId, playlistSource == "neteaseAlbum", this?.name.orEmpty(), this?.coverUrl ?: initialCoverUrl, this?.trackCount)
    }
    val displayCoverUrl = resolvePlaylistDetailCoverUrl(
        headerCoverUrl = routeHeader?.coverUrl,
        fallbackCoverUrl = initialCoverUrl
    )
    val chrome = rememberPlaylistDetailChrome(
        coverUrl = displayCoverUrl,
        offlineMode = offlineMode,
        showSearch = showSearch,
        selectionMode = selectionMode,
        listState = listState,
        searchVisibilityLabel = "netease-playlist-search-visibility",
        searchInputFocused = { headerSearchFocused || dockedSearchFocused },
        searchQuery = { searchQuery },
        searchFocusRequester = searchFocusRequester,
        keyboardController = keyboardController
    )

    val detailVisibilityState = rememberMainTabDetailVisibilityState(playlistId)
    AnimatedVisibility(
        visibleState = detailVisibilityState,
        enter = fadeIn() + slideInVertically { it / 6 },
        exit = fadeOut() + slideOutVertically { it / 6 }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color.Transparent
            ) {
                val miniPlayerHeight = LocalMiniPlayerHeight.current
                Column {
                    // 顶部栏: 普通模式 / 多选模式
                    if (!selectionMode) {
                        TopAppBar(
                            modifier = Modifier.scrollToTopOnTitleBarTap {
                                listState.scrollToTopForReselect()
                            },
                            title = {
                                Text(
                                    text = ui.header?.name ?: stringResource(CoreCommonR.string.playlist_title),
                                    // 标题已在头部大字展示, 顶栏只在头部滚走后淡入, 避免同屏出现两遍
                                    modifier = Modifier.graphicsLayer {
                                        alpha = if (chrome.twoPane) 0f else chrome.visualProgress
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                HapticIconButton(onClick = onBack) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(CoreCommonR.string.cd_back)
                                    )
                                }
                            },
                            actions = {
                                HapticIconButton(onClick = {
                                    showSearch = !showSearch
                                    if (!showSearch) {
                                        searchQuery = ""
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                    }
                                }) { Icon(Icons.Filled.Search, contentDescription = stringResource(CoreCommonR.string.cd_search_songs)) }

                                // 收藏按钮
                                HapticIconButton(onClick = {
                                    val item = savedFavorite ?: routeHeader?.let {
                                        FavoritePlaylist(
                                            id = playlistId,
                                            name = it.name,
                                            coverUrl = it.coverUrl,
                                            trackCount = it.trackCount,
                                            source = playlistSource,
                                            songs = loaded.tracks
                                        )
                                    } ?: return@HapticIconButton
                                    scope.launch {
                                        val result = AppContainer.neteasePlaylistFavoriteSync.setFavorite(
                                            playlist = item, favorite = !isFavorite, offlineMode = offlineMode
                                        )
                                        result.errorMessage?.let { snackbarHostState.showNeriSnackbar(resources.getString(it)) }
                                    }
                                }) {
                                    Icon(
                                        imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                        contentDescription = if (isFavorite) stringResource(CoreCommonR.string.action_unfavorite) else stringResource(CoreCommonR.string.action_favorite_playlist),
                                        tint = chrome.topBarContentColor
                                    )
                                }

                                if (onRefresh != null) {
                                    HapticIconButton(
                                        enabled = !offlineMode && !ui.loading,
                                        onClick = onRefresh
                                    ) {
                                        Icon(
                                            Icons.Filled.Refresh,
                                            contentDescription = stringResource(CoreCommonR.string.recommend_refresh),
                                            tint = chrome.topBarContentColor
                                        )
                                    }
                                }
                                if (hasDownloadManagerEntry) {
                                    HapticIconButton(onClick = { showDownloadManager = true }) {
                                        Icon(
                                            Icons.Outlined.Download,
                                            contentDescription = stringResource(CoreCommonR.string.cd_download_manager),
                                            tint = chrome.topBarContentColor
                                        )
                                    }
                                }
                                ModSubjectActions(subject)
                            },
                            windowInsets = WindowInsets.statusBars,
                            colors = playlistDetailTopBarColors(chrome.topBarColor, chrome.topBarContentColor)
                        )
                    } else {
                        val allSelected =
                            selectedIds.size == ui.tracks.size && ui.tracks.isNotEmpty()
                        TopAppBar(
                    title = {
                        Text(
                            pluralStringResource(
                                AppR.plurals.common_selected_count,
                                selectedIds.size,
                                selectedIds.size
                            )
                        )
                    },
                            navigationIcon = {
                                HapticIconButton(onClick = { exitSelection() }) {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(CoreCommonR.string.cd_exit_select))
                                }
                            },
                            actions = {
                                HapticIconButton(
                                    onClick = {
                                        if (selectedIds.isNotEmpty()) {
                                            val selectedSongs =
                                                ui.tracks.filter { it.id in selectedIds }
                                            showDownloadManager = startMissingSongDownloads(context, selectedSongs)
                                            exitSelection()
                                        }
                                    },
                                    enabled = selectedIds.isNotEmpty()
                                ) {
                                    Icon(
                                        Icons.Outlined.Download,
                                        contentDescription = stringResource(CoreCommonR.string.cd_download_selected)
                                    )
                                }
                                PlaylistSelectionActions(
                                    allSelected = allSelected,
                                    onToggleSelectAll = {
                                        if (allSelected) clearSelection() else selectAll()
                                    },
                                    canExport = selectedIds.isNotEmpty(), onExport = { showExportSheet = true },
                                    selectedSongs = { ui.tracks.filter { it.id in selectedIds } }
                                )
                            },
                            windowInsets = WindowInsets.statusBars,
                            colors = playlistDetailTopBarColors(chrome.selectionTopBarColor, chrome.selectionTopBarContentColor)
                        )
                    }

                    PlaylistModernDockedSearchSlot(
                        revealProgress = chrome.dockedSearchProgress,
                        coverUrl = displayCoverUrl,
                        offlineMode = offlineMode,
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        placeholder = stringResource(CoreCommonR.string.playlist_search_hint),
                        inputState = searchInputState,
                        onFocusChanged = { dockedSearchFocused = it },
                        focusRequester = if (chrome.searchFieldFocusInHeader) {
                            null
                        } else {
                            searchFocusRequester
                        },
                        dockedProgress = chrome.searchDockedVisualProgress
                    )
                    val searchContext = rememberPlaylistSearchContext()
                    val displayedTracks = rememberPlaylistSearchResults(
                        query = searchQuery,
                        items = ui.tracks,
                        tokens = { song -> song.playlistSearchValues(searchContext) },
                        buildIndex = shouldBuildPlaylistSearchIndex(showSearch, searchQuery)
                    )
                    val trackCount = ui.header?.trackCount ?: ui.tracks.size
                    val heroTitle = ui.header?.name ?: stringResource(CoreCommonR.string.playlist_title)
                    val trackCountText = pluralStringResource(
                        CoreCommonR.plurals.playlist_meta_song_count,
                        trackCount,
                        trackCount
                    )
                    val playCountText = formatPlayCount(context, ui.header?.playCount ?: 0)
                    val playCountDescription = stringResource(
                        CoreCommonR.string.playlist_meta_play_count,
                        playCountText
                    )
                    val isAlbum = ui.header?.isAlbum == true
                    val heroSubtitle = if (isAlbum) {
                        stringResource(CoreCommonR.string.collection_track_count_format, trackCount)
                    } else {
                        stringResource(
                            CoreCommonR.string.playlist_play_count_format,
                            playCountText,
                            trackCount
                        )
                    }
                    val heroMeta = remember(isAlbum, trackCountText, playCountText, playCountDescription) {
                        buildList {
                            if (!isAlbum) {
                                add(
                                    PlaylistHeroMeta(
                                        text = playCountText,
                                        icon = Icons.Rounded.Headphones,
                                        contentDescription = playCountDescription
                                    )
                                )
                            }
                            add(PlaylistHeroMeta(text = trackCountText, icon = Icons.Rounded.MusicNote))
                        }
                    }
                    fun playCollection(shuffle: Boolean) {
                        val startIndex = resolvePlaylistPlaybackStartIndex(
                            songCount = ui.tracks.size,
                            shuffleEnabled = shuffle,
                            randomIndex = if (ui.tracks.isEmpty()) 0 else Random.nextInt(ui.tracks.size)
                        )
                        if (startIndex < 0) return
                        PlayerManager.setShuffle(shuffle)
                        onSongClick(ui.tracks, startIndex)
                    }
                    val currentIndex = rememberPlayingSongIndex(displayedTracks, currentSong)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                    ) {
                        PlaylistModernVisualColorsProvider(
                            coverUrl = displayCoverUrl,
                            offlineMode = offlineMode
                        ) {
                            val heroBlock: @Composable () -> Unit = {
                                PlaylistModernHeroHeader(
                                        displayName = heroTitle,
                                        coverUrl = displayCoverUrl,
                                        subtitle = heroSubtitle,
                                        offlineMode = offlineMode,
                                        height = chrome.heroHeight,
                                        metaItems = heroMeta,
                                        actionsRevealProgress = chrome.searchVisibilityEased,
                                        coverContentDescription = heroTitle,
                                        actions = if (chrome.headerSearchVisible) {
                                            {
                                                Box(
                                                    modifier = Modifier.graphicsLayer {
                                                        alpha = chrome.headerSearchAlpha
                                                    }
                                                ) {
                                                    PlaylistModernHeroSearchField(
                                                        query = searchQuery,
                                                        onQueryChange = { searchQuery = it },
                                                        placeholder = stringResource(CoreCommonR.string.playlist_search_hint),
                                                        inputState = searchInputState,
                                                        onFocusChanged = { headerSearchFocused = it },
                                                        focusRequester = if (chrome.searchFieldFocusInHeader) {
                                                            searchFocusRequester
                                                        } else {
                                                            null
                                                        }
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        }
                                    )
                            }
                            val actionsBlock: @Composable () -> Unit = {
                                PlaylistModernActionSheet(
                                    coverUrl = displayCoverUrl,
                                    offlineMode = offlineMode, subject = subject,
                                    hasCustomBackground = chrome.hasCustomBackground
                                ) {
                                        PlaylistModernPlaybackActions(
                                            songCount = ui.tracks.size,
                                            shuffleEnabled = shuffleEnabled,
                                            repeatMode = repeatMode,
                                            onPlayInOrder = { playCollection(shuffle = false) },
                                            onShufflePlay = { playCollection(shuffle = true) },
                                            onToggleShuffle = {
                                                PlayerManager.setShuffle(!shuffleEnabled)
                                            },
                                            onCycleRepeatMode = {
                                                PlayerManager.cycleRepeatMode()
                                            },
                                            onExportToLocalPlaylist = {
                                                showExportAllSheet = true
                                            },
                                            onEnterSelection = {
                                                selectedIds = emptySet()
                                                selectionMode = true
                                            }
                                        )
                                }
                            }
                            PlaylistTwoPaneBody(
                                twoPane = chrome.twoPane,
                                modifier = Modifier.fillMaxSize(),
                                pane = {
                                    heroBlock()
                                    actionsBlock()
                                }
                            ) {
                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    bottom = 24.dp + miniPlayerHeight
                                ),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                // 两栏时头部和操作区搬进侧栏, 这里留空位保住索引, 定位和恢复滚动仍按固定偏移计算
                                if (chrome.twoPane) PlaylistTwoPaneListTopGap() else heroBlock()
                            }

                            item(
                                key = PLAYLIST_ACTIONS_KEY,
                                contentType = "playlist_actions"
                            ) {
                                if (!chrome.twoPane) actionsBlock()
                            }

                            val loadError = ui.error
                            // 状态块
                            when {
                                ui.loading && ui.tracks.isEmpty() -> {
                                    item {
                                        PlaylistModernListItemSurface(
                                            coverUrl = displayCoverUrl,
                                            offlineMode = offlineMode
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(20.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                CircularProgressIndicator()
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Text(stringResource(CoreCommonR.string.playlist_loading_content))
                                            }
                                        }
                                    }
                                }

                                loadError != null && ui.tracks.isEmpty() -> {
                                    item {
                                        PlaylistModernListItemSurface(
                                            coverUrl = displayCoverUrl,
                                            offlineMode = offlineMode
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(20.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Text(
                                                    text = playlistLoadErrorText(loadError).asString(),
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                RetryChip(onRetry)
                                            }
                                        }
                                    }
                                }

                                else -> {
                                    itemsIndexed(
                                        displayedTracks,
                                        key = { _, it -> it.stableKey() }) { index, item ->
                                        PlaylistModernListItemSurface(
                                            coverUrl = displayCoverUrl,
                                            offlineMode = offlineMode
                                        ) {
                                            SongRow(
                                                downloadPresenceVersion = downloadPresenceVersion,
                                                index = index + 1,
                                                song = item,
                                                isCurrentSong = currentSong?.sameIdentityAs(item) == true,
                                                animatePlayingIndicator = isPlaying,
                                                isFavorite = { favoriteSongLookup.contains(item) },
                                                onFavoriteToggle = ::toggleSongFavorite,
                                                showCover = ui.header?.isAlbum == false,
                                                selectionMode = selectionMode,
                                                selected = selectedIds.contains(item.id),
                                                onToggleSelect = { toggleSelect(item.id) },
                                                onLongPress = {
                                                    if (!selectionMode) {
                                                        selectionMode = true
                                                        selectedIds = setOf(item.id)
                                                    } else {
                                                        toggleSelect(item.id)
                                                    }
                                                },
                                                onClick = {
                                                    NPLogger.d(
                                                        "NERI-UI",
                                                        "tap song index=$index id=${item.id}"
                                                    )
                                                    val full = ui.tracks
                                                    val itemKey = item.stableKey()
                                                    val pos = full.indexOfFirst { it.stableKey() == itemKey }
                                                    if (pos >= 0) onSongClick(full, pos)
                                                },
                                                onPlayNext = { PlayerManager.addToQueueNext(item) },
                                                onAddToQueueEnd = { PlayerManager.addToQueueEnd(item) },
                                                snackbarHostState = snackbarHostState,
                                                offlineMode = offlineMode
                                            )
                                        }
                                    }
                                }
                            }
                        }
                            }
                        }

                        if (currentIndex >= 0) {
                            HapticFloatingActionButton(
                                onClick = {
                                    scope.launch {
                                        listState.animateScrollToItem(
                                            resolvePlaylistSongItemIndex(currentIndex)
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(
                                        bottom = 16.dp + miniPlayerHeight,
                                        end = 16.dp
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                    contentDescription = stringResource(CoreCommonR.string.cd_locate_playing)
                                )
                            }
                        }
                    }
                }

                // 导出面板 //
                if (showExportSheet) {
                    PlaylistExportSheet(
                        title = stringResource(CoreCommonR.string.playlist_export_to_local),
                        playlists = allPlaylists.filterNot {
                            LocalFilesPlaylist.isSystemPlaylist(it, context)
                        },
                        selectedCount = selectedIds.size,
                        onDismissRequest = { showExportSheet = false },
                        onCreateAndExport = { name ->
                            val songs = ui.tracks
                                .filter { selectedIds.contains(it.id) }
                            scope.launchExportToNewLocalPlaylist(
                                operation = "createPlaylistFromNetease",
                                context = context,
                                snackbarHostState = snackbarHostState,
                                repository = repo,
                                name = name,
                                songs = songs
                            )
                        },
                        onExportToPlaylist = { playlist ->
                            val songs = ui.tracks
                                .filter { selectedIds.contains(it.id) }
                            scope.launchExportToLocalPlaylist(
                                operation = "exportSongsFromNetease",
                                context = context,
                                snackbarHostState = snackbarHostState,
                                repository = repo,
                                target = playlist,
                                songs = songs
                            )
                        }
                    )
                }
                if (showExportAllSheet) {
                    PlaylistExportSheet(
                        title = stringResource(CoreCommonR.string.playlist_export_to_local),
                        playlists = allPlaylists.filterNot {
                            LocalFilesPlaylist.isSystemPlaylist(it, context)
                        },
                        selectedCount = ui.tracks.size,
                        onDismissRequest = { showExportAllSheet = false },
                        onCreateAndExport = { name ->
                            val songs = ui.tracks
                            scope.launchExportToNewLocalPlaylist(
                                operation = "createPlaylistFromNeteaseAll",
                                context = context,
                                snackbarHostState = snackbarHostState,
                                repository = repo,
                                name = name,
                                songs = songs
                            )
                            showExportAllSheet = false
                        },
                        onExportToPlaylist = { playlist ->
                            val songs = ui.tracks
                            scope.launchExportToLocalPlaylist(
                                operation = "exportAllSongsFromNetease",
                                context = context,
                                snackbarHostState = snackbarHostState,
                                repository = repo,
                                target = playlist,
                                songs = songs
                            )
                            showExportAllSheet = false
                        }
                    )
                }
                // 允许返回键优先退出多选
                BackHandler(enabled = selectionMode) { exitSelection() }

                NeriOverlaySnackbarHost(
                    hostState = snackbarHostState,
                    bottomPadding = LocalMiniPlayerHeight.current
                )
            }
        }
    }

    // 下载管理器
    if (showDownloadManager) {
        val downloadTasks by GlobalDownloadManager.downloadTasks.collectAsState()
        BatchDownloadManagerSheet(
            downloadTasks = downloadTasks,
            onDismiss = { showDownloadManager = false }
        )
    }
}

/* 小组件 */
@Composable
private fun RetryChip(onClick: () -> Unit) {
    ClickableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Text(
            stringResource(CoreCommonR.string.action_retry),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}
