package moe.ouom.neriplayer.ui.bigscreen.library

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
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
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
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.ServerPlaylistSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerPlaylistsViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.LibraryViewModel

@Composable
internal fun rememberBigLibraryContent(section: BigLibrarySection, offlineMode: Boolean): BigLibraryContent = when (val tab = section.tab) {
    null -> rememberBigModPlaylists(requireNotNull(section.mod))
    BigLibraryTab.Playlists -> rememberBigLocalPlaylists()
    BigLibraryTab.Albums, BigLibraryTab.Artists, BigLibraryTab.Folders -> rememberBigLocalLibrary(tab)
    BigLibraryTab.Netease, BigLibraryTab.YouTube, BigLibraryTab.Bilibili -> rememberBigPlatform(tab)
    BigLibraryTab.Server -> rememberBigServerLibrary(offlineMode)
}

@Composable
private fun songCount(count: Int): String? =
    if (count > 0) pluralStringResource(AppR.plurals.library_song_count, count, count) else null

@Composable
private fun rememberBigLocalPlaylists(): BigLibraryContent {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val stored by repo.playlists.collectAsStateWithLifecycle()
    val ready by repo.initializationReadyFlow.collectAsStateWithLifecycle()
    val playlists = rememberDisplayedLocalPlaylists(stored)
    val history by AppContainer.playHistoryRepo.historyFlow.collectAsStateWithLifecycle()
    val recentTitle = stringResource(CoreCommonR.string.library_recent_played)
    val recent = BigLibraryItem(BigCollection.Recent(recentTitle), songCount(history.size)) {
        rememberSongDisplayCoverUrl(remember(history) { history.firstOrNull()?.toSongItem() })
    }
    val items = playlists.map { playlist ->
        val title = SystemLocalPlaylists.displayName(playlist.id, playlist.name, context) ?: playlist.name
        BigLibraryItem(
            BigCollection.Local(playlist.id, title, playlist.customCoverUrl, playlist.songs.size), songCount(playlist.songs.size)
        ) { rememberPlaylistDisplayCoverUrl(playlist) }
    }
    return BigLibraryContent(listOf(recent) + items, loading = !ready)
}

@Composable
private fun rememberBigLocalLibrary(tab: BigLibraryTab): BigLibraryContent {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val snapshot by AppContainer.localLibraryRepo.snapshot.collectAsStateWithLifecycle()
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val entries by produceState<List<BigLocalEntry>?>(null, tab, snapshot, playlists, unknownArtist) {
        val library = snapshot ?: return@produceState
        value = withContext(Dispatchers.Default) {
            when (tab) {
                BigLibraryTab.Albums -> library.albums.map { album ->
                    BigLocalEntry("album:${album.key}", album.displayTitle(context), album.displayArtist(context), album.songs)
                }
                BigLibraryTab.Artists -> buildLocalArtistSummaries(playlists, context).map { artist ->
                    BigLocalEntry("artist:${artist.stableKey}", artist.name, null, artist.songs, artist = true)
                }
                else -> library.folders.folders.filter { it.songs.isNotEmpty() }.map { folder ->
                    BigLocalEntry("folder:${folder.path}", localFolderDisplayName(context, folder.path, folder.name), null, folder.songs)
                }
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        }
    }
    val items = entries?.map { entry ->
        val collection = if (entry.artist) BigCollection.LocalArtist(entry.title) else BigCollection.Songs(entry.key, entry.title, entry.songs)
        BigLibraryItem(collection, entry.subtitle?.ifBlank { null } ?: songCount(entry.songs.size)) {
            rememberLocalSongsCoverUrl(entry.key, entry.songs)
        }
    }
    return BigLibraryContent(items.orEmpty(), loading = items == null, canScan = true)
}

private class BigLocalEntry(val key: String, val title: String, val subtitle: String?, val songs: List<SongItem>, val artist: Boolean = false)

@Composable
private fun rememberBigPlatform(tab: BigLibraryTab): BigLibraryContent {
    val vm: LibraryViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    return when (tab) {
        BigLibraryTab.Netease -> BigLibraryContent(
            items = ui.neteasePlaylists.map { BigLibraryItem(BigCollection.Netease(it), songCount(it.trackCount)) } +
                ui.neteaseAlbums.map { BigLibraryItem(BigCollection.NeteaseAlbum(it), stringResource(CoreCommonR.string.local_song_detail_album)) },
            loading = ui.neteaseRefreshing,
            error = ui.neteaseError,
            needsLogin = !ui.neteaseLoggedIn,
            retry = vm::refreshNeteaseLibrary
        )
        BigLibraryTab.YouTube -> {
            val signedIn by AppContainer.youtubeAuthRepo.authFlow.collectAsStateWithLifecycle()
            BigLibraryContent(
                items = ui.youtubeMusicPlaylists.map {
                    BigLibraryItem(BigCollection.YouTube(it), songCount(it.trackCount) ?: it.subtitle.ifBlank { null })
                },
                loading = ui.youtubeMusicRefreshing,
                error = ui.youtubeMusicError,
                needsLogin = !signedIn.hasLoginCookies(),
                retry = vm::refreshYouTubeMusicPlaylists
            )
        }
        else -> BigLibraryContent(
            items = ui.biliPlaylists.map { BigLibraryItem(BigCollection.Bili(it), songCount(it.count)) },
            loading = ui.biliRefreshing,
            error = ui.biliError,
            needsLogin = ui.biliAccountMid == null,
            retry = vm::refreshBilibili
        )
    }
}

/** 歌单一次取完，排在一页页往后取的专辑前面 */
@Composable
private fun rememberBigServerLibrary(offlineMode: Boolean): BigLibraryContent {
    val vm: ServerExploreViewModel = viewModel(key = "big_server_library")
    val playlistsVm: ServerPlaylistsViewModel = viewModel()
    LaunchedEffect(vm) { vm.setCategory(ServerLibraryCategory.ALBUMS) }
    DisposableEffect(vm, offlineMode) {
        vm.setContext(query = "", active = !offlineMode)
        onDispose { vm.setContext(query = "", active = false) }
    }
    LaunchedEffect(playlistsVm, offlineMode) { playlistsVm.show(offlineMode) }
    val ui by vm.state.collectAsStateWithLifecycle()
    val playlists by playlistsVm.sections.collectAsStateWithLifecycle()
    val sections = ui.sections
    return BigLibraryContent(
        items = playlists.flatMap { server -> server.playlists.map { BigLibraryItem(BigCollection.Server(it), songCount(it.songCount)) } } +
            sections.flatMap { section -> section.page.albums.map { BigLibraryItem(BigCollection.Server(it), it.artist.ifBlank { null }) } },
        loading = ui.accountsLoading || sections.any { it.loading } || playlists.any { it.loading },
        error = (ui.accountsError ?: sections.firstNotNullOfOrNull { it.error } ?: playlists.firstNotNullOfOrNull { it.error })?.let { stringResource(it) },
        retry = {
            vm.retry()
            playlistsVm.retry()
        },
        more = sections.more(offlineMode, vm::loadMore, vm::retry).withPlaylists(playlists, offlineMode, playlistsVm::retry)
    )
}

@Composable
private fun rememberBigModPlaylists(source: ModSourceEntry): BigLibraryContent {
    val vm: ModBrowseViewModel = viewModel(key = "big_mod_library:${source.id}")
    LaunchedEffect(vm, source.owner) { vm.show(ModBrowseRequest.Playlists(source.id), source.owner) }
    val state = vm.shownTo(source.owner)
    return BigLibraryContent(
        items = state.playlists.map { BigLibraryItem(BigCollection.ModList(it), songCount(it.songCount ?: 0) ?: it.creator.ifBlank { null }) },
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
): BigMore {
    val (failed, working) = filter { it.page.hasMore || it.error != null }.partition { it.error != null }
    return BigMore(
        available = !offlineMode && (working.isNotEmpty() || failed.isNotEmpty()),
        loading = any { it.loading },
        load = { if (working.isNotEmpty()) working.forEach { loadMore(it.profile.id) } else failed.forEach { retry(it.profile.id) } },
        error = failed.firstOrNull()?.error?.takeIf { working.isEmpty() }?.let { UiText.Resource(it) }
    )
}

/** 没取到的歌单也等专辑都取完再算失败，按重试时和没取到的专辑一起再取 */
internal fun BigMore.withPlaylists(servers: List<ServerPlaylistSection>, offlineMode: Boolean, retry: () -> Unit): BigMore {
    val failure = servers.firstNotNullOfOrNull { it.error }
    val retrying = servers.any { it.loading }
    if (offlineMode || (failure == null && !retrying) || (available && error == null)) return this
    return BigMore(
        available = true,
        loading = loading || retrying,
        load = {
            if (available) load()
            retry()
        },
        error = error ?: failure?.let { UiText.Resource(it) }
    )
}

/** 上一次没取到时接着取那一页，模组页面自己不会从失败里继续 */
internal fun ModBrowseViewModel.loadNext() = if (state.value.error != null) retry() else loadMore()
