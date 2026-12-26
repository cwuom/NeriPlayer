package moe.ouom.neriplayer.ui.tv.collection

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
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadErrorText
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.history.rememberRecentSongs
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModContentOwner
import moe.ouom.neriplayer.ui.screen.mod.source.shownTo
import moe.ouom.neriplayer.ui.screen.playlist.rememberDisplayedLocalPlaylist
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.tv.library.loadNext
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
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

/** 歌单页要画的内容，不管它来自哪个平台 */
@Immutable
internal data class TvCollectionContent(
    val songs: List<SongItem> = emptyList(),
    val coverUrl: String? = null,
    val title: String? = null,
    val loading: Boolean = false,
    val error: UiText? = null,
    /** 歌单里实际有多少首；分页加载时比 [songs] 多 */
    val total: Int = songs.size,
    /** 只有 B 站的歌单有，播放前要看有没有分段 */
    val videos: List<BiliVideoItem>? = null
)

internal class TvCollectionSource(
    val content: TvCollectionContent,
    val retry: () -> Unit = {},
    val more: TvMore = TvMore(available = false, loading = false, load = {})
)

@Composable
internal fun rememberTvCollection(collection: TvCollection, offlineMode: Boolean): TvCollectionSource = when (collection) {
    is TvCollection.Netease, is TvCollection.NeteaseAlbum -> rememberTvNetease(collection, offlineMode)
    is TvCollection.YouTube -> rememberTvYouTube(collection.playlist, offlineMode)
    is TvCollection.Bili -> rememberTvBili(collection.playlist, offlineMode)
    is TvCollection.Local -> rememberTvLocal(collection.playlistId)
    is TvCollection.Server -> rememberTvServer(collection.album)
    is TvCollection.NeteaseArtist -> rememberTvNeteaseArtist(collection, offlineMode)
    is TvCollection.Podcast -> rememberTvPodcast(collection.radio, offlineMode)
    is TvCollection.BiliUploader -> rememberTvBiliUploader(collection, offlineMode)
    is TvCollection.ModList -> rememberTvMod(collection.key, collection.playlist.modId, ModBrowseRequest.Songs(collection.playlist), offlineMode)
    is TvCollection.ModRecord -> rememberTvMod(collection.key, collection.album.modId, ModBrowseRequest.Album(collection.album), offlineMode)
    is TvCollection.LocalArtist -> rememberTvLocalArtist(collection.title)
    is TvCollection.Recent -> rememberTvRecent()
    is TvCollection.Songs -> TvCollectionSource(TvCollectionContent(collection.songs, collection.coverUrl))
}

@Composable
private fun rememberTvNetease(collection: TvCollection, offlineMode: Boolean): TvCollectionSource {
    val vm: NeteaseCollectionDetailViewModel = viewModel()
    val owner = remember(collection.key) { Any() }
    DisposableEffect(vm, owner) {
        when (collection) {
            is TvCollection.Netease -> vm.startPlaylist(collection.playlist, offlineMode = offlineMode, owner = owner)
            is TvCollection.NeteaseAlbum -> vm.startAlbum(collection.album, offlineMode = offlineMode, owner = owner)
            else -> Unit
        }
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return TvCollectionSource(
        TvCollectionContent(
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
private fun rememberTvYouTube(playlist: YouTubeMusicPlaylist, offlineMode: Boolean): TvCollectionSource {
    val vm: YouTubeMusicPlaylistDetailViewModel = viewModel()
    val owner = remember(playlist.browseId) { Any() }
    DisposableEffect(vm, owner) {
        vm.start(playlist, offlineMode = offlineMode, owner = owner)
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return TvCollectionSource(
        TvCollectionContent(
            songs = ui.tracks,
            coverUrl = ui.playlist?.coverUrl?.ifBlank { null },
            title = ui.playlist?.title?.ifBlank { null },
            loading = ui.loading,
            error = ui.error?.let(::playlistLoadErrorText),
            total = maxOf(ui.playlist?.trackCount ?: 0, ui.tracks.size)
        ),
        retry = { vm.retry(owner = owner) }
    )
}

@Composable
private fun rememberTvBili(playlist: BiliPlaylist, offlineMode: Boolean): TvCollectionSource {
    val vm: BiliPlaylistDetailViewModel = viewModel()
    val owner = remember(playlist) { Any() }
    DisposableEffect(vm, owner) {
        vm.start(playlist, owner = owner, offlineMode = offlineMode)
        onDispose { vm.stop(owner) }
    }
    LaunchedEffect(vm, owner, offlineMode) { vm.updateOfflineMode(owner, offlineMode) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val songs = remember(ui.videos) { ui.videos.map(BiliVideoItem::toTvSong) }
    return TvCollectionSource(
        TvCollectionContent(
            songs = songs,
            coverUrl = ui.header?.coverUrl?.ifBlank { null },
            title = ui.header?.title,
            loading = ui.loading,
            error = ui.error?.let(::playlistLoadErrorText),
            total = maxOf(ui.header?.count ?: 0, songs.size),
            videos = ui.videos
        ),
        retry = vm::retry,
        more = TvMore(
            available = ui.hasMore && !offlineMode,
            loading = ui.loading || ui.loadingMore,
            load = { if (ui.error == null) vm.loadMoreVideos() else vm.retryMoreVideos() },
            error = ui.error?.let(::playlistLoadErrorText)
        )
    )
}

@Composable
private fun rememberTvPodcast(opened: NeteasePodcastRadio, offlineMode: Boolean): TvCollectionSource {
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
    return TvCollectionSource(
        TvCollectionContent(
            songs = songs,
            coverUrl = state.radio.coverUrl,
            title = state.radio.name,
            loading = programs.loading || !entered,
            error = programs.error,
            total = maxOf(state.radio.programCount, songs.size)
        ),
        retry = vm::retry,
        more = tvPodcastMore(programs, offlineMode, vm::loadMore, vm::retry)
    )
}

/** 没取到时播客那边会说没有下一页了，这里接着留住最后一行，按了从没取到的那一页重试 */
internal fun tvPodcastMore(programs: PodcastListState<*>, offline: Boolean, loadMore: () -> Unit, retry: () -> Unit): TvMore = TvMore(
    available = !offline && (programs.hasMore || programs.loading || programs.error != null),
    loading = programs.loading,
    load = if (programs.error != null) retry else loadMore,
    error = programs.error
)

/** 补全过的视频带着换上的歌名、歌手和封面 */
internal fun BiliVideoItem.toTvSong(): SongItem = AppContainer.onlineSongInfo.applyTo(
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
private fun rememberTvLocal(playlistId: Long): TvCollectionSource {
    val vm: LocalPlaylistDetailViewModel = viewModel()
    LaunchedEffect(vm, playlistId) { vm.start(playlistId) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    // 从另一个歌单切过来的头一帧，这里还是上一个歌单
    val stored = ui.playlist?.takeIf { it.id == playlistId }
    val shown = rememberDisplayedLocalPlaylist(stored)
    val preferences by YouTubeContentSettings.preferences.collectAsStateWithLifecycle()
    val songs = remember(shown, preferences) { preferences.visiblePlaylistSongs(shown?.songs.orEmpty()) }
    return TvCollectionSource(
        TvCollectionContent(
            songs = songs,
            coverUrl = rememberPlaylistDisplayCoverUrl(shown),
            title = shown?.name,
            loading = stored == null && !(ui.isResolved && ui.requestedPlaylistId == playlistId)
        )
    )
}

@Composable
private fun rememberTvServer(album: ServerAlbum): TvCollectionSource {
    val vm: ServerAlbumDetailViewModel = viewModel()
    LaunchedEffect(vm, album) { vm.start(album) }
    val ui by vm.state.collectAsStateWithLifecycle()
    val songs = ui.songs.takeIf { ui.album?.id == album.id }.orEmpty()
    return TvCollectionSource(
        TvCollectionContent(
            songs = songs,
            coverUrl = album.coverUrl,
            loading = ui.loading || ui.album?.id != album.id,
            error = ui.error?.let { UiText.Resource(it) },
            total = maxOf(album.songCount, songs.size)
        ),
        retry = vm::retry
    )
}

@Composable
private fun rememberTvNeteaseArtist(collection: TvCollection.NeteaseArtist, offlineMode: Boolean): TvCollectionSource {
    val vm: NeteaseArtistDetailViewModel = viewModel()
    LaunchedEffect(vm, collection.key) { vm.start(collection.artist) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return TvCollectionSource(
        TvCollectionContent(
            songs = ui.songs,
            coverUrl = collection.coverUrl ?: ui.songs.firstOrNull()?.coverUrl,
            loading = ui.loading,
            error = ui.error
        ),
        retry = vm::retry,
        more = TvMore(ui.songsHasMore && !offlineMode, ui.loading || ui.songsLoadingMore, vm::loadMoreSongs)
    )
}

@Composable
private fun rememberTvBiliUploader(collection: TvCollection.BiliUploader, offlineMode: Boolean): TvCollectionSource {
    val vm: BiliUploaderDetailViewModel = viewModel()
    LaunchedEffect(vm, collection.key) { vm.start(collection.uploader) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val videos = remember(ui.videos) { ui.videos.map(UploaderVideo::toBiliVideoItem) }
    return TvCollectionSource(
        TvCollectionContent(
            songs = remember(videos) { videos.map(BiliVideoItem::toTvSong) },
            loading = ui.loading,
            error = ui.error,
            videos = videos
        ),
        retry = vm::retry,
        more = TvMore(ui.videosHasMore && !offlineMode, ui.loading || ui.videosLoadingMore, vm::loadMoreVideos, ui.error)
    )
}

@Composable
private fun rememberTvMod(key: String, modId: String, request: ModBrowseRequest, offlineMode: Boolean): TvCollectionSource {
    val vm: ModBrowseViewModel = viewModel(key = "tv:$key")
    val owner = rememberModContentOwner(modId, AppContainer.mods)
    LaunchedEffect(vm, owner) { if (owner != null) vm.show(request, owner) }
    val state = vm.shownTo(owner)
    return TvCollectionSource(
        TvCollectionContent(
            songs = state.songs,
            coverUrl = state.playlist?.coverUrl ?: state.album?.coverUrl,
            title = (state.playlist?.title ?: state.album?.title)?.ifBlank { null },
            loading = state.loading || state.request == null,
            error = state.error,
            total = maxOf(state.playlist?.songCount ?: state.album?.songCount ?: 0, state.songs.size)
        ),
        retry = vm::retry,
        more = TvMore(state.hasMore && !offlineMode, state.loading, vm::loadNext, state.error)
    )
}

@Composable
private fun rememberTvLocalArtist(name: String): TvCollectionSource {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val ready by repo.initializationReadyFlow.collectAsStateWithLifecycle()
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val content by produceState(TvCollectionContent(loading = true), playlists, ready, name, unknownArtist) {
        if (!ready) return@produceState
        val artist = withContext(Dispatchers.Default) { findLocalArtistSummary(playlists, localArtistStableKey(name), unknownArtist) }
        value = TvCollectionContent(artist?.songs.orEmpty())
    }
    return TvCollectionSource(content.copy(coverUrl = rememberSongDisplayCoverUrl(content.songs.firstOrNull())))
}

@Composable
private fun rememberTvRecent(): TvCollectionSource {
    val history by AppContainer.playHistoryRepo.historyFlow.collectAsStateWithLifecycle()
    val recent = rememberRecentSongs(history)
    return TvCollectionSource(
        TvCollectionContent(
            songs = recent.songs,
            coverUrl = rememberSongDisplayCoverUrl(recent.songs.firstOrNull()),
            loading = recent.songs.isEmpty() && history.isNotEmpty()
        )
    )
}
