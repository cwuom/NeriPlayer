package moe.ouom.neriplayer.ui.screen.server.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionRemoval
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SongsToAdd
import moe.ouom.neriplayer.ui.component.song.playFrom
import moe.ouom.neriplayer.ui.component.song.playOrExplain
import moe.ouom.neriplayer.ui.playback.rememberFirstIndexIn
import moe.ouom.neriplayer.ui.playback.rememberPlayingSongLookup
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.list.rememberArrangedPlaylist
import moe.ouom.neriplayer.ui.screen.nowplaying.hasCachedLocalDownload
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernPlaybackActions
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailFrame
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailHeader
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailSearch
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow
import moe.ouom.neriplayer.ui.screen.playlist.detail.AutoScrollToLastPlayedOnce
import moe.ouom.neriplayer.ui.screen.playlist.detail.SongCaption
import moe.ouom.neriplayer.ui.screen.playlist.playlistHeroMetaFromSubtitle
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchResults
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistPlaybackStartIndex
import moe.ouom.neriplayer.ui.screen.server.ServerBrowseMessage
import moe.ouom.neriplayer.ui.screen.server.playlist.rememberServerSongFavorites
import moe.ouom.neriplayer.ui.screen.server.resolveServerDisplaySongs
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.format.formatTotalDuration
import moe.ouom.neriplayer.util.search.playlistSearchValues

/** 服务器专辑与模组歌单共用的歌曲列表详情页。[key] 相同视为同一个列表，保留搜索和多选状态 */
internal class RemoteSongCollection(
    val key: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String?,
    val songs: List<SongItem>,
    val loading: Boolean,
    val error: String?,
    val onRetry: () -> Unit,
    /** 还有下一页时不为空，滚到底部时调用 */
    val onLoadMore: (() -> Unit)? = null,
    /** 为 true 时，“播放全部”先把后面几页都取完 */
    val playsWhole: Boolean = false,
    /** 菜单里的“刷新”从头取。分页的来源里，它和“重试没取到的那一页”不是一回事 */
    val onRefresh: () -> Unit = onRetry,
    /** 这个列表能改时不为空，多选以后可以移出。用户确认了才调用 `onAgreed` 退出多选 */
    val onRemove: ((songs: List<SongItem>, onAgreed: () -> Unit) -> Unit)? = null,
    /** 模组整理歌单时看到的来源和标识 */
    val shown: ShownPlaylist = ShownPlaylist("server", key, title),
    /** 来源给了更多介绍时不为空，头部换成一项一项的，简介放在菜单的“详情”里 */
    val about: RemoteCollectionAbout? = null,
    /** 顶栏上菜单前面的按钮，例如收藏 */
    val actions: @Composable () -> Unit = {},
    /** 接在菜单最后的几项，点了以后先调用 `close` */
    val menu: @Composable (close: () -> Unit) -> Unit = {},
    /** 按钮、菜单和卡片上，模组看到的是哪个歌单或专辑 */
    val subject: ModSubject.Collection? = null,
    /** 歌名下面的一行，返回空时写歌手 */
    val caption: (SongItem) -> SongCaption? = { null },
    /** 那一行前面的小标签。正在放的那首位置一直在走，标着的只会是旧的，不显示；暂停了就显示 */
    val hint: (SongItem) -> String? = { null },
    /** 来自音乐服务器时才有，页面据此提供改歌单等操作 */
    val serverAlbum: ServerAlbum? = null,
    /** 上次播放的那一首，打开页面后直接跳过去 */
    val autoScrollTargetKey: String? = null
)

/** [songCount] 是来源说的总数，没翻到底时先用它。[meta] 排在时长和歌曲数前面，[summary] 不为空时代替这两项 */
internal class RemoteCollectionAbout(
    val meta: List<PlaylistHeroMeta>, val description: String, val songCount: Int? = null, val summary: String? = null
)

@Composable
internal fun RemoteSongCollectionScreen(
    collection: RemoteSongCollection,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val queue by PlayerManager.currentQueueFlow.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    val autoKeyboard by AppContainer.settingsRepo.autoShowKeyboardFlow.collectAsStateWithLifecycle(false)
    val background by AppContainer.settingsRepo.backgroundImageUriFlow.collectAsStateWithLifecycle(null)
    val presenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val arranged = rememberArrangedPlaylist(collection.shown, collection.songs)
    val sourceSongs = arranged.items
    val displaySnapshot by produceState<Pair<List<SongItem>, List<SongItem>>?>(
        null, sourceSongs, playlists, queue, currentSong
    ) {
        val source = sourceSongs
        value = source to withContext(Dispatchers.Default) {
            resolveServerDisplaySongs(source, playlists.flatMap { it.songs }, queue, currentSong)
        }
    }
    // 模组可能给出内容一样的新列表，这时上面不会重算，所以按内容比较
    val resolvedSongs = displaySnapshot?.takeIf { it.first == sourceSongs }?.second
    val allSongs = resolvedSongs ?: sourceSongs
    val location = collection.key
    var showSearch by rememberSaveable(location) { mutableStateOf(false) }
    val inputState = rememberSaveable(location, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val query = inputState.value.text
    val focusRequester = remember(location) { FocusRequester() }
    var headerFocused by remember(location) { mutableStateOf(false) }
    var dockedFocused by remember(location) { mutableStateOf(false) }
    val songs = rememberPlaylistSearchResults(query, allSongs, { it.playlistSearchValues(context) })
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    val server = collection.serverAlbum?.let { rememberServerCollectionTools(it, snackbar, onDeleted = onBack) }
    val songFavorites = rememberServerSongFavorites(repository, snackbar)
    var selectionMode by remember(location) { mutableStateOf(false) }
    var selectedKeys by remember(location) { mutableStateOf(emptySet<String>()) }
    var exportSongs by remember(location) { mutableStateOf<SongsToAdd?>(null) }
    var showDownloads by remember { mutableStateOf(false) }
    val downloadedKeys = remember(allSongs, presenceVersion) {
        allSongs.filter { it.isLocalSong() || hasCachedLocalDownload(it) }.map { it.stableKey() }.toSet()
    }
    val favorites = remember(playlists, context) {
        FavoriteSongLookup.shared(FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty())
    }
    val current = rememberPlayingSongLookup(currentSong)
    val albumIndex = remember(allSongs) { ServerAlbumSongIndex(allSongs) }
    val playingIndex = current.rememberFirstIndexIn(songs)
    val autoScrollTargetIndex = remember(collection.autoScrollTargetKey, allSongs) {
        collection.autoScrollTargetKey?.let { key -> allSongs.indexOfFirst { it.stableKey() == key }.takeIf { it >= 0 } }
    }
    AutoScrollToLastPlayedOnce(listState, autoScrollTargetIndex, allSongs.size, itemOffset = 2, scrollKey = location)
    val details = rememberCollectionDetails(location, server?.title ?: collection.title, collection.about)
    // 歌曲上面是头部和播放按钮两项
    fun locatePlaying() { scope.launch { listState.animateScrollToItem(playingIndex + 2) } }
    LaunchedEffect(albumIndex) { selectedKeys = selectedKeys.intersect(albumIndex.queueIndices.keys) }
    fun exitSelection() { selectionMode = false; selectedKeys = emptySet() }
    fun toggleSelection(song: SongItem) {
        val key = song.stableKey()
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }
    fun download(targets: List<SongItem>, onStarted: () -> Unit = {}) {
        val pending = targets.filterNot { it.stableKey() in downloadedKeys }
        if (pending.isNotEmpty()) GlobalDownloadManager.startBatchDownload(context, pending, onStarted)
        showDownloads = true
    }
    fun play(shuffled: Boolean) {
        val index = resolvePlaylistPlaybackStartIndex(
            allSongs.size, shuffled, if (allSongs.isEmpty()) 0 else Random.nextInt(allSongs.size)
        )
        if (index >= 0) { PlayerManager.setShuffle(shuffled); playFrom(allSongs, index, play = onSongClick) }
    }
    val playAll = rememberCollectionPlayAll(
        collection, ready = arranged.settled && resolvedSongs != null, queue = queue, commands = PlayerManager.playbackCommandFlow,
        onFailed = { scope.launch { snackbar.showSnackbar(it) } }, play = ::play
    )
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun back() {
        if (selectionMode) exitSelection()
        else if (showSearch) {
            showSearch = false; inputState.value = TextFieldValue(); focusManager.clearFocus(); keyboard?.hide()
        } else onBack()
    }
    BackHandler(selectionMode || showSearch, onBack = ::back)
    val songCount = collection.about?.songCount?.takeIf { collection.onLoadMore != null } ?: allSongs.size
    val albumSummary = collection.about?.summary ?: songCollectionSummary(albumIndex.durationMs, songCount)
    PlaylistModernDetailFrame(
        header = PlaylistModernDetailHeader(
            key = location, headerKey = "header:$location", title = server?.title ?: collection.title,
            coverUrl = collection.coverUrl,
            subtitle = listOfNotNull(collection.subtitle.ifBlank { null }, albumSummary).joinToString(" · "),
            offlineMode = offlineMode, hasCustomBackground = background != null, subject = collection.subject,
            metaItems = collection.about?.let { it.meta + playlistHeroMetaFromSubtitle(albumSummary) }
        ),
        search = PlaylistModernDetailSearch(
            showSearch, { showSearch = it }, query,
            { inputState.value = TextFieldValue(it, TextRange(it.length)) }, inputState, focusRequester,
            autoKeyboard, headerFocused, { headerFocused = it }, dockedFocused, { dockedFocused = it }
        ),
        listState = listState, snackbarHostState = snackbar, onBack = ::back,
        selectionCount = if (selectionMode) selectedKeys.size else null,
        selectedSongs = { albumIndex.selectedSongs(selectedKeys) },
        onExitSelection = ::exitSelection,
        selectionTools = SelectionTools(
            onAddToPlaylist = { exportSongs = it },
            onDownload = ::download,
            removal = collection.onRemove?.let { remove ->
                SelectionRemoval(CoreCommonR.string.mod_removal_confirm) { remove(albumIndex.selectedSongs(selectedKeys), ::exitSelection) }
            } ?: server?.takeIf { it.canRemoveSongs }?.let {
                SelectionRemoval(CoreCommonR.string.server_playlist_remove_song, Icons.Rounded.PlaylistRemove) {
                    it.removeSongs(albumIndex.selectedSongs(selectedKeys)); exitSelection()
                }
            }
        ),
        onLocatePlaying = if (playingIndex >= 0) ::locatePlaying else null,
        normalActions = {
            collection.actions()
            ServerAlbumCollectionMenu(
                canUseSongs = allSongs.isNotEmpty(), refreshing = collection.loading,
                onDownloadAll = { download(allSongs) }, onAddToPlaylist = { exportSongs = SongsToAdd(allSongs) },
                onRefresh = collection.onRefresh, onDownloads = { showDownloads = true },
                more = { close ->
                    details.MenuItem(close)
                    server?.MenuItems(close)
                    collection.menu(close)
                }
            )
        },
        selectionActions = {
            val selectedSongs = remember(albumIndex, selectedKeys) { albumIndex.selectedSongs(selectedKeys) }
            val visibleKeys = remember(albumIndex, songs) { albumIndex.visibleKeys(songs) }
            PlaylistSelectionActions(
                allSelected = visibleKeys.isNotEmpty() && selectedKeys.containsAll(visibleKeys),
                onToggleSelectAll = {
                    selectedKeys = if (selectedKeys.containsAll(visibleKeys)) selectedKeys - visibleKeys else selectedKeys + visibleKeys
                },
                selectedSongs = { selectedSongs }
            )
        },
        beforeList = {
            if (collection.loading || playAll.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        },
        playbackActions = {
            PlaylistModernPlaybackActions(
                songCount = allSongs.size, shuffleEnabled = shuffle, repeatMode = repeat,
                onPlayInOrder = { playAll.start(false) }, onShufflePlay = { playAll.start(true) },
                onToggleShuffle = { PlayerManager.setShuffle(!shuffle) },
                onCycleRepeatMode = { PlayerManager.cycleRepeatMode() },
                onExportToLocalPlaylist = { exportSongs = SongsToAdd(allSongs) },
                onEnterSelection = { selectedKeys = emptySet(); selectionMode = true }
            )
        },
        content = {
            itemsIndexed(songs, key = { _, song -> song.stableKey() }, contentType = { _, _ -> "local_playlist_song" }) { index, song ->
                val key = song.stableKey()
                PlaylistModernSongRow(
                    song, index, collection.coverUrl, offlineMode, selectionMode, key in selectedKeys,
                    current.contains(song), playing, key in downloadedKeys, presenceVersion,
                    onClick = {
                        if (selectionMode) toggleSelection(song)
                        else albumIndex.queueIndices[key]?.let { playAll.cancel(); playOrExplain(allSongs, it, play = onSongClick) }
                    },
                    onLongClick = { selectionMode = true; toggleSelection(song) },
                    onToggleSelection = { toggleSelection(song) }, caption = collection.caption(song),
                    hint = if (playing && current.contains(song)) null else collection.hint(song)
                ) {
                    if (selectionMode) Spacer(Modifier.size(40.dp))
                    else ServerAlbumSongMenu(
                        song, favorites.contains(song), key in songFavorites.busyKeys, key in downloadedKeys,
                        onFavorite = { songFavorites.toggle(song) }, onDownload = { download(listOf(song)) },
                        onAddToPlaylist = { exportSongs = SongsToAdd(listOf(song)) },
                        onPlaySimilar = server?.let { { it.similarSongs.play(song) } },
                        onShare = server?.let { { it.session.share(song) } },
                        onRemoveFromPlaylist = server?.takeIf { it.canRemoveSongs }?.let { { it.removeSongs(listOf(song)) } }
                    )
                }
            }
            endItem(collection, empty = songs.isEmpty())
        },
        overlays = {
            server?.Dialogs()
            details.Sheet()
            if (showDownloads) {
                val tasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
                BatchDownloadManagerSheet(tasks, onDismiss = { showDownloads = false })
            }
            exportSongs?.takeIf { it.songs.isNotEmpty() }?.let { request ->
                ServerAlbumExportSheet(request, playlists, repository, snackbar, scope, server?.library) { exportSongs = null }
            }
        }
    )
}

/** 歌曲后面的一项：没取到时可以重试，还有下一页时接着取，什么也没有时说一声 */
private fun LazyListScope.endItem(collection: RemoteSongCollection, empty: Boolean) {
    val loadMore = collection.onLoadMore
    if (collection.error != null) item(key = "album-error") {
        Box(Modifier.padding(horizontal = 16.dp)) { ServerBrowseMessage(collection.error, error = true, onRetry = collection.onRetry) }
    }
    else if (loadMore != null) item(key = "album-more:${collection.songs.size}") {
        LaunchedEffect(collection.songs.size) { loadMore() }
    }
    else if (!collection.loading && empty) item(key = "album-empty") {
        Box(Modifier.padding(horizontal = 16.dp)) { ServerBrowseMessage(stringResource(CoreCommonR.string.server_no_results)) }
    }
}

@Composable
private fun songCollectionSummary(durationMs: Long?, count: Int): String {
    val duration = durationMs?.let { formatTotalDuration(LocalContext.current, it) }
        ?: stringResource(CoreCommonR.string.local_playlist_duration_loading)
    return stringResource(CoreCommonR.string.local_artist_total_duration, duration, count)
}
