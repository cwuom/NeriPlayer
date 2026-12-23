package moe.ouom.neriplayer.ui.screen.server

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetNavigationEventBridge
import moe.ouom.neriplayer.ui.component.overlay.SheetNavigationEventForwarding
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.nowplaying.hasCachedLocalDownload
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistPlaybackStartIndex
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumExportSheet
import moe.ouom.neriplayer.ui.screen.server.artist.ServerArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.serverArtistDetailKey
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerCategoryOption
import moe.ouom.neriplayer.ui.screen.server.playlist.rememberServerLibraryActions
import moe.ouom.neriplayer.ui.screen.server.playlist.rememberServerSongFavorites
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.hasCategoryOption
import moe.ouom.neriplayer.ui.viewmodel.server.isEmpty
import moe.ouom.neriplayer.ui.viewmodel.server.musicServerListItemKeys
import moe.ouom.neriplayer.ui.viewmodel.server.musicServerListPositionKey

@Composable
fun MusicServerScreen(
    onAlbumClick: (ServerAlbum) -> Unit,
    modifier: Modifier = Modifier,
    onArtistClick: (ServerArtist) -> Unit = {},
    vm: MusicServerViewModel = viewModel(),
    bottomContentPadding: Dp? = null,
    showTitle: Boolean = true,
    onListStateAvailable: (LazyListState) -> Unit = {},
    offlineMode: Boolean = false
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val queue by PlayerManager.currentQueueFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    val displaySnapshot by produceState<Pair<List<SongItem>, List<SongItem>>?>(
        null, state.songs, playlists, queue, currentSong
    ) {
        val source = state.songs
        value = source to withContext(Dispatchers.Default) {
            resolveServerDisplaySongs(source, playlists.flatMap { it.songs }, queue, currentSong)
        }
    }
    // 新专辑加载期间不显示上一张专辑的歌曲
    val displaySongs = displaySnapshot?.takeIf { it.first === state.songs }?.second ?: state.songs
    val songs = displaySongs
    val favoriteKeys = remember(playlists, context) {
        FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty().map { it.stableKey() }.toSet()
    }
    val location = vm.locationKey
    val positionKey = musicServerListPositionKey(location, showTitle)
    var selectionMode by remember(location) { mutableStateOf(false) }
    val enabledProfiles = profiles.filter { it.enabled }
    val itemKeys = remember(state, showTitle, enabledProfiles.isNotEmpty(), songs) {
        musicServerListItemKeys(state, showTitle, enabledProfiles.isNotEmpty(), false, songs.map { it.stableKey() })
    }
    val browserListState = remember(positionKey) {
        val (index, offset) = vm.listPosition(positionKey, itemKeys)
        LazyListState(index, offset)
    }
    val selectionListState = remember(positionKey) { LazyListState() }
    val listState = if (selectionMode) selectionListState else browserListState
    SideEffect { onListStateAvailable(listState) }
    var selectedKeys by remember(location) { mutableStateOf(emptySet<String>()) }
    var exportSongs by remember(location) { mutableStateOf<List<SongItem>?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberStorageSafeScope()
    val libraryActions = rememberServerLibraryActions(snackbar)
    val songFavorites = rememberServerSongFavorites(repository, snackbar)
    val similarSongs = rememberServerSimilarSongs(snackbar)
    val session = rememberServerSession(snackbar)
    val playStation = rememberServerStationPlayer(snackbar)
    val sessionMenu: @Composable () -> Unit = { state.profileId?.let { ServerSessionMenu(it, session) } }
    val selectedSongs = songs.filter { it.stableKey() in selectedKeys }
    var showDownloadManager by remember { mutableStateOf(false) }
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val downloadedKeys = remember(songs, downloadPresenceVersion) {
        songs.filter { it.isLocalSong() || hasCachedLocalDownload(it) }.map { it.stableKey() }.toSet()
    }
    fun downloadSongs(targets: List<SongItem>) {
        val pending = targets.filterNot { it.isLocalSong() || hasCachedLocalDownload(it) }
        if (pending.size == 1) GlobalDownloadManager.startDownload(context, pending.single())
        else if (pending.isNotEmpty()) GlobalDownloadManager.startBatchDownload(context, pending)
        showDownloadManager = true
    }
    LaunchedEffect(songs) { selectedKeys = selectedKeys.intersect(songs.map { it.stableKey() }.toSet()) }
    DisposableEffect(positionKey, browserListState) {
        onDispose {
            val index = browserListState.firstVisibleItemIndex
            val itemKey = browserListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
            vm.saveListPosition(positionKey, index, browserListState.firstVisibleItemScrollOffset, itemKey)
        }
    }
    fun exitSelection() { selectionMode = false; selectedKeys = emptySet() }
    fun enterSelection(song: SongItem? = null) {
        if (selectionMode) return
        val visibleSong = browserListState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            (item.key as? String)?.startsWith("song:") == true
        }
        val anchorKey = visibleSong?.key as? String ?: song?.let { "song:${it.stableKey()}" }
        val selectionItemKeys = musicServerListItemKeys(state, showTitle, enabledProfiles.isNotEmpty(), true,
            songs.map { it.stableKey() })
        val index = selectionItemKeys.indexOf(anchorKey).coerceAtLeast(0)
        // 可见项包含顶部留白中的上一行，保留它的实际偏移以免整行重新出现
        val offset = visibleSong?.offset?.let { (-it).coerceAtLeast(0) } ?: 0
        selectionListState.requestScrollToItem(index, offset)
        keyboard?.hide()
        selectionMode = true
    }
    fun select(song: SongItem) {
        val key = song.stableKey()
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
        enterSelection(song)
    }
    BackHandler(selectionMode || state.query.isNotBlank()) {
        if (selectionMode) exitSelection() else vm.back()
    }
    val bottomPadding = bottomContentPadding ?: LocalMiniPlayerHeight.current
    val horizontalPadding = NeriDesign.tokens.pageHorizontalPadding
    fun selectAll() {
        selectedKeys = if (selectedSongs.size == songs.size) emptySet() else songs.map { it.stableKey() }.toSet()
    }
    fun playSongs(shuffled: Boolean) {
        val index = resolvePlaylistPlaybackStartIndex(
            songs.size, shuffled, if (songs.isEmpty()) 0 else Random.nextInt(songs.size)
        )
        if (index >= 0) {
            PlayerManager.setShuffle(shuffled)
            PlayerManager.playPlaylist(songs, index)
        }
    }
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (selectionMode) {
                Surface(
                    modifier = Modifier.padding(horizontal = horizontalPadding).padding(top = 12.dp),
                    shape = NeriDesign.tokens.groupShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        ServerSongActions(
                            songs, selectedSongs.size, true, songs.isNotEmpty() && selectedSongs.size == songs.size,
                            state.hasMore,
                            onPlay = { PlayerManager.playPlaylist(selectedSongs, 0) },
                            onAddToPlaylist = { exportSongs = selectedSongs.toList() },
                            onDownload = { downloadSongs(selectedSongs) },
                            onSelection = ::exitSelection, onSelectAll = ::selectAll
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(), state = listState,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(
                    start = horizontalPadding, end = horizontalPadding, top = 12.dp,
                    bottom = bottomPadding + NeriDesign.tokens.sectionSpacing
                )
            ) {
                if (showTitle && !selectionMode) item(key = "browser-header") {
                    ServerBrowserHeader(
                        title = stringResource(CoreCommonR.string.server_my_music),
                        refreshing = state.loading || state.accountsLoading,
                        canRefresh = state.profileId != null, onRefresh = vm::refresh,
                        onDownloads = { showDownloadManager = true },
                        onBack = null, menu = sessionMenu
                    )
                }
                if (!selectionMode) item(key = "profiles") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { ServerProfileSelector(enabledProfiles, state.profileId, vm::select) }
                        if (!showTitle) ServerBrowserActions(
                            refreshing = state.loading || state.accountsLoading,
                            canRefresh = state.profileId != null,
                            onRefresh = vm::refresh,
                            onDownloads = { showDownloadManager = true }, menu = sessionMenu
                        )
                    }
                }
                if (state.accountsLoading) item(key = "accounts-loading") {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                }
                else if (state.accountsError != null) item(key = "accounts-error") {
                    ServerBrowseMessage(stringResource(requireNotNull(state.accountsError)), error = true, onRetry = vm::reloadAccounts)
                }
                else if (enabledProfiles.isEmpty()) item(key = "no-servers") {
                    ServerBrowseMessage(stringResource(CoreCommonR.string.server_empty))
                }
                else {
                    if (!selectionMode) item(key = "categories") {
                        ServerLibraryTabs(state.category) { category ->
                            exitSelection(); vm.setCategory(category); keyboard?.hide()
                        }
                    }
                    if (!selectionMode) item(key = "search") {
                        ServerSearchField(
                            query = state.inputQuery,
                            hint = stringResource(serverLibrarySearchHint(state.category)),
                            onQueryChange = vm::editQuery,
                            onSearch = { vm.search(state.inputQuery); keyboard?.hide() },
                            onClear = { vm.search(""); keyboard?.hide() }
                        )
                    }
                    if (state.loading) item(key = "loading") {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                    state.error?.let { message -> item(key = "error") {
                        ServerBrowseMessage(stringResource(message), error = true, onRetry = vm::retry)
                    } }
                    if (!selectionMode && state.query.isNotBlank()) item(key = "search-title") {
                        Text(stringResource(CoreCommonR.string.server_search_results, state.query),
                            Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    if (!selectionMode && state.hasCategoryOption) item(key = "category-option") {
                        ServerCategoryOption(state, libraryActions, vm::setCategory)
                    }
                    when (state.category) {
                        ServerLibraryCategory.SONGS, ServerLibraryCategory.FAVORITES -> {
                            if (!selectionMode) item(key = "song-actions") {
                                ServerSongActions(
                                    songs, selectedSongs.size, false, false, state.hasMore,
                                    onPlay = { playSongs(false) }, onShufflePlay = { playSongs(true) },
                                    onAddToPlaylist = { exportSongs = songs.toList() },
                                    onDownload = { downloadSongs(songs) },
                                    onSelection = { enterSelection() }, onSelectAll = ::selectAll
                                )
                            }
                            itemsIndexed(songs, key = { _, song -> "song:${song.stableKey()}" }) { index, song ->
                                val key = song.stableKey()
                                MusicServerSongRow(
                                    song, index + 1, currentSong?.sameIdentityAs(song) == true, playing,
                                    key in favoriteKeys, key in songFavorites.busyKeys, selectionMode, key in selectedKeys,
                                    downloaded = key in downloadedKeys,
                                    onClick = { PlayerManager.playPlaylist(songs, index) }, onSelect = { select(song) },
                                    onFavorite = { songFavorites.toggle(song) }, onAddToPlaylist = { exportSongs = listOf(song) },
                                    onPlayNext = { PlayerManager.addToQueueNext(song) }, onAddToQueue = { PlayerManager.addToQueueEnd(song) },
                                    onDownload = { downloadSongs(listOf(song)) }, onPlaySimilar = { similarSongs.play(song) },
                                    onShare = { session.share(song) },
                                    offlineMode = offlineMode,
                                    downloadPresenceVersion = downloadPresenceVersion
                                )
                            }
                        }
                        ServerLibraryCategory.RADIO -> itemsIndexed(songs, key = { _, song -> "station:${song.stableKey()}" }) { index, station ->
                            ServerStationRow(station, currentSong?.sameIdentityAs(station) == true, playing, offlineMode) {
                                playStation(songs, index)
                            }
                        }
                        ServerLibraryCategory.ALBUMS, ServerLibraryCategory.PLAYLISTS, ServerLibraryCategory.GENRES,
                        ServerLibraryCategory.FAVORITE_ALBUMS -> items(state.albums, key = { "album:${it.id}" }) { album ->
                            ServerAlbumRow(album, offlineMode = offlineMode) { onAlbumClick(album) }
                        }
                        ServerLibraryCategory.ARTISTS, ServerLibraryCategory.FAVORITE_ARTISTS -> items(state.artists, key = { "artist:${it.id}" }) { artist ->
                            ServerArtistRow(artist, offlineMode = offlineMode) { onArtistClick(artist) }
                        }
                    }
                    if (!state.loading && state.error == null && state.isEmpty(songs.size)) item(key = "empty") {
                        ServerBrowseMessage(stringResource(serverEmptyMessage(state)))
                    }
                }
            }
        }
        NeriOverlaySnackbarHost(hostState = snackbar, bottomPadding = bottomPadding)
    }
    if (showDownloadManager) {
        val tasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
        BatchDownloadManagerSheet(downloadTasks = tasks, onDismiss = { showDownloadManager = false })
    }
    exportSongs?.takeIf { it.isNotEmpty() }?.let { snapshot ->
        ServerAlbumExportSheet(snapshot, playlists, repository, snackbar, scope, libraryActions) { exportSongs = null }
    }
}

@Composable
fun MusicServerEntry() {
    val entry = rememberMusicServerEntryState()
    val stateHolder = rememberSaveableStateHolder()
    MiuixSettingsTextButton(onClick = { entry.opened = true }) { Text(stringResource(CoreCommonR.string.server_my_music)) }
    if (entry.opened) {
        val backBridge = remember { SheetNavigationEventBridge() }
        DisposableEffect(backBridge) { onDispose(backBridge::dispose) }
        CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides backBridge) {
            Dialog(onDismissRequest = entry::close,
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                SheetNavigationEventForwarding(backBridge)
                MusicServerDialogSystemBars()
                BackHandler(onBack = entry::back)
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val selectedAlbum = entry.album
                    val selectedArtist = entry.artist
                    if (selectedAlbum != null) {
                        BackHandler(onBack = entry::back)
                        CompositionLocalProvider(LocalMiniPlayerHeight provides 0.dp) {
                            Box(Modifier.navigationBarsPadding()) {
                                ServerAlbumDetailScreen(selectedAlbum, onBack = entry::back,
                                    onSongClick = { songs, index -> PlayerManager.playPlaylist(songs, index) })
                            }
                        }
                    } else if (selectedArtist != null) {
                        BackHandler(onBack = entry::back)
                        CompositionLocalProvider(LocalMiniPlayerHeight provides 0.dp) {
                            Box(Modifier.navigationBarsPadding()) {
                                stateHolder.SaveableStateProvider(serverArtistDetailKey(selectedArtist)) {
                                    ServerArtistDetailScreen(selectedArtist, onBack = entry::back, onAlbumClick = { entry.album = it },
                                        onArtistClick = entry::openSimilar)
                                }
                            }
                        }
                    } else Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            HapticIconButton(onClick = entry::close) {
                                Icon(Icons.Outlined.Close, stringResource(CoreCommonR.string.server_close))
                            }
                        }
                        MusicServerScreen(onAlbumClick = { entry.album = it },
                            onArtistClick = { entry.artist = it },
                            modifier = Modifier.weight(1f), bottomContentPadding = 0.dp)
                    }
                }
            }
        }
    }
}
