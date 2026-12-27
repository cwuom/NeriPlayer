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
 * File: moe.ouom.neriplayer.ui.screen.playlist/YouTubeMusicPlaylistDetailScreen
 * Updated: 2026/3/23
 */

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.PlaylistLoadErrorDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticFloatingActionButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.list.rememberModPlaylist
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectActions
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.playlist.completion.rememberWithSavedInfo
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistToolActions
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToNewLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchToggleSongFavorite
import moe.ouom.neriplayer.ui.screen.playlist.detail.playlistDetailTopBarColors
import moe.ouom.neriplayer.ui.screen.playlist.detail.rememberPlaylistDetailChrome
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.favoriteId
import moe.ouom.neriplayer.util.search.playlistSearchValues
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun YouTubeMusicPlaylistDetailScreen(
    playlist: YouTubeMusicPlaylist,
    onBack: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val viewModel: YouTubeMusicPlaylistDetailViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                YouTubeMusicPlaylistDetailViewModel(context.applicationContext as Application)
            }
        }
    )
    val ui by viewModel.uiState.collectAsState()
    val hasRequestedPlaylistState = ui.playlist?.browseId == playlist.browseId
    val visibleTracks = rememberWithSavedInfo(
        rememberModPlaylist(
            ShownPlaylist("youtube", playlist.browseId, playlist.title), if (hasRequestedPlaylistState) ui.tracks else emptyList()
        )
    )
    val favoriteSnapshot = ui.favoriteSnapshot.takeIf { hasRequestedPlaylistState }
    val requestedAllTracksLoaded = hasRequestedPlaylistState && ui.allTracksLoaded
    val requestedError = ui.error.takeIf { hasRequestedPlaylistState }
    val contentPreferences by YouTubeContentSettings.preferences.collectAsState()
    val catalogKey = contentPreferences.catalogKey(YouTubeContentSettings.systemLocale())
    val pageOwner = remember(playlist.browseId, catalogKey) { Any() }
    val retryPlaylist: () -> Unit = {
        if (viewModel.uiState.value.playlist?.browseId == playlist.browseId) {
            viewModel.retry(offlineMode = offlineMode, owner = pageOwner)
        }
    }
    val requestedTracksUnavailable = hasRequestedPlaylistState && ui.tracksUnavailable
    val isRequestedPlaylistLoading = shouldShowYouTubeMusicPlaylistDetailLoading(
        requestedBrowseId = playlist.browseId,
        loadedBrowseId = ui.playlist?.browseId,
        loading = ui.loading
    )
    val currentSong by PlayerManager.currentSongFlow.collectAsState()
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsState()
    val isPlaying by PlayerManager.isPlayingFlow.collectAsState()
    val shuffleEnabled by PlayerManager.shuffleModeFlow.collectAsState()
    val repeatMode by PlayerManager.repeatModeFlow.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val miniPlayerHeight = LocalMiniPlayerHeight.current
    val listState = rememberLazyListState()
    val scope = rememberStorageSafeScope()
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
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(favoriteSnapshot) { favoriteSnapshot?.let { selectedKeys = retainExistingSongSelectionKeys(it.songs, selectedKeys) } }
    fun toggleSelect(key: String) {
        selectedKeys = if (selectedKeys.contains(key)) selectedKeys - key else selectedKeys + key
    }
    fun clearSelection() { selectedKeys = emptySet() }
    fun selectAll() {
        if (requestedAllTracksLoaded) selectedKeys = visibleTracks.map { it.stableKey() }.toSet()
    }
    fun exitSelection() { selectionMode = false; clearSelection() }
    fun showWaitForFullLoadMessage() {
        scope.launch {
            snackbarHostState.showNeriSnackbar(
                composeResources.getString(CoreCommonR.string.youtube_music_playlist_wait_full_load)
            )
        }
    }

    var showDownloadManager by remember { mutableStateOf(false) }
    val downloadTaskSummary by GlobalDownloadManager.downloadTaskSummary.collectAsState()
    val hasDownloadManagerEntry = downloadTaskSummary.hasDownloadManagerEntry

    var showExportSheet by remember { mutableStateOf(false) }
    var showExportAllSheet by remember { mutableStateOf(false) }
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val allPlaylists by repo.playlists.collectAsState()
    val favoriteSongLookup = rememberFavoriteSongLookup(allPlaylists, context)
    val favoriteRepo = remember(context) { FavoritePlaylistRepository.getInstance(context) }
    val favorites by favoriteRepo.favorites.collectAsState()
    val favoriteAddedText = stringResource(CoreCommonR.string.favorite_added)
    val favoriteRemovedText = stringResource(CoreCommonR.string.favorite_removed)
    fun toggleSongFavorite(song: SongItem, isFavoriteSong: Boolean) {
        scope.launchToggleSongFavorite(
            operation = "toggleYouTubeMusicDetailSongFavorite",
            repository = repo,
            snackbarHostState = snackbarHostState,
            song = song,
            isFavoriteSong = isFavoriteSong,
            successMessage = if (isFavoriteSong) favoriteRemovedText else favoriteAddedText
        )
    }

    DisposableEffect(viewModel, pageOwner) {
        viewModel.start(playlist, offlineMode = offlineMode, owner = pageOwner)
        onDispose { viewModel.stop(pageOwner) }
    }
    LaunchedEffect(viewModel, pageOwner, offlineMode) { viewModel.updateOfflineMode(pageOwner, offlineMode) }

    if (requestedError != null) {
        PlaylistLoadErrorDialog(
            message = requestedError,
            onRetry = retryPlaylist,
            onBack = { viewModel.stop(pageOwner); onBack() }
        )
        return
    }

    var latestPlaylist by remember { mutableStateOf<YouTubeMusicPlaylist?>(playlist) }
    LaunchedEffect(ui.playlist) {
        ui.playlist?.let { latestPlaylist = it }
    }
    DisposableEffect(Unit) {
        onDispose {
            latestPlaylist?.let { updated ->
                AppContainer.launchBackgroundIo {
                    AppContainer.playlistUsageRepo.updateInfo(
                        id = stableYouTubeMusicId(updated.playlistId.ifBlank { updated.browseId }),
                        name = updated.title,
                        picUrl = updated.coverUrl,
                        trackCount = updated.trackCount,
                        source = "youtubeMusic",
                        browseId = updated.browseId,
                        playlistId = updated.playlistId
                    )
                }
            }
        }
    }

    val resolvedPlaylist = ui.playlist?.takeIf { hasRequestedPlaylistState } ?: playlist
    val chrome = rememberPlaylistDetailChrome(
        coverUrl = resolvedPlaylist.coverUrl,
        offlineMode = offlineMode,
        showSearch = showSearch,
        selectionMode = selectionMode,
        listState = listState,
        searchVisibilityLabel = "youtube-music-playlist-search-visibility",
        searchInputFocused = { headerSearchFocused || dockedSearchFocused },
        searchQuery = { searchQuery },
        searchFocusRequester = searchFocusRequester,
        keyboardController = keyboardController
    )
    val playlistFavoriteId = remember(resolvedPlaylist.playlistId, resolvedPlaylist.browseId) {
        resolvedPlaylist.favoriteId()
    }
    val isFavorite = remember(favorites, playlistFavoriteId) {
        favoriteRepo.isFavorite(playlistFavoriteId, "youtubeMusic")
    }
    val resolvedTrackCount = resolvedPlaylist.trackCount.takeIf { it > 0 } ?: visibleTracks.size
    val searchContext = rememberPlaylistSearchContext()
    val displayedTracks = rememberPlaylistSearchResults(
        query = searchQuery,
        items = visibleTracks,
        tokens = { song -> song.playlistSearchValues(searchContext) },
        buildIndex = shouldBuildPlaylistSearchIndex(showSearch, searchQuery)
    )
    val currentIndex = rememberPlayingSongIndex(displayedTracks, currentSong)
    val heroSubtitle = listOfNotNull(
        resolvedPlaylist.creatorName.takeIf { it.isNotBlank() },
        resolvedPlaylist.subtitle.takeIf { it.isNotBlank() },
        stringResource(
            CoreCommonR.string.library_favorite_source_format,
            resolvedTrackCount,
            "YouTube Music"
        )
    ).distinct().joinToString(" · ")
    fun playYouTubeMusicPlaylist(shuffle: Boolean) {
        val startIndex = resolvePlaylistPlaybackStartIndex(
            songCount = visibleTracks.size,
            shuffleEnabled = shuffle,
            randomIndex = if (visibleTracks.isEmpty()) 0 else Random.nextInt(visibleTracks.size)
        )
        if (startIndex < 0) return
        PlayerManager.setShuffle(shuffle)
        onSongClick(visibleTracks, startIndex)
    }

    LaunchedEffect(isFavorite, resolvedPlaylist, favoriteSnapshot) {
        if (!isFavorite || favoriteSnapshot == null) return@LaunchedEffect
        favoriteRepo.updateFavoriteMeta(
            id = playlistFavoriteId,
            name = resolvedPlaylist.title,
            coverUrl = resolvedPlaylist.coverUrl,
            trackCount = favoriteSnapshot.trackCount,
            source = "youtubeMusic",
            browseId = resolvedPlaylist.browseId,
            playlistId = resolvedPlaylist.playlistId,
            subtitle = resolvedPlaylist.subtitle,
            songs = favoriteSnapshot.songs
        )
    }

    Scaffold(
        contentWindowInsets = NavigationHostPageContentWindowInsets,
        containerColor = Color.Transparent,
        snackbarHost = {
            NeriSnackbarHost(
                hostState = snackbarHostState,
                bottomPadding = miniPlayerHeight
            )
        },
        topBar = {
            if (!selectionMode) {
                TopAppBar(
                    modifier = Modifier.scrollToTopOnTitleBarTap {
                        listState.scrollToTopForReselect()
                    },
                    title = {
                        Text(
                            text = resolvedPlaylist.title,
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
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(CoreCommonR.string.action_back)
                            )
                        }
                    },
                    actions = {
                        HapticIconButton(
                            onClick = {
                                showSearch = !showSearch
                                if (!showSearch) {
                                    searchQuery = ""
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = stringResource(CoreCommonR.string.cd_search_songs)
                            )
                        }
                        HapticIconButton(onClick = retryPlaylist) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(CoreCommonR.string.action_refresh))
                        }
                        HapticIconButton(
                            onClick = {
                                scope.launch {
                                    if (isFavorite) {
                                        favoriteRepo.removeFavorite(playlistFavoriteId, "youtubeMusic")
                                    } else {
                                        if (favoriteSnapshot == null) {
                                            showWaitForFullLoadMessage()
                                            return@launch
                                        }
                                        favoriteRepo.addFavorite(
                                            id = playlistFavoriteId,
                                            name = resolvedPlaylist.title,
                                            coverUrl = resolvedPlaylist.coverUrl,
                                            trackCount = favoriteSnapshot.trackCount,
                                            source = "youtubeMusic",
                                            browseId = resolvedPlaylist.browseId,
                                            playlistId = resolvedPlaylist.playlistId,
                                            subtitle = resolvedPlaylist.subtitle,
                                            songs = favoriteSnapshot.songs
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isFavorite) {
                                    Icons.Filled.Favorite
                                } else {
                                    Icons.Outlined.FavoriteBorder
                                },
                                contentDescription = if (isFavorite) {
                                    stringResource(CoreCommonR.string.action_unfavorite)
                                } else {
                                    stringResource(CoreCommonR.string.action_favorite_playlist)
                                },
                                tint = chrome.topBarContentColor
                            )
                        }
                        PlaylistToolActions(visibleTracks, chrome.topBarContentColor, hasDownloadManagerEntry) { showDownloadManager = true }
                        ModSubjectActions(resolvedPlaylist.modSubject())
                    },
                    windowInsets = WindowInsets.statusBars,
                    colors = playlistDetailTopBarColors(chrome.topBarColor, chrome.topBarContentColor)
                )
            } else {
                val allSelected = requestedAllTracksLoaded &&
                    selectedKeys.size == visibleTracks.size && visibleTracks.isNotEmpty()
                TopAppBar(
                    title = {
                        Text(
                            pluralStringResource(
                                AppR.plurals.common_selected_count,
                                selectedKeys.size,
                                selectedKeys.size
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
                                if (selectedKeys.isNotEmpty()) {
                                    val selectedSongs = visibleTracks.filter { it.stableKey() in selectedKeys }
                                    showDownloadManager = true
                                    GlobalDownloadManager.startBatchDownload(context, selectedSongs)
                                    exitSelection()
                                }
                            },
                            enabled = selectedKeys.isNotEmpty()
                        ) {
                            Icon(
                                Icons.Outlined.Download,
                                contentDescription = stringResource(CoreCommonR.string.cd_download_selected)
                            )
                        }
                        PlaylistSelectionActions(
                            allSelected = allSelected,
                            onToggleSelectAll = {
                                if (allSelected) {
                                    clearSelection()
                                } else if (requestedAllTracksLoaded) {
                                    selectAll()
                                } else {
                                    showWaitForFullLoadMessage()
                                }
                            },
                            canExport = selectedKeys.isNotEmpty(), onExport = { showExportSheet = true },
                            selectedSongs = { visibleTracks.filter { it.stableKey() in selectedKeys } }
                        )
                    },
                    windowInsets = WindowInsets.statusBars,
                    colors = playlistDetailTopBarColors(chrome.selectionTopBarColor, chrome.selectionTopBarContentColor)
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            PlaylistModernDockedSearchSlot(
                revealProgress = chrome.dockedSearchProgress,
                coverUrl = resolvedPlaylist.coverUrl,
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

            Box(modifier = Modifier.fillMaxSize()) {
                PlaylistModernVisualColorsProvider(
                    coverUrl = resolvedPlaylist.coverUrl,
                    offlineMode = offlineMode
                ) {
                    val heroBlock: @Composable () -> Unit = {
                        PlaylistModernHeroHeader(
                                displayName = resolvedPlaylist.title,
                                coverUrl = resolvedPlaylist.coverUrl,
                                subtitle = heroSubtitle,
                                offlineMode = offlineMode,
                                height = chrome.heroHeight,
                                actionsRevealProgress = chrome.searchVisibilityEased,
                                coverContentDescription = resolvedPlaylist.title,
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
                            coverUrl = resolvedPlaylist.coverUrl,
                            offlineMode = offlineMode, subject = resolvedPlaylist.modSubject(),
                            hasCustomBackground = chrome.hasCustomBackground
                        ) {
                                PlaylistModernPlaybackActions(
                                    songCount = visibleTracks.size,
                                    shuffleEnabled = shuffleEnabled,
                                    repeatMode = repeatMode,
                                    onPlayInOrder = { playYouTubeMusicPlaylist(shuffle = false) },
                                    onShufflePlay = { playYouTubeMusicPlaylist(shuffle = true) },
                                    onToggleShuffle = {
                                        PlayerManager.setShuffle(!shuffleEnabled)
                                    },
                                    onCycleRepeatMode = {
                                        PlayerManager.cycleRepeatMode()
                                    },
                                    onExportToLocalPlaylist = {
                                        if (requestedAllTracksLoaded) {
                                            showExportAllSheet = true
                                        } else {
                                            showWaitForFullLoadMessage()
                                        }
                                    },
                                    onEnterSelection = {
                                        selectedKeys = emptySet()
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
                        contentPadding = PaddingValues(bottom = miniPlayerHeight + 24.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item(key = PLAYLIST_HEADER_KEY) {
                                // 两栏时头部和操作区搬进侧栏, 这里留空位保住索引, 定位和恢复滚动仍按固定偏移计算
                                if (chrome.twoPane) PlaylistTwoPaneListTopGap() else heroBlock()
                            }

                    item(
                        key = PLAYLIST_ACTIONS_KEY,
                        contentType = "playlist_actions"
                    ) {
                                if (!chrome.twoPane) actionsBlock()
                            }

                    if (!requestedAllTracksLoaded && visibleTracks.isNotEmpty()) {
                        item(key = "youtube_music_partial_loaded") {
                            PlaylistModernListItemSurface(
                                coverUrl = resolvedPlaylist.coverUrl,
                                offlineMode = offlineMode
                            ) {
                                PartialPlaylistBlock(onRetry = retryPlaylist)
                            }
                        }
                    }

                    when {
                        isRequestedPlaylistLoading && visibleTracks.isEmpty() -> {
                            item {
                                PlaylistModernListItemSurface(
                                    coverUrl = resolvedPlaylist.coverUrl,
                                    offlineMode = offlineMode
                                ) {
                                    LoadingBlock()
                                }
                            }
                        }

                        requestedTracksUnavailable && visibleTracks.isEmpty() -> {
                            item {
                                PlaylistModernListItemSurface(
                                    coverUrl = resolvedPlaylist.coverUrl,
                                    offlineMode = offlineMode
                                ) {
                                    ErrorBlock(
                                        message = stringResource(
                                            CoreCommonR.string.youtube_music_playlist_tracks_unavailable
                                        ),
                                        onRetry = retryPlaylist
                                    )
                                }
                            }
                        }

                        displayedTracks.isEmpty() -> {
                            item {
                                PlaylistModernListItemSurface(
                                    coverUrl = resolvedPlaylist.coverUrl,
                                    offlineMode = offlineMode
                                ) {
                                    EmptyBlock(
                                        text = stringResource(when {
                                            searchQuery.isNotBlank() -> CoreCommonR.string.search_no_match
                                            hasRequestedPlaylistState && ui.filteredEmpty -> AppR.string.youtube_tracks_filtered
                                            else -> AppR.string.youtube_tracks_empty
                                        })
                                    )
                                }
                            }
                        }

                        else -> {
                            itemsIndexed(
                                items = displayedTracks,
                                key = { _, song -> song.stableKey() }
                            ) { index, song ->
                                val isCurrent = currentSong?.sameIdentityAs(song) == true
                                val isFavoriteSong = favoriteSongLookup.contains(song)
                                PlaylistModernListItemSurface(
                                    coverUrl = resolvedPlaylist.coverUrl,
                                    offlineMode = offlineMode
                                ) {
                                    YouTubeMusicSongRow(
                                        downloadPresenceVersion = downloadPresenceVersion,
                                        index = index + 1,
                                        song = song,
                                        isCurrentSong = isCurrent,
                                        animatePlayingIndicator = isCurrent && isPlaying,
                                        isFavorite = isFavoriteSong,
                                        onFavoriteToggle = ::toggleSongFavorite,
                                        snackbarHostState = snackbarHostState,
                                        selectionMode = selectionMode,
                                        selected = song.stableKey() in selectedKeys,
                                        onToggleSelect = { toggleSelect(song.stableKey()) },
                                        onLongPress = {
                                            if (!selectionMode) {
                                                selectionMode = true
                                                toggleSelect(song.stableKey())
                                            }
                                        },
                                        onClick = {
                                            if (selectionMode) {
                                                toggleSelect(song.stableKey())
                                            } else {
                                                val targetIndex = visibleTracks.indexOfFirst {
                                                    it.sameIdentityAs(song)
                                                }
                                                if (targetIndex >= 0) {
                                                    onSongClick(visibleTracks, targetIndex)
                                                }
                                            }
                                        },
                                        onPlayNext = { PlayerManager.addToQueueNext(song) },
                                        onAddToQueueEnd = { PlayerManager.addToQueueEnd(song) },
                                        onDownload = {
                                            GlobalDownloadManager.startDownload(context, song)
                                            scope.launch {
                                                snackbarHostState.showNeriSnackbar(
                                                    composeResources.getString(CoreCommonR.string.download_starting, song.displayName())
                                                )
                                            }
                                        },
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
                                    resolvePlaylistSongItemIndex(
                                        songIndex = currentIndex,
                                        fixedItemCount = if (!requestedAllTracksLoaded && visibleTracks.isNotEmpty()) {
                                            3
                                        } else {
                                            2
                                        }
                                    )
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
        
        if (showExportSheet) {
            val exportSongs by rememberPlaylistExportSongs(visibleTracks, selectedKeys) { showExportSheet = false }
            PlaylistExportSheet(
                title = stringResource(CoreCommonR.string.playlist_export_to_local),
                playlists = allPlaylists.filterNot {
                    LocalFilesPlaylist.isSystemPlaylist(it, context)
                },
                selectedCount = exportSongs.size,
                onDismissRequest = { showExportSheet = false },
                onCreateAndExport = { name ->
                    val songs = exportSongs.ifEmpty { return@PlaylistExportSheet }
                    scope.launchExportToNewLocalPlaylist(
                        operation = "createPlaylistFromYouTubeMusic",
                        context = context,
                        snackbarHostState = snackbarHostState,
                        repository = repo,
                        name = name,
                        songs = songs
                    )
                },
                onExportToPlaylist = { playlist ->
                    val songs = exportSongs.ifEmpty { return@PlaylistExportSheet }
                    scope.launchExportToLocalPlaylist(
                        operation = "exportSongsFromYouTubeMusic",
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
            val exportSongs by rememberPlaylistExportSongs(visibleTracks) { showExportAllSheet = false }
            PlaylistExportSheet(
                title = stringResource(CoreCommonR.string.playlist_export_to_local),
                playlists = allPlaylists.filterNot {
                    LocalFilesPlaylist.isSystemPlaylist(it, context)
                },
                selectedCount = visibleTracks.size,
                onDismissRequest = { showExportAllSheet = false },
                onCreateAndExport = { name ->
                    val songs = exportSongs.ifEmpty { return@PlaylistExportSheet }
                    scope.launchExportToNewLocalPlaylist(
                        operation = "createPlaylistFromYouTubeMusicAll",
                        context = context,
                        snackbarHostState = snackbarHostState,
                        repository = repo,
                        name = name,
                        songs = songs
                    )
                    showExportAllSheet = false
                },
                onExportToPlaylist = { playlist ->
                    val songs = exportSongs.ifEmpty { return@PlaylistExportSheet }
                    scope.launchExportToLocalPlaylist(
                        operation = "exportAllSongsFromYouTubeMusic",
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
        
        BackHandler(enabled = selectionMode) { exitSelection() }
        
        if (showDownloadManager) {
            val downloadTasks by GlobalDownloadManager.downloadTasks.collectAsState()
            BatchDownloadManagerSheet(
                downloadTasks = downloadTasks,
                onDismiss = { showDownloadManager = false }
            )
        }
    }
}

@Composable
private fun PartialPlaylistBlock(onRetry: () -> Unit) {
    Card(
        shape = neriRoundedShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.youtube_music_playlist_partial_loaded),
                color = playlistModernListSecondaryContentColor()
            )
            HapticTextButton(onClick = onRetry) {
                Text(stringResource(CoreCommonR.string.action_refresh))
            }
        }
    }
}

@Composable
private fun LoadingBlock() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator()
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = stringResource(CoreCommonR.string.playlist_loading_content))
    }
}

@Composable
private fun ErrorBlock(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(CoreCommonR.string.playlist_load_failed_format, message),
            color = MaterialTheme.colorScheme.error
        )
        HapticTextButton(onClick = onRetry) {
            Text(text = stringResource(CoreCommonR.string.action_retry))
        }
    }
}

internal fun shouldShowYouTubeMusicPlaylistDetailLoading(
    requestedBrowseId: String,
    loadedBrowseId: String?,
    loading: Boolean
): Boolean = loading || loadedBrowseId != requestedBrowseId

@Composable
private fun EmptyBlock(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = playlistModernListSecondaryContentColor()
        )
    }
}
