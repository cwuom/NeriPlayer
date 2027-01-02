package moe.ouom.neriplayer.ui.bigscreen.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.artist.findLocalArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideo
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.playlist.localArtistStableKey
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.bigscreen.library.loadNext
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadErrorText
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.history.rememberRecentSongs
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModContentOwner
import moe.ouom.neriplayer.ui.screen.mod.source.shownTo
import moe.ouom.neriplayer.ui.screen.playlist.rememberDisplayedLocalPlaylist
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.artist.BiliUploaderDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.artist.NeteaseArtistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.artist.toBiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.NeteaseCollectionDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import moe.ouom.neriplayer.ui.viewmodel.server.ServerAlbumDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.isSameCollection
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

/** 歌单页要画的内容，不管它来自哪个平台 */
@Immutable
internal data class BigCollectionContent(
    val songs: List<SongItem> = emptyList(),
    val coverUrl: String? = null,
    val title: String? = null,
    val loading: Boolean = false,
    val error: UiText? = null,
    /** 歌单里实际有多少首；分页加载时比 [songs] 多 */
    val total: Int = songs.size,
    /** 只有 B 站的歌单有，播放前要看有没有分段 */
    val videos: List<BiliVideoItem>? = null,
    /** 这是最近播放，不是歌单 */
    val history: Boolean = false
)

internal class BigCollectionSource(
    val content: BigCollectionContent,
    val retry: () -> Unit = {},
    val more: BigMore = BigMore(available = false, loading = false, load = {}),
    val awaitingFullList: Boolean = false
)

@Composable
internal fun rememberBigCollection(collection: BigCollection, offlineMode: Boolean): BigCollectionSource = when (collection) {
    is BigCollection.Netease, is BigCollection.NeteaseAlbum -> rememberBigNetease(collection, offlineMode)
    is BigCollection.YouTube -> rememberBigYouTube(collection.playlist, offlineMode)
    is BigCollection.Bili -> rememberBigBili(collection.playlist, offlineMode)
    is BigCollection.Local -> rememberBigLocal(collection.playlistId)
    is BigCollection.Server -> rememberBigServer(collection.album)
    is BigCollection.NeteaseArtist -> rememberBigNeteaseArtist(collection, offlineMode)
    is BigCollection.Podcast -> rememberBigPodcast(collection.radio, offlineMode)
    is BigCollection.BiliUploader -> rememberBigBiliUploader(collection, offlineMode)
    is BigCollection.ModList -> rememberBigMod(collection.key, collection.playlist.modId, ModBrowseRequest.Songs(collection.playlist), offlineMode)
    is BigCollection.ModRecord -> rememberBigMod(collection.key, collection.album.modId, ModBrowseRequest.Album(collection.album), offlineMode)
    is BigCollection.LocalArtist -> rememberBigLocalArtist(collection.title)
    is BigCollection.Recent -> rememberBigRecent()
    is BigCollection.Songs -> BigCollectionSource(BigCollectionContent(collection.songs, collection.coverUrl))
}

@Composable
private fun rememberBigNetease(collection: BigCollection, offlineMode: Boolean): BigCollectionSource {
    val vm: NeteaseCollectionDetailViewModel = viewModel()
    val owner = remember(collection.key) { Any() }
    DisposableEffect(vm, owner) {
        when (collection) {
            is BigCollection.Netease -> vm.startPlaylist(collection.playlist, offlineMode = offlineMode, owner = owner)
            is BigCollection.NeteaseAlbum -> vm.startAlbum(collection.album, offlineMode = offlineMode, owner = owner)
            else -> Unit
        }
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return BigCollectionSource(
        BigCollectionContent(
            songs = ui.tracks,
            coverUrl = ui.header?.coverUrl?.ifBlank { null },
            title = ui.header?.name,
            loading = ui.loading,
            error = ui.error?.let(::playlistLoadErrorText),
            total = maxOf(ui.header?.trackCount ?: 0, ui.tracks.size)
        ),
        retry = { vm.retry(owner = owner) }
    )
}

@Composable
private fun rememberBigYouTube(playlist: YouTubeMusicPlaylist, offlineMode: Boolean): BigCollectionSource {
    val vm: YouTubeMusicPlaylistDetailViewModel = viewModel()
    val owner = remember(playlist.browseId) { Any() }
    DisposableEffect(vm, owner) {
        vm.start(playlist, offlineMode = offlineMode, owner = owner)
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return BigCollectionSource(
        BigCollectionContent(
            songs = ui.tracks,
            coverUrl = ui.playlist?.coverUrl?.ifBlank { null },
            title = ui.playlist?.title?.ifBlank { null },
            loading = ui.loading,
            error = ui.error?.let(::playlistLoadErrorText),
            total = maxOf(ui.playlist?.trackCount ?: 0, ui.tracks.size)
        ),
        retry = { vm.retry(owner = owner) },
        awaitingFullList = ui.loading && !ui.allTracksLoaded
    )
}

@Composable
private fun rememberBigBili(playlist: BiliPlaylist, offlineMode: Boolean): BigCollectionSource {
    val vm: BiliPlaylistDetailViewModel = viewModel()
    val owner = remember(playlist) { Any() }
    DisposableEffect(vm, owner) {
        vm.start(playlist, owner = owner, offlineMode = offlineMode)
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val songs = remember(ui.videos) { ui.videos.map(BiliVideoItem::toBigSong) }
    return BigCollectionSource(
        BigCollectionContent(
            songs = songs,
            coverUrl = ui.header?.coverUrl?.ifBlank { null },
            title = ui.header?.title,
            loading = ui.loading,
            error = ui.error?.let(::playlistLoadErrorText),
            total = maxOf(ui.header?.count ?: 0, songs.size),
            videos = ui.videos
        ),
        retry = vm::retry,
        more = BigMore(
            available = ui.hasMore && !offlineMode,
            loading = ui.loading || ui.loadingMore,
            load = { if (ui.error == null) vm.loadMoreVideos() else vm.retryMoreVideos() },
            error = ui.error?.let(::playlistLoadErrorText)
        )
    )
}

@Composable
private fun rememberBigPodcast(opened: NeteasePodcastRadio, offlineMode: Boolean): BigCollectionSource {
    val vm: PodcastDetailViewModel = viewModel(
        key = "netease-podcast:${opened.id}",
        factory = viewModelFactory { initializer { PodcastDetailViewModel(opened) } }
    )
    // 还没开始取的那一帧不能当成“没有节目”
    var entered by remember(vm) { mutableStateOf(false) }
    LaunchedEffect(vm, offlineMode) {
        vm.enter(offlineMode)
        entered = true
    }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val programs by vm.programs.collectAsStateWithLifecycle()
    val songs = remember(programs.items) { programs.items.map { it.toSongItem() } }
    return BigCollectionSource(
        BigCollectionContent(
            songs = songs,
            coverUrl = state.radio.coverUrl,
            title = state.radio.name,
            loading = programs.loading || !entered,
            error = programs.error,
            total = maxOf(state.radio.programCount, songs.size)
        ),
        retry = vm::retry,
        more = bigPodcastMore(programs, offlineMode, vm::loadMore, vm::retry)
    )
}

/** 没取到时播客那边会说没有下一页了，这里接着留住最后一行，按了从没取到的那一页重试 */
internal fun bigPodcastMore(programs: PodcastListState<*>, offline: Boolean, loadMore: () -> Unit, retry: () -> Unit): BigMore = BigMore(
    available = !offline && (programs.hasMore || programs.loading || programs.error != null),
    loading = programs.loading,
    load = if (programs.error != null) retry else loadMore,
    error = programs.error
)

/** 补全过的视频带着换上的歌名、歌手和封面 */
internal fun BiliVideoItem.toBigSong(): SongItem = AppContainer.onlineSongInfo.applyTo(
    SongItem(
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
)

@Composable
private fun rememberBigLocal(playlistId: Long): BigCollectionSource {
    val vm: LocalPlaylistDetailViewModel = viewModel()
    LaunchedEffect(vm, playlistId) { vm.start(playlistId) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    // 从另一个歌单切过来的头一帧，这里还是上一个歌单
    val stored = ui.playlist?.takeIf { it.id == playlistId }
    val shown = rememberDisplayedLocalPlaylist(stored)
    val preferences by YouTubeContentSettings.preferences.collectAsStateWithLifecycle()
    val songs = remember(shown, preferences) { preferences.visiblePlaylistSongs(shown?.songs.orEmpty()) }
    return BigCollectionSource(
        BigCollectionContent(
            songs = songs,
            coverUrl = rememberPlaylistDisplayCoverUrl(shown),
            title = shown?.name,
            loading = stored == null && !(ui.isResolved && ui.requestedPlaylistId == playlistId)
        )
    )
}

@Composable
private fun rememberBigServer(album: ServerAlbum): BigCollectionSource {
    val vm: ServerAlbumDetailViewModel = viewModel()
    LaunchedEffect(vm, album) { vm.start(album) }
    val ui by vm.state.collectAsStateWithLifecycle()
    // 专辑和歌单各编各的号，号码相同也不是同一份
    val current = ui.album?.isSameCollection(album) == true
    val songs = if (current) ui.songs else emptyList()
    return BigCollectionSource(
        BigCollectionContent(
            songs = songs,
            coverUrl = album.coverUrl,
            loading = ui.loading || !current,
            error = ui.error?.let { UiText.Resource(it) },
            total = maxOf(album.songCount, songs.size)
        ),
        retry = vm::retry
    )
}

@Composable
private fun rememberBigNeteaseArtist(collection: BigCollection.NeteaseArtist, offlineMode: Boolean): BigCollectionSource {
    val vm: NeteaseArtistDetailViewModel = viewModel()
    LaunchedEffect(vm, collection.key) { vm.start(collection.artist) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return BigCollectionSource(
        BigCollectionContent(
            songs = ui.songs,
            coverUrl = collection.coverUrl ?: ui.songs.firstOrNull()?.coverUrl,
            loading = ui.loading,
            error = ui.error
        ),
        retry = vm::retry,
        more = BigMore(ui.songsHasMore && !offlineMode, ui.loading || ui.songsLoadingMore, vm::loadMoreSongs)
    )
}

@Composable
private fun rememberBigBiliUploader(collection: BigCollection.BiliUploader, offlineMode: Boolean): BigCollectionSource {
    val vm: BiliUploaderDetailViewModel = viewModel()
    LaunchedEffect(vm, collection.key) { vm.start(collection.uploader) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val videos = remember(ui.videos) { ui.videos.map(UploaderVideo::toBiliVideoItem) }
    return BigCollectionSource(
        BigCollectionContent(
            songs = remember(videos) { videos.map(BiliVideoItem::toBigSong) },
            loading = ui.loading,
            error = ui.error,
            videos = videos
        ),
        retry = vm::retry,
        more = BigMore(ui.videosHasMore && !offlineMode, ui.loading || ui.videosLoadingMore, vm::loadMoreVideos, ui.error)
    )
}

@Composable
private fun rememberBigMod(key: String, modId: String, request: ModBrowseRequest, offlineMode: Boolean): BigCollectionSource {
    val vm: ModBrowseViewModel = viewModel(key = "tv:$key")
    val owner = rememberModContentOwner(modId, AppContainer.mods)
    LaunchedEffect(vm, owner) { if (owner != null) vm.show(request, owner) }
    val state = vm.shownTo(owner)
    return BigCollectionSource(
        BigCollectionContent(
            songs = state.songs,
            coverUrl = state.playlist?.coverUrl ?: state.album?.coverUrl,
            title = (state.playlist?.title ?: state.album?.title)?.ifBlank { null },
            loading = state.loading || state.request == null,
            error = state.error,
            total = maxOf(state.playlist?.songCount ?: state.album?.songCount ?: 0, state.songs.size)
        ),
        retry = vm::retry,
        more = BigMore(state.hasMore && !offlineMode, state.loading, vm::loadNext, state.error)
    )
}

@Composable
private fun rememberBigLocalArtist(name: String): BigCollectionSource {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val ready by repo.initializationReadyFlow.collectAsStateWithLifecycle()
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val content by produceState(BigCollectionContent(loading = true), playlists, ready, name, unknownArtist) {
        if (!ready) return@produceState
        val artist = withContext(Dispatchers.Default) { findLocalArtistSummary(playlists, localArtistStableKey(name), unknownArtist) }
        value = BigCollectionContent(artist?.songs.orEmpty())
    }
    return BigCollectionSource(content.copy(coverUrl = rememberSongDisplayCoverUrl(content.songs.firstOrNull())))
}

@Composable
private fun rememberBigRecent(): BigCollectionSource {
    val history by AppContainer.playHistoryRepo.historyFlow.collectAsStateWithLifecycle()
    val recent = rememberRecentSongs(history)
    return BigCollectionSource(
        BigCollectionContent(
            songs = recent.songs,
            coverUrl = rememberSongDisplayCoverUrl(recent.songs.firstOrNull()),
            loading = recent.songs.isEmpty() && history.isNotEmpty(),
            history = true
        )
    )
}
