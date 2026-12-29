package moe.ouom.neriplayer.ui.screen.history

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
 * File: moe.ouom.neriplayer.ui.screen.history/RecentScreen
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionRemoval
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayHost
import moe.ouom.neriplayer.ui.component.playlist.selection.aboveSelectionTray
import moe.ouom.neriplayer.ui.playback.isSameCopyAs
import moe.ouom.neriplayer.ui.playback.playingCopyOf
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.animation.PlayingBarSpec
import moe.ouom.neriplayer.ui.animation.rememberPlayingBarsState
import moe.ouom.neriplayer.data.identity.stableKey
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FavoriteBorder
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.component.download.SongDownloadSubtitle
import moe.ouom.neriplayer.ui.component.download.rememberSongDownloaded
import moe.ouom.neriplayer.ui.component.song.playingRowAccentColor
import moe.ouom.neriplayer.ui.component.song.playingRowHighlight
import moe.ouom.neriplayer.ui.component.song.playingRowTitleColor
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.ui.screen.playlist.retainExistingSongSelectionKeys
import moe.ouom.neriplayer.ui.screen.playlist.shouldRequestPlaylistSearchFocus
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSearchContentMaxWidth
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreCenteredMaxWidth
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.screen.mod.place.ModMoreButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentScreen(
    onBack: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean = false
) {
    val repo = AppContainer.playHistoryRepo
    val history by repo.historyFlow.collectAsStateWithLifecycle()

    val recentSongs = rememberRecentSongs(history)
    val hasHistory = history.isNotEmpty()

    val context = LocalContext.current
    val mini = LocalMiniPlayerHeight.current
    val scope = rememberStorageSafeScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val localPlaylistRepo = remember(context) {
        LocalPlaylistRepository.getInstance(context)
    }
    val allLocalPlaylists by localPlaylistRepo.playlists.collectAsStateWithLifecycle(
        initialValue = emptyList()
    )
    val favoriteSongs = remember(allLocalPlaylists, context) {
        FavoritesPlaylist.firstOrNull(allLocalPlaylists, context)?.songs.orEmpty()
    }
    val favoriteSongLookup = rememberRecentFavoriteLookup(favoriteSongs)
    val favoriteAddedText = stringResource(CoreCommonR.string.favorite_added)
    val favoriteRemovedText = stringResource(CoreCommonR.string.favorite_removed)
    fun toggleSongFavorite(song: SongItem, isFavoriteSong: Boolean) {
        val message = if (isFavoriteSong) favoriteRemovedText else favoriteAddedText
        scope.launchLocalPlaylistMutation(
            operation = "toggleRecentSongFavorite",
            onResult = { result ->
                if (result.isSuccess) {
                    scope.launch {
                        snackbarHostState.showNeriSnackbar(message)
                    }
                }
            }
        ) {
            if (isFavoriteSong) {
                localPlaylistRepo.removeFromFavorites(song)
            } else {
                localPlaylistRepo.addToFavorites(song)
            }
        }
    }

    // 搜索
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    MiniPlayerRevealOnPageChange { hasHistory to query }
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val autoShowKeyboard by AppContainer.settingsRepo.autoShowKeyboardFlow.collectAsStateWithLifecycle(
        initialValue = false
    )

    val displayed = rememberRecentSearchResults(recentSongs, query, context, showSearch)
    val displayedSongs = displayed.songs
    val listState = rememberLazyListState()

    // 多选
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(recentSongs) { selectedKeys = retainExistingSongSelectionKeys(recentSongs.songs, selectedKeys) }
    fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
    }
    fun toggleSelect(key: String) {
        val updated = recentSelectionAfterToggle(selectionMode, selectedKeys, key)
        if (updated == null) exitSelection() else selectedKeys = updated
    }

    LaunchedEffect(showSearch, selectionMode, autoShowKeyboard, hasHistory) {
        // 没有历史记录时不组合搜索框，弹出键盘也没有输入目标
        if (!hasHistory || !shouldRequestPlaylistSearchFocus(showSearch, selectionMode, autoShowKeyboard)) {
            return@LaunchedEffect
        }
        // 等搜索框随展开动画进入组合后再请求焦点
        delay(120.milliseconds)
        searchFocusRequester.requestFocus()
        keyboardController?.show()
    }

    // 当前播放态
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playingRow = remember(recentSongs, currentSong) { currentSong?.let(recentSongs.songs::playingCopyOf) }
    val isPlaying by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()

    // 清空确认
    var showClearConfirm by remember { mutableStateOf(false) }

    val stillInHistory = remember(history) { { songs: List<SongItem> -> songs.stillInHistory(history) } }
    RecentSelectionTray(
        selectionMode, { displayedSongs.filter { it.stableKey() in selectedKeys } }, ::exitSelection,
        onDelete = { repo.removeSongs(it.stillInHistory(repo.historyFlow.value)) }, stillThere = stillInHistory
    ) {
        Scaffold(
            contentWindowInsets = NavigationHostPageContentWindowInsets,
            containerColor = Color.Transparent,
            snackbarHost = {
                NeriSnackbarHost(hostState = snackbarHostState, bottomPadding = mini)
            },
            topBar = {
                if (!selectionMode) {
                    RecentBrowseTopBar(
                        displayedSongs = displayedSongs,
                        hasHistory = hasHistory,
                        onBack = onBack,
                        onToggleSearch = {
                            if (showSearch) {
                                showSearch = false
                                query = ""
                            } else {
                                showSearch = true
                            }
                        },
                        onSongClick = onSongClick,
                        onRequestClear = { showClearConfirm = true },
                        modifier = Modifier.scrollToTopOnTitleBarTap { listState.scrollToTopForReselect() }
                    )
                } else {
                    RecentSelectionTopBar(
                        displayedSongs = displayedSongs,
                        selectedKeys = selectedKeys,
                        onExitSelection = { exitSelection() },
                        onSelectedKeysChange = { selectedKeys = it },
                        onPlaySelected = { songs ->
                            onSongClick(songs, 0)
                            exitSelection()
                        }
                    )
                }
            }
        ) { padding ->
            if (history.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) { Text(stringResource(CoreCommonR.string.recent_no_history)) }
                return@Scaffold
            }

            Column(
                Modifier
                    .padding(padding)
                    .exploreCenteredMaxWidth(ExploreSearchContentMaxWidth)
            ) {
                AnimatedVisibility(showSearch && !selectionMode) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .focusRequester(searchFocusRequester),
                        placeholder = { Text(stringResource(CoreCommonR.string.search_recent)) },
                        singleLine = true
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 16.dp + mini).aboveSelectionTray(listState)
                ) {
                    itemsIndexed(
                        items = displayed.rows,
                        key = { _, row -> row.itemKey },
                        contentType = { _, _ -> "recent_song" }
                    ) { index, row ->
                        val song = row.song
                        val songKey = row.selectionKey
                        val isFavoriteSong = favoriteSongLookup?.contains(song) == true
                        val isCurrentSong = playingRow?.isSameCopyAs(song) == true
                        RecentRowRich(
                            index = index + 1,
                            song = song,
                            downloadPresenceVersion = downloadPresenceVersion,
                            selectionMode = selectionMode,
                            selected = songKey in selectedKeys,
                            isCurrentSong = isCurrentSong,
                            isPlaying = isCurrentSong && isPlaying,
                            onToggleSelect = { toggleSelect(songKey) },
                            onLongPress = {
                                if (!selectionMode) {
                                    selectionMode = true
                                    selectedKeys = setOf(songKey)
                                } else {
                                    toggleSelect(songKey)
                                }
                            },
                            onClick = {
                                context.performHapticFeedback()
                                if (selectionMode) {
                                    toggleSelect(songKey)
                                } else {
                                    onSongClick(displayedSongs, index)
                                }
                            },
                            moreMenu = {
                                var showMenu by remember { mutableStateOf(false) }
                                Box {
                                    IconButton(onClick = { showMenu = true }) {
                                        Icon(
                                            Icons.Filled.MoreVert,
                                            contentDescription = stringResource(CoreCommonR.string.cd_more)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(CoreCommonR.string.local_playlist_play_next))
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                PlayerManager.addToQueueNext(song)
                                                showMenu = false
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(stringResource(CoreCommonR.string.playlist_add_to_end))
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                PlayerManager.addToQueueEnd(song)
                                                showMenu = false
                                            }
                                        )
                                        DropdownMenuItem(
                                            enabled = favoriteSongLookup != null,
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (isFavoriteSong) CoreCommonR.string.favorite_remove
                                                        else CoreCommonR.string.favorite_add
                                                    )
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = if (isFavoriteSong) {
                                                        Icons.Filled.Favorite
                                                    } else {
                                                        Icons.Outlined.FavoriteBorder
                                                    },
                                                    contentDescription = null
                                                )
                                            },
                                            onClick = {
                                                toggleSongFavorite(song, isFavoriteSong)
                                                showMenu = false
                                            }
                                        )
                                        ModMenuItems(song) { showMenu = false }
                                    }
                                }
                            },
                            offlineMode = offlineMode
                        )
                    }
                }
            }
        }
    }

    // 清空确认弹窗
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(CoreCommonR.string.recent_clear)) },
            text = { DialogMessage(stringResource(CoreCommonR.string.recent_clear_confirm)) },
            confirmButton = {
                HapticTextButton(onClick = {
                    repo.clear()
                    showClearConfirm = false
                }) { Text(stringResource(CoreCommonR.string.action_clear)) }
            },
            dismissButton = {
                HapticTextButton(onClick = { showClearConfirm = false }) { Text(stringResource(CoreCommonR.string.action_cancel)) }
            }
        )
    }

    // 多选优先返回退出
    BackHandler(enabled = selectionMode) { exitSelection() }
}

/** 选中的播放记录还能从托盘上删除，先问一句再交给 [onDelete]。等回答时 [stillThere] 变了，已经不在的先去掉 */
@Composable
internal fun RecentSelectionTray(
    selecting: Boolean,
    songs: () -> List<SongItem>,
    onDone: () -> Unit,
    onDelete: (List<SongItem>) -> Unit,
    stillThere: (List<SongItem>) -> List<SongItem> = { it },
    content: @Composable BoxScope.() -> Unit
) {
    var deleting by remember { mutableStateOf<List<SongItem>>(emptyList()) }
    // 同一首歌可能马上又播放一遍，拿掉的不能跟着回来
    LaunchedEffect(stillThere) { deleting = stillThere(deleting) }
    SelectionTrayHost(
        selecting, songs, onDone, SelectionTools(removal = SelectionRemoval { deleting = stillThere(songs()) }), Modifier.fillMaxSize(),
        content = content
    )
    deleting.takeIf { it.isNotEmpty() }?.let { chosen ->
        val message = if (chosen.size <= 1) {
            stringResource(CoreCommonR.string.download_delete_confirm, chosen.firstOrNull()?.displayName().orEmpty())
        } else {
            pluralStringResource(AppR.plurals.download_delete_selected_confirm, chosen.size, chosen.size)
        }
        AlertDialog(
            onDismissRequest = { deleting = emptyList() },
            title = { Text(stringResource(AppR.string.dialog_confirm_delete)) },
            text = { DialogMessage(message) },
            confirmButton = {
                HapticTextButton(onClick = { onDelete(chosen); onDone(); deleting = emptyList() }) {
                    Text(stringResource(CoreCommonR.string.action_delete))
                }
            },
            dismissButton = {
                HapticTextButton(onClick = { deleting = emptyList() }) { Text(stringResource(CoreCommonR.string.action_cancel)) }
            }
        )
    }
}

// 同一视频的多条历史可能共用选中键，待删项要按仓库实际删除的身份逐条保留
private fun List<SongItem>.stillInHistory(history: List<PlayedEntry>): List<SongItem> {
    if (isEmpty()) return this
    val existing = history.mapTo(HashSet()) { SongIdentity(it.id, it.album, it.localFilePath ?: it.mediaUri) }
    return filter { SongIdentity(it.id, it.album, it.localFilePath ?: it.mediaUri) in existing }
}

/** Returns null when toggling clears the last selected song and selection mode should end. */
internal fun recentSelectionAfterToggle(
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    key: String
): Set<String>? {
    val updated = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    return updated.takeUnless { selectionMode && it.isEmpty() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecentBrowseTopBar(
    displayedSongs: List<SongItem>,
    hasHistory: Boolean,
    onBack: () -> Unit,
    onToggleSearch: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    onRequestClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    TopAppBar(
        title = { Text(stringResource(CoreCommonR.string.recent_title)) },
        modifier = modifier,
        navigationIcon = {
            HapticIconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(CoreCommonR.string.cd_back)
                )
            }
        },
        actions = {
            HapticIconButton(onClick = onToggleSearch) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = stringResource(CoreCommonR.string.cd_search)
                )
            }

            // 全部播放
            HapticIconButton(
                onClick = {
                    if (displayedSongs.isNotEmpty()) onSongClick(displayedSongs, playAllStartIndex(displayedSongs, shuffled = false))
                },
                enabled = displayedSongs.isNotEmpty()
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(CoreCommonR.string.cd_play_all)
                )
            }

            // 随机播放
            HapticIconButton(
                onClick = {
                    if (displayedSongs.isNotEmpty()) {
                        val idx = playAllStartIndex(displayedSongs, shuffled = true)
                        onSongClick(displayedSongs, idx)
                    }
                },
                enabled = displayedSongs.isNotEmpty()
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.PlaylistPlay,
                    contentDescription = stringResource(CoreCommonR.string.cd_shuffle)
                )
            }

            // 清空
            HapticIconButton(
                onClick = { if (hasHistory) onRequestClear() },
                enabled = hasHistory
            ) {
                Icon(
                    Icons.Filled.ClearAll,
                    contentDescription = stringResource(CoreCommonR.string.cd_clear)
                )
            }
        },
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = MaterialTheme.colorScheme.surface
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecentSelectionTopBar(
    displayedSongs: List<SongItem>,
    selectedKeys: Set<String>,
    onExitSelection: () -> Unit,
    onSelectedKeysChange: (Set<String>) -> Unit,
    onPlaySelected: (List<SongItem>) -> Unit
) {
    val allSelected =
        selectedKeys.size == displayedSongs.size && displayedSongs.isNotEmpty()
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
            HapticIconButton(onClick = onExitSelection) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(CoreCommonR.string.cd_exit_select)
                )
            }
        },
        actions = {
            // 全选/取消全选
            HapticTextButton(onClick = {
                onSelectedKeysChange(
                    if (allSelected) {
                        emptySet()
                    } else {
                        displayedSongs.map { it.stableKey() }.toSet()
                    }
                )
            }) {
                Text(
                    if (allSelected) {
                        stringResource(CoreCommonR.string.action_deselect_all)
                    } else {
                        stringResource(CoreCommonR.string.action_select_all)
                    }
                )
            }

            Spacer(Modifier.width(8.dp))

            // 播放所选
            HapticTextButton(
                enabled = selectedKeys.isNotEmpty(),
                onClick = {
                    val list =
                        displayedSongs.filter { it.stableKey() in selectedKeys }
                    if (list.isNotEmpty()) onPlaySelected(list)
                }
            ) { Text(stringResource(CoreCommonR.string.player_play_selected)) }
            ModMoreButton { ModSubject.Songs(displayedSongs.filter { it.stableKey() in selectedKeys }) }
        },
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = MaterialTheme.colorScheme.surface
        )
    )
}

@Composable
internal fun RecentRowRich(
    index: Int,
    song: SongItem,
    downloadPresenceVersion: Int,
    selectionMode: Boolean,
    selected: Boolean,
    isCurrentSong: Boolean,
    isPlaying: Boolean,
    onToggleSelect: () -> Unit,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
    moreMenu: @Composable () -> Unit,
    offlineMode: Boolean
) {
    val coverUrl = rememberSongDisplayCoverUrl(song)
    val primaryTitle = remember(song) { recentSongPrimaryTitle(song) }
    val secondaryText = remember(song) { recentSongSecondaryText(song, primaryTitle) }
    val rowScale by animateFloatAsState(
        targetValue = if (isCurrentSong) 1.01f else 1f,
        animationSpec = spring(stiffness = 500f),
        label = "recent-row-scale"
    )
    val rowShape = neriRoundedShape(18.dp)
    // 正在播放的行已经有底色，再盖一层选中色会发脏，有复选框就够了
    val rowContainerColor = if (selected && !isCurrentSong) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .graphicsLayer { scaleX = rowScale; scaleY = rowScale }
            .fillMaxWidth()
            .clip(rowShape)
            .playingRowHighlight(isCurrentSong, LocalNeriTargetColorScheme.current.primary)
            .background(rowContainerColor)
            .combinedClickable(
                onClick = recentRowClickAction(selectionMode, onToggleSelect, onClick),
                onLongClick = onLongPress
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 序号 / 播放指示
        RecentRowLeading(
            index = index,
            selectionMode = selectionMode,
            selected = selected,
            isCurrentSong = isCurrentSong,
            isPlaying = isPlaying,
            onToggleSelect = onToggleSelect
        )

        // 封面
        RecentRowCover(coverUrl = coverUrl, offlineMode = offlineMode)

        Spacer(Modifier.width(12.dp))

        RecentRowText(
            song = song,
            primaryTitle = primaryTitle,
            secondaryText = secondaryText,
            downloadPresenceVersion = downloadPresenceVersion,
            isCurrentSong = isCurrentSong,
            modifier = Modifier.weight(1f)
        )

        // 右侧更多
        moreMenu()
    }
}

internal fun recentSongPrimaryTitle(song: SongItem): String {
    val localFileName = song.localFileName?.takeIf { song.isLocalSong() && it.isNotBlank() }
    return localFileName ?: song.displayName()
}

internal fun recentSongSecondaryText(song: SongItem, primaryTitle: String): String = listOfNotNull(
    recentLocalTagTitle(song, primaryTitle),
    song.displayArtist().takeIf { it.isNotBlank() },
    formatDuration(song.durationMs)
).joinToString(" · ")

private fun recentLocalTagTitle(song: SongItem, primaryTitle: String): String? {
    if (!song.isLocalSong()) return null
    return song.displayName().takeIf { it.isNotBlank() && it != primaryTitle }
}

private fun recentRowClickAction(
    selectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onClick: () -> Unit
): () -> Unit = if (selectionMode) onToggleSelect else onClick

@Composable
private fun RecentRowLeading(
    index: Int,
    selectionMode: Boolean,
    selected: Boolean,
    isCurrentSong: Boolean,
    isPlaying: Boolean,
    onToggleSelect: () -> Unit
) {
    Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() }
            )
        } else if (isCurrentSong) {
            PlayingIndicator(
                color = playingRowAccentColor(LocalNeriTargetColorScheme.current.primary),
                animate = isPlaying
            )
        } else {
            Text(
                text = index.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RecentRowCover(coverUrl: String?, offlineMode: Boolean) {
    if (!coverUrl.isNullOrBlank()) {
        AsyncImage(
            model = offlineCachedImageRequest(
                context = LocalContext.current,
                data = coverUrl,
                sizePx = 192,
                allowHardware = false,
                offlineMode = offlineMode
            ),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(neriRoundedShape(10.dp))
        )
    } else {
        Spacer(Modifier.size(52.dp))
    }
}

@Composable
private fun RecentRowText(
    song: SongItem,
    primaryTitle: String,
    secondaryText: String,
    downloadPresenceVersion: Int,
    isCurrentSong: Boolean,
    modifier: Modifier
) {
    Column(modifier) {
        val downloaded = rememberSongDownloaded(song, downloadPresenceVersion)
        Text(
            primaryTitle,
            color = recentSongTitleColor(isCurrentSong),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium
        )
        SongDownloadSubtitle(
            text = secondaryText,
            downloaded = downloaded,
            contentDescription = stringResource(CoreCommonR.string.cd_downloaded)
        )
    }
}

@Composable
private fun recentSongTitleColor(current: Boolean): Color =
    if (current) playingRowTitleColor(LocalNeriTargetColorScheme.current.primary, MaterialTheme.colorScheme.onSurface)
    else Color.Unspecified

private val RecentPlayingBarSpecs = listOf(
    PlayingBarSpec(from = 6f, to = 18f, durationMillis = 520),
    PlayingBarSpec(from = 10f, to = 22f, durationMillis = 680),
    PlayingBarSpec(from = 8f, to = 16f, durationMillis = 600, delayMillis = 90)
)
private const val RecentPlayingFlatHeight = 8f
private val RecentPlayingBarWidth = 3.dp
private val RecentPlayingBarGap = 3.dp
private val RecentPlayingMaxBarHeight = 22.dp

/** 播放中指示 */
@Composable
private fun PlayingIndicator(color: Color, animate: Boolean) {
    val bars = rememberPlayingBarsState(RecentPlayingBarSpecs, RecentPlayingFlatHeight, animate)
    val barShape = neriRoundedShape(1.dp)
    // 固定为最高条的高度并在绘制阶段居中, 外层 Box 居中对齐, 条的位置与按帧改高度的 Row 一致
    Spacer(
        Modifier
            .width(24.dp)
            .height(RecentPlayingMaxBarHeight)
            // 独立图层: 每帧只重录这三根条, 不连带整行列表文字一起重录
            .graphicsLayer()
            .drawBehind {
                val barWidthPx = RecentPlayingBarWidth.roundToPx().toFloat()
                val stepPx = barWidthPx + RecentPlayingBarGap.roundToPx()
                for (index in 0 until bars.size) {
                    val barHeightPx = bars[index].dp.roundToPx().toFloat()
                    val barSize = Size(barWidthPx, barHeightPx)
                    val radius = barShape.topStart.toPx(barSize, this).coerceAtMost(barSize.minDimension / 2f)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(index * stepPx, ((size.height - barHeightPx) / 2f).roundToInt().toFloat()),
                        size = barSize,
                        cornerRadius = CornerRadius(radius)
                    )
                }
            }
    )
}
