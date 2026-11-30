package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.server.resolveServerDisplaySongSections
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbumDiscovery
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.server.ServerAlbumRow
import moe.ouom.neriplayer.ui.screen.server.ServerArtistRow
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreState
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

internal fun serverExploreScrollContextKey(query: String, state: ServerExploreState): String =
    "${query.trim()}|${state.category.name}|${state.discovery.name}|${state.selectedProfileId.orEmpty()}"

internal fun shouldResetServerExploreScroll(
    previousContextKey: String?,
    currentContextKey: String
): Boolean = previousContextKey != null && previousContextKey != currentContextKey

@Composable
internal fun ServerExploreTab(
    query: String,
    active: Boolean,
    repo: LocalPlaylistRepository,
    favoriteSongLookup: FavoriteSongLookup,
    localPlaylistsReady: Boolean,
    snackbarHostState: androidx.compose.material3.SnackbarHostState,
    offlineMode: Boolean,
    listState: LazyListState,
    scrollContextKey: String? = null,
    onScrollContextKeyChange: (String?) -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit,
    onSongPlayPreservingQueue: (SongItem) -> Unit,
    onSongPlayNext: (SongItem) -> Unit,
    onSongAddToQueueEnd: (SongItem) -> Unit,
    onAlbumClick: (ServerAlbum) -> Unit,
    onArtistClick: (ServerArtist) -> Unit
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val playlists by repo.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val queue by PlayerManager.currentQueueFlow.collectAsStateWithLifecycle()
    val currentSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val resolveSongSections: suspend (Map<String, List<SongItem>>) -> Map<String, List<SongItem>> =
        remember(playlists, queue, currentSong) {
            { sections ->
                if (sections.values.all { it.isEmpty() }) {
                    sections
                } else {
                    withContext(Dispatchers.Default) {
                        resolveServerDisplaySongSections(
                            sections = sections,
                            savedSongs = playlists.flatMap { it.songs },
                            queuedSongs = queue,
                            currentSong = currentSong
                        )
                    }
                }
            }
        }
    ServerExploreContent(
        query = query,
        active = active,
        isFavoriteSong = favoriteSongLookup::contains,
        favoriteActionEnabled = localPlaylistsReady,
        songActions = { song, songs, index ->
            ExploreSongRowActions(
                onClick = { onSongClick(songs, index) },
                onPlayNow = { onSongPlayPreservingQueue(song) },
                onPlayNext = { onSongPlayNext(song) },
                onAddToQueueEnd = { onSongAddToQueueEnd(song) },
                onDownload = {
                    GlobalDownloadManager.startDownload(context, song)
                    scope.launch {
                        snackbarHostState.showNeriSnackbar(
                            composeResources.getString(CoreCommonR.string.download_starting, song.displayName())
                        )
                    }
                },
                onToggleFavorite = {
                    if (localPlaylistsReady) {
                        scope.launchLocalPlaylistMutation("toggleServerFavoriteFromExplore") {
                            val favorite = FavoritesPlaylist.firstOrNull(repo.playlists.value, context)
                                ?.songs?.any { FavoritesPlaylist.matchesSong(it, song) } == true
                            if (favorite) repo.removeFromFavorites(song) else repo.addToFavorites(song)
                        }
                    }
                },
                onCopyInfo = {
                    scope.launch {
                        val result = clipboard.copyPlainTextSafely("text", buildExploreSongInfo(song))
                        snackbarHostState.showNeriSnackbar(
                            composeResources.getString(exploreClipboardMessageRes(result))
                        )
                    }
                }
            )
        },
        onPlaySongs = onSongClick,
        onAlbumClick = onAlbumClick,
        onArtistClick = onArtistClick,
        offlineMode = offlineMode,
        listState = listState,
        scrollContextKey = scrollContextKey,
        onScrollContextKeyChange = onScrollContextKeyChange,
        resolveSongSections = resolveSongSections
    )
}

@Composable
internal fun ServerExploreContent(
    query: String,
    active: Boolean,
    isFavoriteSong: (SongItem) -> Boolean,
    favoriteActionEnabled: Boolean,
    songActions: (SongItem, List<SongItem>, Int) -> ExploreSongRowActions,
    onPlaySongs: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onAlbumClick: (ServerAlbum) -> Unit = {},
    onArtistClick: (ServerArtist) -> Unit = {},
    offlineMode: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    scrollContextKey: String? = null,
    onScrollContextKeyChange: (String?) -> Unit = {},
    resolveSongSections: suspend (Map<String, List<SongItem>>) -> Map<String, List<SongItem>> = { it },
    vm: ServerExploreViewModel = viewModel()
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val isRandomMix = state.query.isBlank() && state.discovery == ServerAlbumDiscovery.RANDOM
    val isAlbumGrid = state.query.isBlank() && !isRandomMix
    LaunchedEffect(vm, query, active) { vm.setContext(query, active) }
    DisposableEffect(vm) { onDispose { vm.setContext(query, false) } }
    val currentScrollContextKey = serverExploreScrollContextKey(query, state)
    var localScrollContextKey by remember { mutableStateOf(scrollContextKey) }
    val activeScrollContextKey = scrollContextKey ?: localScrollContextKey
    LaunchedEffect(currentScrollContextKey, activeScrollContextKey) {
        if (shouldResetServerExploreScroll(activeScrollContextKey, currentScrollContextKey)) {
            listState.scrollToItem(0)
        }
        if (activeScrollContextKey != currentScrollContextKey) {
            localScrollContextKey = currentScrollContextKey
            onScrollContextKeyChange(currentScrollContextKey)
        }
    }
    val sectionSongs = remember(state.sections) {
        state.sections.associate { it.profile.id to it.page.songs }
    }
    val displaySongsSnapshot by produceState<Pair<Map<String, List<SongItem>>, Map<String, List<SongItem>>>?>(
        initialValue = null,
        key1 = sectionSongs,
        key2 = resolveSongSections
    ) {
        val source = sectionSongs
        value = if (source.values.all { it.isEmpty() }) {
            source to source
        } else {
            source to resolveSongSections(source)
        }
    }
    val displaySongsByProfile = displaySongsSnapshot
        ?.takeIf { it.first == sectionSongs }
        ?.second
        ?: sectionSongs
    Column(Modifier.fillMaxSize().exploreCenteredMaxWidth(ExploreSearchContentMaxWidth)) {
        ServerExploreFilters(state, vm)
        if (state.accountsLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.accountsError?.let { error ->
            SearchLoadMoreErrorRow(stringResource(error), vm::reloadAccounts)
        }
        if (!state.accountsLoading && state.accountsError == null && state.sections.isEmpty()) {
            Text(stringResource(CoreCommonR.string.server_empty), Modifier.padding(24.dp))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val albumColumns = ((maxWidth - 32.dp + 12.dp) / 162.dp).toInt().coerceIn(2, 5)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalMiniPlayerHeight.current + 24.dp)
            ) {
                state.sections.filter { state.selectedProfileId == null || it.profile.id == state.selectedProfileId }
                    .forEach { section ->
                        val id = section.profile.id
                        if (state.sections.size > 1) {
                            item(key = "$id:header") {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(section.profile.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    if (!isRandomMix) {
                                        HapticTextButton(onClick = { vm.refresh(id) }, enabled = !section.loading) {
                                            Text(stringResource(CoreCommonR.string.server_refresh))
                                        }
                                    }
                                }
                            }
                        }
                        if (section.loading) item(key = "$id:loading") {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                        }
                        section.error?.let { error ->
                            item(key = "$id:error") { SearchLoadMoreErrorRow(stringResource(error)) { vm.retry(id) } }
                        }
                        val displaySongs = displaySongsByProfile[id].orEmpty()
                        if (isRandomMix && displaySongs.isNotEmpty()) {
                            item(key = "$id:random-header") {
                                ServerRandomPlaylistHeader(
                                    title = if (state.sections.size > 1) {
                                        "${section.profile.label} · ${stringResource(CoreCommonR.string.server_explore_random)}"
                                    } else {
                                        stringResource(CoreCommonR.string.server_explore_random)
                                    },
                                    songs = displaySongs,
                                    loading = section.loading,
                                    offlineMode = offlineMode,
                                    shuffleTestTag = "serverRandomShuffle:$id",
                                    onPlayAll = { onPlaySongs(displaySongs, 0) },
                                    onShuffle = { vm.refresh(id) }
                                )
                            }
                        }
                        itemsIndexed(displaySongs, key = { _, song -> "$id:song:${song.stableKey()}" }) { index, song ->
                            SongRow(
                                ExploreSongRowState(
                                    index = index + 1,
                                    song = song,
                                    isFavorite = isFavoriteSong(song),
                                    favoriteActionEnabled = favoriteActionEnabled,
                                    offlineMode = offlineMode
                                ),
                                songActions(song, displaySongs, index)
                            )
                        }
                        if (isAlbumGrid && section.page.albums.isNotEmpty()) {
                            itemsIndexed(
                                section.page.albums.chunked(albumColumns),
                                key = { rowIdx, row -> "$id:album-row:$rowIdx:${row.first().id}" }
                            ) { _, row ->
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    row.forEach { album ->
                                        ServerExploreAlbumCard(
                                            album = album,
                                            offlineMode = offlineMode,
                                            modifier = Modifier.weight(1f),
                                            onClick = { onAlbumClick(album) }
                                        )
                                    }
                                    repeat(albumColumns - row.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(section.page.albums, key = { "$id:album:${it.id}" }) { album ->
                                Row(Modifier.padding(horizontal = 16.dp)) {
                                    ServerAlbumRow(album, offlineMode = offlineMode) { onAlbumClick(album) }
                                }
                            }
                        }
                        items(section.page.artists, key = { "$id:artist:${it.id}" }) { artist ->
                            Row(Modifier.padding(horizontal = 16.dp)) {
                                ServerArtistRow(artist, offlineMode = offlineMode) { onArtistClick(artist) }
                            }
                        }
                        if (section.isEmptyResult()) {
                            item(key = "$id:empty") {
                                Column(
                                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        stringResource(CoreCommonR.string.search_no_result),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isRandomMix) {
                                        HapticTextButton(
                                            onClick = { vm.refresh(id) },
                                            enabled = !section.loading,
                                            modifier = Modifier.testTag("serverRandomEmptyShuffle:$id")
                                        ) {
                                            Text(stringResource(CoreCommonR.string.server_explore_shuffle))
                                        }
                                    }
                                }
                            }
                        }
                        if (section.page.hasMore && section.error == null) item(key = "$id:more") {
                            HapticTextButton(
                                onClick = { vm.loadMore(id) },
                                enabled = !section.loading,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            ) {
                                Text(stringResource(CoreCommonR.string.server_more))
                            }
                        }
                    }
            }
        }
    }
}

@Composable
private fun ServerRandomPlaylistHeader(
    title: String,
    songs: List<SongItem>,
    loading: Boolean,
    offlineMode: Boolean,
    shuffleTestTag: String,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = NeriDesign.tokens.cardShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ServerRandomPlaylistCover(songs = songs, offlineMode = offlineMode, modifier = Modifier.size(88.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(CoreCommonR.string.server_explore_random_desc, songs.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onPlayAll,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(CoreCommonR.string.player_play_all))
                    }
                    OutlinedButton(
                        onClick = onShuffle,
                        enabled = !loading,
                        modifier = Modifier.testTag(shuffleTestTag),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Outlined.Shuffle, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(CoreCommonR.string.server_explore_shuffle))
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerRandomPlaylistCover(
    songs: List<SongItem>,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val covers = songs.mapNotNull { it.coverUrl?.takeIf(String::isNotBlank) }.distinct().take(4)
    Surface(modifier = modifier, shape = NeriDesign.tokens.cardShape, color = MaterialTheme.colorScheme.surfaceVariant) {
        when {
            covers.size >= 4 -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    covers.take(2).forEach { url ->
                        AsyncImage(
                            model = offlineCachedImageRequest(context, url, offlineMode = offlineMode),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.weight(1f).fillMaxSize()
                        )
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    covers.drop(2).take(2).forEach { url ->
                        AsyncImage(
                            model = offlineCachedImageRequest(context, url, offlineMode = offlineMode),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.weight(1f).fillMaxSize()
                        )
                    }
                }
            }
            covers.isNotEmpty() -> AsyncImage(
                model = offlineCachedImageRequest(context, covers.first(), offlineMode = offlineMode),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            else -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Icon(Icons.Outlined.Album, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ServerExploreAlbumCard(
    album: ServerAlbum,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val songCountLabel = pluralStringResource(AppR.plurals.explore_song_count, album.songCount, album.songCount)
    val subtitle = listOf(album.artist, songCountLabel).filter { it.isNotBlank() }.joinToString(" · ")
    Column(modifier = modifier.clip(NeriDesign.tokens.cardShape).clickable(onClick = onClick)) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            shape = NeriDesign.tokens.cardShape,
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            if (album.coverUrl.isNullOrBlank()) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Icon(Icons.Outlined.Album, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                AsyncImage(
                    model = offlineCachedImageRequest(context, album.coverUrl, offlineMode = offlineMode),
                    contentDescription = album.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp, bottom = 2.dp)) {
            Text(album.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun ServerExploreSection.isEmptyResult(): Boolean =
    loaded && !loading && error == null && page.songs.isEmpty() && page.albums.isEmpty() && page.artists.isEmpty()

@Composable
private fun ServerExploreFilters(state: ServerExploreState, vm: ServerExploreViewModel) {
    val searchCategories = listOf(ServerLibraryCategory.SONGS, ServerLibraryCategory.ALBUMS, ServerLibraryCategory.ARTISTS)
    if (state.sections.size > 1) {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = state.selectedProfileId == null,
                    onClick = { vm.selectProfile(null) },
                    label = { Text(stringResource(CoreCommonR.string.server_explore_all)) },
                    shape = NeriDesign.tokens.chipShape
                )
            }
            items(state.sections, key = { it.profile.id }) { section ->
                FilterChip(
                    selected = state.selectedProfileId == section.profile.id,
                    onClick = { vm.selectProfile(section.profile.id) },
                    label = { Text(section.profile.label) },
                    shape = NeriDesign.tokens.chipShape
                )
            }
        }
    }
    LazyRow(
        modifier = Modifier.testTag("serverExploreModes"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.query.isBlank()) {
            items(ServerAlbumDiscovery.entries) { discovery ->
                FilterChip(
                    selected = state.discovery == discovery,
                    onClick = { vm.setDiscovery(discovery) },
                    label = { Text(stringResource(serverDiscoveryLabel(discovery))) },
                    shape = NeriDesign.tokens.chipShape
                )
            }
        } else {
            items(searchCategories) { category ->
                FilterChip(
                    selected = state.category == category,
                    onClick = { vm.setCategory(category) },
                    label = { Text(stringResource(serverSearchCategoryLabel(category))) },
                    shape = NeriDesign.tokens.chipShape
                )
            }
        }
        if (!(state.query.isBlank() && state.discovery == ServerAlbumDiscovery.RANDOM)) {
            item {
                HapticTextButton(onClick = vm::refresh, enabled = state.sections.isNotEmpty()) {
                    Text(stringResource(CoreCommonR.string.server_refresh))
                }
            }
        }
    }
    if (state.query.isBlank() && state.discovery in listOf(ServerAlbumDiscovery.RECENT, ServerAlbumDiscovery.FREQUENT)) {
        Text(
            stringResource(CoreCommonR.string.server_explore_history_note),
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun serverDiscoveryLabel(discovery: ServerAlbumDiscovery): Int = when (discovery) {
    ServerAlbumDiscovery.NEWEST -> CoreCommonR.string.server_explore_newest
    ServerAlbumDiscovery.RECENT -> CoreCommonR.string.server_explore_recent
    ServerAlbumDiscovery.FREQUENT -> CoreCommonR.string.server_explore_frequent
    ServerAlbumDiscovery.RANDOM -> CoreCommonR.string.server_explore_random
}

internal fun serverSearchCategoryLabel(category: ServerLibraryCategory): Int = when (category) {
    ServerLibraryCategory.SONGS -> CoreCommonR.string.server_tab_songs
    ServerLibraryCategory.ALBUMS -> CoreCommonR.string.server_tab_albums
    ServerLibraryCategory.ARTISTS -> CoreCommonR.string.server_tab_artists
}
