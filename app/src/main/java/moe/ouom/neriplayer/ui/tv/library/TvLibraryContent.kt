package moe.ouom.neriplayer.ui.tv.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.artist.buildLocalArtistSummaries
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.youtube.api.auth.hasLoginCookies
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.local.displayArtist
import moe.ouom.neriplayer.ui.screen.local.displayTitle
import moe.ouom.neriplayer.ui.screen.local.localFolderDisplayName
import moe.ouom.neriplayer.ui.screen.local.rememberLocalSongsCoverUrl
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceLogin
import moe.ouom.neriplayer.ui.screen.mod.source.shownTo
import moe.ouom.neriplayer.ui.screen.playlist.rememberDisplayedLocalPlaylists
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.LibraryViewModel

@Composable
internal fun rememberTvLibraryContent(section: TvLibrarySection, offlineMode: Boolean): TvLibraryContent = when (val tab = section.tab) {
    null -> rememberTvModPlaylists(requireNotNull(section.mod))
    TvLibraryTab.Playlists -> rememberTvLocalPlaylists()
    TvLibraryTab.Albums, TvLibraryTab.Artists, TvLibraryTab.Folders -> rememberTvLocalLibrary(tab)
    TvLibraryTab.Netease, TvLibraryTab.YouTube, TvLibraryTab.Bilibili -> rememberTvPlatform(tab)
    TvLibraryTab.Server -> rememberTvServerAlbums(offlineMode)
}

@Composable
private fun songCount(count: Int): String? =
    if (count > 0) pluralStringResource(AppR.plurals.library_song_count, count, count) else null

@Composable
private fun rememberTvLocalPlaylists(): TvLibraryContent {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val stored by repo.playlists.collectAsStateWithLifecycle()
    val ready by repo.initializationReadyFlow.collectAsStateWithLifecycle()
    val playlists = rememberDisplayedLocalPlaylists(stored)
    val history by AppContainer.playHistoryRepo.historyFlow.collectAsStateWithLifecycle()
    val recentTitle = stringResource(CoreCommonR.string.library_recent_played)
    val recent = TvLibraryItem(TvCollection.Recent(recentTitle), songCount(history.size)) {
        rememberSongDisplayCoverUrl(remember(history) { history.firstOrNull()?.toSongItem() })
    }
    val items = playlists.map { playlist ->
        val title = SystemLocalPlaylists.displayName(playlist.id, playlist.name, context) ?: playlist.name
        TvLibraryItem(
            TvCollection.Local(playlist.id, title, playlist.customCoverUrl, playlist.songs.size), songCount(playlist.songs.size)
        ) { rememberPlaylistDisplayCoverUrl(playlist) }
    }
    return TvLibraryContent(listOf(recent) + items, loading = !ready)
}

@Composable
private fun rememberTvLocalLibrary(tab: TvLibraryTab): TvLibraryContent {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val snapshot by AppContainer.localLibraryRepo.snapshot.collectAsStateWithLifecycle()
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val entries by produceState<List<TvLocalEntry>?>(null, tab, snapshot, playlists, unknownArtist) {
        val library = snapshot ?: return@produceState
        value = withContext(Dispatchers.Default) {
            when (tab) {
                TvLibraryTab.Albums -> library.albums.map { album ->
                    TvLocalEntry("album:${album.key}", album.displayTitle(context), album.displayArtist(context), album.songs)
                }
                TvLibraryTab.Artists -> buildLocalArtistSummaries(playlists, context).map { artist ->
                    TvLocalEntry("artist:${artist.stableKey}", artist.name, null, artist.songs, artist = true)
                }
                else -> library.folders.folders.filter { it.songs.isNotEmpty() }.map { folder ->
                    TvLocalEntry("folder:${folder.path}", localFolderDisplayName(context, folder.path, folder.name), null, folder.songs)
                }
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        }
    }
    val items = entries?.map { entry ->
        val collection = if (entry.artist) TvCollection.LocalArtist(entry.title) else TvCollection.Songs(entry.key, entry.title, entry.songs)
        TvLibraryItem(collection, entry.subtitle?.ifBlank { null } ?: songCount(entry.songs.size)) {
            rememberLocalSongsCoverUrl(entry.key, entry.songs)
        }
    }
    return TvLibraryContent(items.orEmpty(), loading = items == null, canScan = true)
}

private class TvLocalEntry(val key: String, val title: String, val subtitle: String?, val songs: List<SongItem>, val artist: Boolean = false)

@Composable
private fun rememberTvPlatform(tab: TvLibraryTab): TvLibraryContent {
    val vm: LibraryViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return when (tab) {
        TvLibraryTab.Netease -> TvLibraryContent(
            items = ui.neteasePlaylists.map { TvLibraryItem(TvCollection.Netease(it), songCount(it.trackCount)) } +
                ui.neteaseAlbums.map { TvLibraryItem(TvCollection.NeteaseAlbum(it), stringResource(CoreCommonR.string.local_song_detail_album)) },
            loading = ui.neteaseRefreshing,
            error = ui.neteaseError,
            needsLogin = !ui.neteaseLoggedIn,
            retry = vm::refreshNeteaseLibrary
        )
        TvLibraryTab.YouTube -> {
            val signedIn by AppContainer.youtubeAuthRepo.authFlow.collectAsStateWithLifecycle()
            TvLibraryContent(
                items = ui.youtubeMusicPlaylists.map {
                    TvLibraryItem(TvCollection.YouTube(it), songCount(it.trackCount) ?: it.subtitle.ifBlank { null })
                },
                loading = ui.youtubeMusicRefreshing,
                error = ui.youtubeMusicError,
                needsLogin = !signedIn.hasLoginCookies(),
                retry = vm::refreshYouTubeMusicPlaylists
            )
        }
        else -> TvLibraryContent(
            items = ui.biliPlaylists.map { TvLibraryItem(TvCollection.Bili(it), songCount(it.count)) },
            loading = ui.biliRefreshing,
            error = ui.biliError,
            needsLogin = ui.biliAccountMid == null,
            retry = vm::refreshBilibili
        )
    }
}

@Composable
private fun rememberTvServerAlbums(offlineMode: Boolean): TvLibraryContent {
    val vm: ServerExploreViewModel = viewModel(key = "tv_server_library")
    LaunchedEffect(vm) { vm.setCategory(ServerLibraryCategory.ALBUMS) }
    DisposableEffect(vm, offlineMode) {
        vm.setContext(query = "", active = !offlineMode)
        onDispose { vm.setContext(query = "", active = false) }
    }
    val ui by vm.state.collectAsStateWithLifecycle()
    val sections = ui.sections
    return TvLibraryContent(
        items = sections.flatMap { section -> section.page.albums.map { TvLibraryItem(TvCollection.Server(it), it.artist.ifBlank { null }) } },
        loading = ui.accountsLoading || sections.any { it.loading },
        error = (ui.accountsError ?: sections.firstNotNullOfOrNull { it.error })?.let { stringResource(it) },
        retry = vm::retry,
        more = sections.more(offlineMode, vm::loadMore, vm::retry)
    )
}

@Composable
private fun rememberTvModPlaylists(source: ModSourceEntry): TvLibraryContent {
    val vm: ModBrowseViewModel = viewModel(key = "tv_mod_library:${source.id}")
    LaunchedEffect(vm, source.owner) { vm.show(ModBrowseRequest.Playlists(source.id), source.owner) }
    val state = vm.shownTo(source.owner)
    return TvLibraryContent(
        items = state.playlists.map { TvLibraryItem(TvCollection.ModList(it), songCount(it.songCount ?: 0) ?: it.creator.ifBlank { null }) },
        loading = state.loading || state.request == null,
        error = state.error?.asString(),
        needsLogin = source.login != ModSourceLogin.NotNeeded,
        retry = vm::retry
    )
}

/**
 * 几台服务器一起翻页，还有下一页的才去取，坏掉的那台不会拖住别的
 *
 * 别的都取完以后，没取到的才算失败，一页都没取到过的也在内。这时按重试只找它们，断在哪一页就从哪一页接着取
 */
internal fun List<ServerExploreSection>.more(
    offlineMode: Boolean, loadMore: (serverId: String) -> Unit, retry: (serverId: String) -> Unit
): TvMore {
    val (failed, working) = filter { it.page.hasMore || it.error != null }.partition { it.error != null }
    return TvMore(
        available = !offlineMode && (working.isNotEmpty() || failed.isNotEmpty()),
        loading = any { it.loading },
        load = { if (working.isNotEmpty()) working.forEach { loadMore(it.profile.id) } else failed.forEach { retry(it.profile.id) } },
        error = failed.firstOrNull()?.error?.takeIf { working.isEmpty() }?.let { UiText.Resource(it) }
    )
}

/** 上一次没取到时接着取那一页，模组页面自己不会从失败里继续 */
internal fun ModBrowseViewModel.loadNext() = if (state.value.error != null) retry() else loadMore()
