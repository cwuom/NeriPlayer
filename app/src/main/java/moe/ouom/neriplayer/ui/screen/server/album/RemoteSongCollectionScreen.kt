package moe.ouom.neriplayer.ui.screen.server.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalResources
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
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.component.song.playFrom
import moe.ouom.neriplayer.ui.component.song.playOrExplain
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.playback.rememberFirstIndexIn
import moe.ouom.neriplayer.ui.playback.rememberPlayingSongLookup
import moe.ouom.neriplayer.ui.screen.artist.CreatorExpandableText
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.list.rememberModPlaylist
import moe.ouom.neriplayer.ui.screen.nowplaying.hasCachedLocalDownload
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernPlaybackActions
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailFrame
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailHeader
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernDetailSearch
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow
import moe.ouom.neriplayer.ui.screen.playlist.playlistHeroMetaFromSubtitle
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchResults
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistPlaybackStartIndex
import moe.ouom.neriplayer.ui.screen.server.ServerBrowseMessage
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
    /** 菜单里的“刷新”从头取。分页的来源里，它和“重试没取到的那一页”不是一回事 */
    val onRefresh: () -> Unit = onRetry,
    /** 这个列表能改时不为空，多选以后可以移出。用户确认了才调用 `onAgreed` 退出多选 */
    val onRemove: ((songs: List<SongItem>, onAgreed: () -> Unit) -> Unit)? = null,
    /** 模组整理歌单时看到的来源和标识 */
    val shown: ShownPlaylist = ShownPlaylist("server", key, title),
    /** 来源给了更多介绍时不为空，头部换成一项一项的，简介排在歌曲上面 */
    val about: RemoteCollectionAbout? = null,
    /** 顶栏上菜单前面的按钮，例如收藏 */
    val actions: @Composable () -> Unit = {},
    /** 接在菜单最后的几项，点了以后先调用 `close` */
    val menu: @Composable (close: () -> Unit) -> Unit = {},
    /** 按钮、菜单和卡片上，模组看到的是哪个歌单或专辑 */
    val subject: ModSubject.Collection? = null
)

/** [songCount] 是来源说的总数，没翻到底时先用它。[meta] 排在时长和歌曲数前面 */
internal class RemoteCollectionAbout(val meta: List<PlaylistHeroMeta>, val description: String, val songCount: Int? = null)

@Composable
internal fun RemoteSongCollectionScreen(
    collection: RemoteSongCollection,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    val resources = LocalResources.current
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
    val sourceSongs = rememberModPlaylist(collection.shown, collection.songs)
    val displaySnapshot by produceState<Pair<List<SongItem>, List<SongItem>>?>(
        null, sourceSongs, playlists, queue, currentSong
    ) {
        val source = sourceSongs
        value = source to withContext(Dispatchers.Default) {
            resolveServerDisplaySongs(source, playlists.flatMap { it.songs }, queue, currentSong)
        }
    }
    val allSongs = displaySnapshot?.takeIf { it.first === sourceSongs }?.second ?: sourceSongs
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
    var selectionMode by remember(location) { mutableStateOf(false) }
    var selectedKeys by remember(location) { mutableStateOf(emptySet<String>()) }
    var exportSongs by remember(location) { mutableStateOf<List<SongItem>?>(null) }
    var showDownloads by remember { mutableStateOf(false) }
    var busyFavorites by remember { mutableStateOf(emptySet<String>()) }
    val downloadedKeys = remember(allSongs, presenceVersion) {
        allSongs.filter { it.isLocalSong() || hasCachedLocalDownload(it) }.map { it.stableKey() }.toSet()
    }
    val favorites = remember(playlists, context) {
        FavoriteSongLookup.shared(FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty())
    }
    val current = rememberPlayingSongLookup(currentSong)
    val albumIndex = remember(allSongs) { ServerAlbumSongIndex(allSongs) }
    val playingIndex = current.rememberFirstIndexIn(songs)
    val description = collection.about?.description?.ifBlank { null }
    fun locatePlaying() {
        scope.launch { listState.animateScrollToItem(playingIndex + if (description == null) 2 else 3) }
    }
    LaunchedEffect(albumIndex) { selectedKeys = selectedKeys.intersect(albumIndex.queueIndices.keys) }
    fun exitSelection() { selectionMode = false; selectedKeys = emptySet() }
    fun toggleSelection(song: SongItem) {
        val key = song.stableKey()
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }
    fun download(targets: List<SongItem>) {
        val pending = targets.filterNot { it.stableKey() in downloadedKeys }
        if (pending.isNotEmpty()) GlobalDownloadManager.startBatchDownload(context, pending)
        showDownloads = true
    }
    fun play(shuffled: Boolean) {
        val index = resolvePlaylistPlaybackStartIndex(
            allSongs.size, shuffled, if (allSongs.isEmpty()) 0 else Random.nextInt(allSongs.size)
        )
        if (index >= 0) { PlayerManager.setShuffle(shuffled); playFrom(allSongs, index, play = onSongClick) }
    }
    fun favorite(song: SongItem) {
        val key = song.stableKey()
        if (key in busyFavorites) return
        busyFavorites = busyFavorites + key
        scope.launchLocalPlaylistMutation(
            operation = "toggleServerAlbumFavorite",
            onResult = { result ->
                busyFavorites = busyFavorites - key
                scope.launch {
                    snackbar.showNeriSnackbar(resources.getString(result.fold(
                        onSuccess = { if (it) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed },
                        onFailure = { CoreCommonR.string.server_action_failed }
                    )))
                }
            }
        ) {
            val saved = FavoritesPlaylist.firstOrNull(repository.playlists.value, context)
                ?.songs?.any { it.sameIdentityAs(song) } == true
            if (saved) repository.removeFromFavorites(song) else repository.addToFavorites(song)
            !saved
        }
    }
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
    val albumSummary = songCollectionSummary(albumIndex.durationMs, songCount)
    PlaylistModernDetailFrame(
        header = PlaylistModernDetailHeader(
            key = location, headerKey = "header:$location", title = collection.title,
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
        onExitSelection = ::exitSelection,
        onLocatePlaying = if (playingIndex >= 0) ::locatePlaying else null,
        normalActions = {
            collection.actions()
            ServerAlbumCollectionMenu(
                canUseSongs = allSongs.isNotEmpty(), refreshing = collection.loading,
                onDownloadAll = { download(allSongs) }, onAddToPlaylist = { exportSongs = allSongs },
                onRefresh = collection.onRefresh, onDownloads = { showDownloads = true },
                more = collection.menu
            )
        },
        selectionActions = {
            val selectedSongs = remember(albumIndex, selectedKeys) { albumIndex.selectedSongs(selectedKeys) }
            val visibleKeys = remember(albumIndex, songs) { albumIndex.visibleKeys(songs) }
            SelectedSongButtons(
                selectedSongs.isNotEmpty(), onDownload = { download(selectedSongs); exitSelection() },
                onRemove = collection.onRemove?.let { remove -> { remove(selectedSongs, ::exitSelection) } }
            )
            PlaylistSelectionActions(
                allSelected = visibleKeys.isNotEmpty() && selectedKeys.containsAll(visibleKeys),
                onToggleSelectAll = {
                    selectedKeys = if (selectedKeys.containsAll(visibleKeys)) selectedKeys - visibleKeys else selectedKeys + visibleKeys
                },
                canExport = selectedSongs.isNotEmpty(), onExport = { exportSongs = selectedSongs }, selectedSongs = { selectedSongs }
            )
        },
        beforeList = {
            if (collection.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        },
        playbackActions = {
            PlaylistModernPlaybackActions(
                songCount = allSongs.size, shuffleEnabled = shuffle, repeatMode = repeat,
                onPlayInOrder = { play(false) }, onShufflePlay = { play(true) },
                onToggleShuffle = { PlayerManager.setShuffle(!shuffle) },
                onCycleRepeatMode = { PlayerManager.cycleRepeatMode() },
                onExportToLocalPlaylist = { exportSongs = allSongs }
            )
        },
        content = {
            if (description != null) aboutItem(description)
            itemsIndexed(songs, key = { _, song -> song.stableKey() }, contentType = { _, _ -> "local_playlist_song" }) { index, song ->
                val key = song.stableKey()
                PlaylistModernSongRow(
                    song, index, collection.coverUrl, offlineMode, selectionMode, key in selectedKeys,
                    current.contains(song), playing, key in downloadedKeys, presenceVersion,
                    onClick = {
                        if (selectionMode) toggleSelection(song)
                        else albumIndex.queueIndices[key]?.let { playOrExplain(allSongs, it, play = onSongClick) }
                    },
                    onLongClick = { selectionMode = true; toggleSelection(song) },
                    onToggleSelection = { toggleSelection(song) }
                ) {
                    if (selectionMode) Spacer(Modifier.size(40.dp))
                    else ServerAlbumSongMenu(
                        song, favorites.contains(song), key in busyFavorites, key in downloadedKeys,
                        onFavorite = { favorite(song) }, onDownload = { download(listOf(song)) },
                        onAddToPlaylist = { exportSongs = listOf(song) }
                    )
                }
            }
            endItem(collection, empty = songs.isEmpty())
        },
        overlays = {
            if (showDownloads) {
                val tasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
                BatchDownloadManagerSheet(tasks, onDismiss = { showDownloads = false })
            }
            exportSongs?.takeIf { it.isNotEmpty() }?.let { snapshot ->
                ServerAlbumExportSheet(snapshot, playlists, repository, snackbar, onDismiss = { exportSongs = null })
            }
        }
    )
}

private fun LazyListScope.aboutItem(description: String) = item(key = "album-about", contentType = "about") {
    CreatorExpandableText(description, collapsedMaxLines = 3, Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
}

/** 歌曲后面的一项：没取到时可以重试，还有下一页时接着取，什么也没有时说一声 */
private fun LazyListScope.endItem(collection: RemoteSongCollection, empty: Boolean) {
    val loadMore = collection.onLoadMore
    if (collection.error != null) item(key = "album-error") {
        ServerBrowseMessage(collection.error, error = true, onRetry = collection.onRetry)
    }
    else if (loadMore != null) item(key = "album-more:${collection.songs.size}") {
        LaunchedEffect(collection.songs.size) { loadMore() }
    }
    else if (!collection.loading && empty) item(key = "album-empty") {
        ServerBrowseMessage(stringResource(CoreCommonR.string.server_no_results))
    }
}

/** 列表不能改时 [onRemove] 为空 */
@Composable
private fun SelectedSongButtons(enabled: Boolean, onDownload: () -> Unit, onRemove: (() -> Unit)?) {
    HapticIconButton(onClick = onDownload, enabled = enabled) {
        Icon(Icons.Outlined.Download, stringResource(CoreCommonR.string.cd_download_selected))
    }
    if (onRemove != null) HapticIconButton(onClick = onRemove, enabled = enabled) {
        Icon(Icons.Outlined.Delete, stringResource(CoreCommonR.string.mod_removal_confirm))
    }
}

@Composable
private fun songCollectionSummary(durationMs: Long?, count: Int): String {
    val duration = durationMs?.let { formatTotalDuration(LocalContext.current, it) }
        ?: stringResource(CoreCommonR.string.local_playlist_duration_loading)
    return stringResource(CoreCommonR.string.local_artist_total_duration, duration, count)
}
