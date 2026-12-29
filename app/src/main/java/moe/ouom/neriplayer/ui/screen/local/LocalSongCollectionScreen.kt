package moe.ouom.neriplayer.ui.screen.local

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.random.Random
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.rememberSongDownloaded
import moe.ouom.neriplayer.ui.component.local.LocalSongDetailsDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionRemoval
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SongsToAdd
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.ui.playback.rememberFirstIndexIn
import moe.ouom.neriplayer.ui.playback.rememberPlayingSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernPlaybackActions
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailFrame
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailHeader
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailSearch
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchResultsOrNull
import moe.ouom.neriplayer.ui.screen.playlist.reorder.LocalPlaylistDragHandle
import moe.ouom.neriplayer.ui.screen.playlist.reorder.localPlaylistReorderable
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistPlaybackStartIndex
import moe.ouom.neriplayer.ui.screen.playlist.selectedInPageOrder
import moe.ouom.neriplayer.ui.screen.playlist.shouldBuildPlaylistSearchIndex
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumExportSheet
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.search.playlistSearchValues

/** 详情页要往外跳转时用的回调，由媒体库宿主接到它自己的导航栈上 */
internal class LocalSongCollectionNavigation(
    val onBack: () -> Unit,
    val onOpenArtist: (String) -> Unit,
    val onOpenFolder: (String) -> Unit,
    /** 面包屑点的是上级目录，要退回去而不是再压一层 */
    val onNavigateUpToFolder: (String) -> Unit,
    val onSongClick: (List<SongItem>, Int) -> Unit
)

/**
 * 专辑详情和文件夹详情共用的页面
 *
 * 外观和交互沿用歌单详情那一套（封面取色的头部、搜索、多选、播放栏），
 * 两种页面的差别只在 [source] 里：标题区写什么、列表里穿插什么、默认怎么排
 */
@Composable
internal fun LocalSongCollectionScreen(
    source: LocalSongCollection,
    destinationsOf: (SongItem) -> LocalSongDestinations,
    navigation: LocalSongCollectionNavigation,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    val autoKeyboard by AppContainer.settingsRepo.autoShowKeyboardFlow.collectAsStateWithLifecycle(false)
    val background by AppContainer.settingsRepo.backgroundImageUriFlow.collectAsStateWithLifecycle(null)
    val presenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val location = source.key
    val snackbar = remember { SnackbarHostState() }
    val ordering = rememberLocalCollectionOrdering(source, playlists, snackbar)
    val collection = ordering.collection
    val songActions = rememberLocalCollectionSongActions(repository, snackbar)
    val allSongs = collection.songs
    var showSearch by rememberSaveable(location) { mutableStateOf(false) }
    val inputState = rememberSaveable(location, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val query = inputState.value.text
    val focusRequester = remember(location) { FocusRequester() }
    var headerFocused by remember(location) { mutableStateOf(false) }
    var dockedFocused by remember(location) { mutableStateOf(false) }
    // 从下一级返回时搜索可能还开着，用户再次点进搜索框之前不弹键盘
    var searchRestored by remember(location) { mutableStateOf(showSearch) }
    val matchedSongs = key(location) {
        rememberLocalCollectionSearchResults(showSearch, query, allSongs) { it.playlistSearchValues(context) }
    }
    val searching = query.isNotBlank()
    val shownSongs = if (searching) matchedSongs.orEmpty() else allSongs
    val listState = ordering.listState
    val canReorder = ordering.canReorder && !searching
    var selectionMode by remember(location) { mutableStateOf(false) }
    var selectedKeys by remember(location) { mutableStateOf(emptySet<String>()) }
    var exportSongs by remember(location) { mutableStateOf<SongsToAdd?>(null) }
    var removingSongs by remember(location) { mutableStateOf<List<SongItem>?>(null) }
    var detailSong by remember(location) { mutableStateOf<SongItem?>(null) }
    var removingFolder by remember(location) { mutableStateOf(false) }
    val favorites = remember(playlists, context) {
        FavoriteSongLookup.shared(FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty())
    }
    val current = rememberPlayingSongLookup(currentSong)
    val coverUrl = rememberLocalSongsCoverUrl(collection.coverKey, collection.coverSongs)
    val playingRow = if (currentSong == null) -1 else rememberLocalCollectionPlayingRow(
        source, collection, current, if (searching) matchedSongs.orEmpty() else null
    )
    LocalCollectionReorderNotice(selectionMode, ordering)
    LaunchedEffect(collection) { selectedKeys = selectedKeys.intersect(collection.songKeys) }
    fun exitSelection() { selectionMode = false; selectedKeys = emptySet() }
    fun toggleSelection(song: SongItem) {
        val key = song.stableKey()
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }
    fun play(shuffled: Boolean) {
        val index = resolvePlaylistPlaybackStartIndex(
            allSongs.size, shuffled, if (allSongs.isEmpty()) 0 else Random.nextInt(allSongs.size)
        )
        if (index >= 0) { PlayerManager.setShuffle(shuffled); navigation.onSongClick(allSongs, index) }
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun back() {
        if (selectionMode) exitSelection()
        else if (showSearch) {
            showSearch = false; inputState.value = TextFieldValue(); focusManager.clearFocus(); keyboard?.hide()
        } else navigation.onBack()
    }
    BackHandler(selectionMode || showSearch, onBack = ::back)

    val songRow: @Composable LazyItemScope.(SongItem, Int) -> Unit = { song, number ->
        val key = song.stableKey()
        LocalCollectionReorderableRow(ordering, key, animatePlacement = selectionMode && canReorder) { isDragging, modifier ->
            PlaylistModernSongRow(
                song, number - 1, coverUrl, offlineMode, selectionMode, key in selectedKeys,
                current.contains(song), playing, rememberSongDownloaded(song, presenceVersion), presenceVersion,
                onClick = {
                    if (selectionMode) toggleSelection(song)
                    else collection.queueIndexOf(key)?.let { navigation.onSongClick(allSongs, it) }
                },
                onLongClick = { selectionMode = true; toggleSelection(song) },
                onToggleSelection = { toggleSelection(song) },
                modifier = modifier,
                isDragging = isDragging,
                sortHint = ordering.sort?.hintFor(song)
            ) {
                if (selectionMode) {
                    if (canReorder) LocalPlaylistDragHandle(ordering.reorderState, key) else Spacer(Modifier.size(40.dp))
                } else LocalLibrarySongMenu(
                    song = song,
                    favorite = favorites.contains(song),
                    favoriteBusy = key in songActions.busyFavorites,
                    destinations = { destinationsOf(song) },
                    onOpenArtist = navigation.onOpenArtist,
                    onFavorite = { songActions.toggleFavorite(song) },
                    onAddToPlaylist = { exportSongs = SongsToAdd(listOf(song)) },
                    onOpenDetails = { detailSong = song },
                    onShare = { songActions.share(song) }
                )
            }
        }
    }
    PlaylistModernDetailFrame(
        header = PlaylistModernDetailHeader(
            key = location, headerKey = "local-library-header:$location", title = collection.title,
            coverUrl = coverUrl, subtitle = collection.subtitle, offlineMode = offlineMode,
            hasCustomBackground = background != null, metaItems = collection.metaItems, subject = collection.subject
        ),
        search = PlaylistModernDetailSearch(
            showSearch, { showSearch = it; searchRestored = false }, query,
            { inputState.value = TextFieldValue(it, TextRange(it.length)) }, inputState, focusRequester,
            autoKeyboard, headerFocused, { headerFocused = it; if (it) searchRestored = false },
            dockedFocused, { dockedFocused = it; if (it) searchRestored = false }, holdFocus = searchRestored
        ),
        listState = listState, listModifier = Modifier.localPlaylistReorderable(ordering.reorderState),
        snackbarHostState = snackbar, onBack = ::back,
        selectionCount = if (selectionMode) selectedKeys.size else null,
        selectedSongs = { selectedInPageOrder(shownSongs, allSongs, selectedKeys) { it.stableKey() } },
        onExitSelection = ::exitSelection,
        selectionTools = SelectionTools(
            onAddToPlaylist = { exportSongs = it },
            canDownload = false,
            removal = SelectionRemoval(AppR.string.local_library_remove) { removingSongs = collection.selectedSongs(selectedKeys) }
        ),
        onLocatePlaying = if (playingRow >= 0) {
            { scope.launch { listState.animateScrollToItem(playingRow + COLLECTION_LEADING_ITEMS) } }
        } else null,
        searchPlaceholder = collection.searchPlaceholder,
        selectionActions = {
            val visibleKeys = remember(collection, matchedSongs, searching) {
                if (searching) matchedSongs.orEmpty().mapTo(HashSet()) { it.stableKey() } else collection.songKeys
            }
            val selectedSongs = remember(shownSongs, collection, selectedKeys) {
                selectedInPageOrder(shownSongs, allSongs, selectedKeys) { it.stableKey() }
            }
            PlaylistSelectionActions(
                allSelected = visibleKeys.isNotEmpty() && selectedKeys.containsAll(visibleKeys),
                onToggleSelectAll = {
                    selectedKeys = if (selectedKeys.containsAll(visibleKeys)) selectedKeys - visibleKeys else selectedKeys + visibleKeys
                },
                selectedSongs = { selectedSongs },
                canInsert = collection.canMove(selectedSongs),
                onInsert = if (canReorder) { { ordering.showInsertDialog = true } } else null
            )
        },
        playbackActions = {
            LocalCollectionPlaybackBar(ordering) { sortAction ->
                PlaylistModernPlaybackActions(
                    songCount = allSongs.size, shuffleEnabled = shuffle, repeatMode = repeat,
                    onPlayInOrder = { play(false) }, onShufflePlay = { play(true) },
                    onToggleShuffle = { PlayerManager.setShuffle(!shuffle) },
                    onCycleRepeatMode = { PlayerManager.cycleRepeatMode() },
                    onExportToLocalPlaylist = { exportSongs = SongsToAdd(allSongs) },
                    onEnterSelection = { selectionMode = true },
                    sortAction = sortAction,
                    onRemoveFromLibrary = collection.folderPath?.let { { removingFolder = true } }
                )
            }
        },
        content = {
            if (matchedSongs == null) return@PlaylistModernDetailFrame
            localCollectionItems(
                collection = collection,
                matchedSongs = matchedSongs.takeIf { searching },
                coverUrl = coverUrl,
                offlineMode = offlineMode,
                selectionMode = selectionMode,
                navigation = navigation,
                songRow = songRow
            )
        },
        overlays = {
            exportSongs?.takeIf { it.songs.isNotEmpty() }?.let { request ->
                ServerAlbumExportSheet(
                    request, playlists, repository, snackbar, scope, onDismiss = { exportSongs = null }
                )
            }
            removingSongs?.let { songs ->
                LocalLibraryRemovalDialog(
                    collection, songs, repository, scope, onDismiss = { removingSongs = null }, onConfirmed = ::exitSelection
                )
            }
            detailSong?.let { song -> LocalSongDetailsDialog(song = song, onDismiss = { detailSong = null }) }
            collection.folderPath?.takeIf { removingFolder }?.let { path ->
                LocalFolderRemovalDialog(
                    path, collection.title, allSongs.size,
                    onDismiss = { removingFolder = false }, onConfirmed = navigation.onBack
                )
            }
            LocalCollectionOrderDialogs(ordering, selectedKeys, selectionMode && canReorder, offlineMode)
        }
    )
}

@Composable
internal fun rememberLocalCollectionPlayingRow(
    source: LocalSongCollection,
    collection: LocalSongCollection,
    current: SongIdentityLookup,
    searchResults: List<SongItem>?
): Int {
    if (searchResults != null) return current.rememberFirstIndexIn(searchResults)
    // 同一文件可能有多个来源键，只在曲库快照或播放身份变动时匹配，拖动时取排在最前面的那一行
    val keys = remember(source, current) {
        source.listedSongs.mapNotNull { if (current.contains(it)) it.stableKey() else null }
    }
    return remember(collection, keys) {
        val first = keys.minByOrNull { collection.queueIndexOf(it) ?: Int.MAX_VALUE }
        if (first == null) -1 else collection.rowOf(first)
    }
}

@Composable
internal fun rememberLocalCollectionSearchResults(
    showSearch: Boolean,
    query: String,
    songs: List<SongItem>,
    tokens: (SongItem) -> Iterable<Any?>
): List<SongItem>? {
    val active = shouldBuildPlaylistSearchIndex(showSearch, query)
    val lastSearch = remember { mutableStateOf<List<SongItem>?>(null, referentialEqualityPolicy()) }
    // 关闭时让索引继续用上次搜索的顺序，拖动只更新界面，再打开时才按最新顺序建索引
    if (active) SideEffect { lastSearch.value = songs }
    val indexedSongs = if (active) songs else lastSearch.value ?: return songs
    val matches = rememberPlaylistSearchResultsOrNull(query, indexedSongs, tokens)
    return if (active) matches else songs
}

/** 歌曲列表前面固定有头部和播放栏两项 */
internal const val COLLECTION_LEADING_ITEMS = 2

/** [matchedSongs] 不为 null 表示正在搜索：只平铺匹配的歌曲，分组标题和子文件夹都不出现 */
private fun LazyListScope.localCollectionItems(
    collection: LocalSongCollection,
    matchedSongs: List<SongItem>?,
    coverUrl: String?,
    offlineMode: Boolean,
    selectionMode: Boolean,
    navigation: LocalSongCollectionNavigation,
    songRow: @Composable LazyItemScope.(SongItem, Int) -> Unit
) {
    if (matchedSongs != null) {
        itemsIndexed(matchedSongs, key = { _, song -> song.stableKey() }, contentType = { _, _ -> "local_playlist_song" }) { index, song ->
            // 子文件夹里的歌在这一页没有自己的编号，按搜索结果的顺序数
            songRow(song, collection.numberOf(song.stableKey()) ?: (index + 1))
        }
        if (matchedSongs.isEmpty()) {
            item(key = "local-collection-empty") {
                LocalCollectionMessage(CoreCommonR.string.search_no_match, coverUrl, offlineMode)
            }
        }
        return
    }
    if (collection.breadcrumb.isNotEmpty()) {
        item(key = "local-collection-breadcrumb", contentType = "local_collection_breadcrumb") {
            LocalFolderBreadcrumb(collection.breadcrumb, coverUrl, offlineMode, navigation.onNavigateUpToFolder)
        }
    }
    items(
        items = collection.entries,
        key = { it.key },
        contentType = { entry ->
            when (entry) {
                is LocalCollectionEntry.Song -> "local_playlist_song"
                is LocalCollectionEntry.Folder -> "local_collection_folder"
                is LocalCollectionEntry.Section -> "local_collection_section"
            }
        }
    ) { entry ->
        when (entry) {
            is LocalCollectionEntry.Song -> songRow(entry.song, entry.number)
            is LocalCollectionEntry.Section -> LocalCollectionSectionHeader(entry.title, coverUrl, offlineMode)
            is LocalCollectionEntry.Folder -> LocalCollectionFolderRow(
                entry = entry.entry,
                coverUrl = coverUrl,
                offlineMode = offlineMode,
                // 多选只针对歌曲，这时点文件夹跳走会把已经选好的内容丢掉
                enabled = !selectionMode,
                onClick = { navigation.onOpenFolder(entry.entry.path) }
            )
        }
    }
    if (collection.entries.isEmpty()) {
        item(key = "local-collection-empty") {
            LocalCollectionMessage(text = collection.emptyText, coverUrl = coverUrl, offlineMode = offlineMode)
        }
    }
}
