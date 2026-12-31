package moe.ouom.neriplayer.ui.screen.tab.explore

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbumDiscovery
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.mod.place.modClickable
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.server.ServerAlbumRow
import moe.ouom.neriplayer.ui.screen.server.ServerArtistRow
import moe.ouom.neriplayer.ui.screen.server.resolveServerDisplaySongSections
import moe.ouom.neriplayer.ui.screen.server.serverLibraryCategoryLabel
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreState
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

internal const val SERVER_EXPLORE_MODES_TAG = "serverExploreModes"
internal const val SERVER_EXPLORE_FILTER_TAG = "serverExploreFilter"
private val ServerExploreHorizontalPadding = 16.dp
private val ServerExploreAlbumSpacing = 12.dp
private val ServerExploreAlbumMinWidth = 150.dp

internal fun serverExploreScrollContextKey(query: String, state: ServerExploreState): String =
    "${query.trim()}|${state.category.name}|${state.discovery.name}|${state.selectedProfileId.orEmpty()}"

internal fun shouldResetServerExploreScroll(
    previousContextKey: String?,
    currentContextKey: String
): Boolean = previousContextKey != null && previousContextKey != currentContextKey

/** 只读账号存储，探索页首帧不必构造服务器仓库和浏览缓存 */
@Composable
internal fun rememberMusicServerSearchEnabled(
    accounts: SubsonicAccounts = AppContainer.subsonicAccounts
): Boolean {
    val profiles by accounts.profiles.collectAsStateWithLifecycle()
    LaunchedEffect(accounts) {
        // 读取失败时只隐藏入口，具体错误由服务器设置页展示
        try { accounts.load() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.fallback("ServerExplore", "Music server accounts unavailable, hiding server search", error) }
    }
    return remember(profiles) { profiles.any { it.enabled } }
}

@Composable
internal fun ServerExploreTab(
    query: String,
    active: Boolean,
    repo: LocalPlaylistRepository,
    favoriteSongLookup: FavoriteSongLookup,
    localPlaylistsReady: Boolean,
    songActionHandlers: ExploreSongActionHandlers,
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
            songActionHandlers.rowActions(
                song, { onSongClick(songs, index) }, onSongPlayPreservingQueue, onSongPlayNext, onSongAddToQueueEnd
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

/** 列表各分区共用的展示参数与回调，避免逐层传十几个参数 */
private class ServerExploreListScene(
    val state: ServerExploreState,
    val showHeaders: Boolean,
    val autoLoadMore: Boolean,
    val albumColumns: Int,
    val offlineMode: Boolean,
    val isFavoriteSong: (SongItem) -> Boolean,
    val favoriteActionEnabled: Boolean,
    val songActions: (SongItem, List<SongItem>, Int) -> ExploreSongRowActions,
    val onPlaySongs: (List<SongItem>, Int) -> Unit,
    val onAlbumClick: (ServerAlbum) -> Unit,
    val onArtistClick: (ServerArtist) -> Unit,
    val vm: ServerExploreViewModel
)

private val ServerExploreState.isRandomMix: Boolean
    get() = query.isBlank() && discovery == ServerAlbumDiscovery.RANDOM

private val ServerExploreState.isAlbumGrid: Boolean
    get() = query.isBlank() && discovery != ServerAlbumDiscovery.RANDOM

private val ServerExploreState.usesListeningHistory: Boolean
    get() = query.isBlank() &&
        (discovery == ServerAlbumDiscovery.RECENT || discovery == ServerAlbumDiscovery.FREQUENT)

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
    LaunchedEffect(vm, query, active) { vm.setContext(query, active) }
    DisposableEffect(vm) { onDispose { vm.setContext(query, false) } }
    val currentScrollContextKey = serverExploreScrollContextKey(query, state)
    var localScrollContextKey by remember { mutableStateOf(scrollContextKey) }
    val activeScrollContextKey = scrollContextKey ?: localScrollContextKey
    MiniPlayerRevealOnPageChange { currentScrollContextKey }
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
    val visibleSections = remember(state.sections, state.selectedProfileId) {
        state.sections.filter { state.selectedProfileId == null || it.profile.id == state.selectedProfileId }
    }
    Column(Modifier.exploreCenteredMaxWidth(ExploreSearchContentMaxWidth)) {
        ServerExploreControls(state, vm)
        ServerExploreRefreshIndicator(visible = state.accountsLoading || visibleSections.any { it.refreshing })
        state.accountsError?.let { error ->
            SearchLoadMoreErrorRow(stringResource(error), vm::reloadAccounts)
        }
        if (!state.accountsLoading && state.accountsError == null && state.sections.isEmpty()) {
            ServerExploreEmptyState(message = stringResource(CoreCommonR.string.server_empty))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val gridWidth = maxWidth - ServerExploreHorizontalPadding * 2 + ServerExploreAlbumSpacing
            val scene = ServerExploreListScene(
                state = state,
                showHeaders = state.sections.size > 1,
                // 多台服务器同屏时自动翻页会把后面的服务器越推越远，只在单个分区时自动加载
                autoLoadMore = visibleSections.size == 1,
                albumColumns = (gridWidth / (ServerExploreAlbumMinWidth + ServerExploreAlbumSpacing)).toInt().coerceIn(2, 5),
                offlineMode = offlineMode,
                isFavoriteSong = isFavoriteSong,
                favoriteActionEnabled = favoriteActionEnabled,
                songActions = songActions,
                onPlaySongs = onPlaySongs,
                onAlbumClick = onAlbumClick,
                onArtistClick = onArtistClick,
                vm = vm
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = LocalMiniPlayerHeight.current + 24.dp)
            ) {
                visibleSections.forEach { section ->
                    serverExploreSection(section, displaySongsByProfile[section.profile.id].orEmpty(), scene)
                }
            }
        }
    }
}

private fun LazyListScope.serverExploreSection(
    section: ServerExploreSection,
    songs: List<SongItem>,
    scene: ServerExploreListScene
) {
    val id = section.profile.id
    val state = scene.state
    // 翻页失败的提示留在列表末尾，用户此时正停在那里。failedMore 在翻页请求进行中也为 true，必须确认真的有错误
    val errorAtEnd = section.error != null && section.failedMore && section.hasContent
    if (scene.showHeaders) {
        item(key = "$id:header", contentType = "server:header") { ServerExploreSectionHeader(section.profile.label) }
    }
    if (!errorAtEnd) section.error?.let { error ->
        item(key = "$id:error", contentType = "server:error") {
            SearchLoadMoreErrorRow(stringResource(error)) { scene.vm.retry(id) }
        }
    }
    if (section.loading && !section.hasContent) {
        item(key = "$id:loading", contentType = "server:loading") { SearchLoadingMoreRow() }
    }
    if (state.isRandomMix && songs.isNotEmpty()) {
        item(key = "$id:random-header", contentType = "server:random-header") {
            ServerRandomMixHeader(
                songs = songs,
                loading = section.loading,
                offlineMode = scene.offlineMode,
                shuffleTestTag = "serverRandomShuffle:$id",
                onPlayAll = { scene.onPlaySongs(songs, playAllStartIndex(songs, shuffled = false)) },
                onShuffle = { scene.vm.refresh(id) }
            )
        }
    }
    itemsIndexed(
        items = songs,
        key = { _, song -> "$id:song:${song.stableKey()}" },
        contentType = { _, _ -> "server:song" }
    ) { index, song ->
        SongRow(
            ExploreSongRowState(
                index = index + 1,
                song = song,
                isFavorite = scene.isFavoriteSong(song),
                favoriteActionEnabled = scene.favoriteActionEnabled,
                offlineMode = scene.offlineMode,
                reserveCoverSlot = true
            ),
            scene.songActions(song, songs, index)
        )
    }
    if (state.isAlbumGrid) {
        itemsIndexed(
            items = section.page.albums.chunked(scene.albumColumns),
            key = { rowIndex, row -> "$id:album-row:$rowIndex:${row.first().id}" },
            contentType = { _, _ -> "server:album-row" }
        ) { _, row ->
            ServerExploreAlbumGridRow(row, scene.albumColumns, scene.offlineMode, scene.onAlbumClick)
        }
    } else {
        items(section.page.albums, key = { "$id:album:${it.id}" }, contentType = { "server:album" }) { album ->
            Box(Modifier.padding(horizontal = 8.dp)) {
                ServerAlbumRow(album, offlineMode = scene.offlineMode) { scene.onAlbumClick(album) }
            }
        }
    }
    items(section.page.artists, key = { "$id:artist:${it.id}" }, contentType = { "server:artist" }) { artist ->
        Box(Modifier.padding(horizontal = 8.dp)) {
            ServerArtistRow(artist, offlineMode = scene.offlineMode) { scene.onArtistClick(artist) }
        }
    }
    if (section.isEmptyResult) {
        item(key = "$id:empty", contentType = "server:empty") {
            ServerExploreEmptyState(
                message = stringResource(CoreCommonR.string.server_no_results),
                note = if (state.usesListeningHistory) stringResource(CoreCommonR.string.server_explore_history_note) else null,
                actionLabel = if (state.isRandomMix) stringResource(CoreCommonR.string.server_explore_shuffle) else null,
                actionEnabled = !section.loading,
                actionTestTag = "serverRandomEmptyShuffle:$id",
                onAction = { scene.vm.refresh(id) }
            )
        }
    }
    if (errorAtEnd) section.error?.let { error ->
        item(key = "$id:error", contentType = "server:error") {
            SearchLoadMoreErrorRow(stringResource(error)) { scene.vm.retry(id) }
        }
    } else if (section.page.hasMore && section.error == null) {
        item(key = "$id:more", contentType = "server:more") {
            ServerExploreMoreRow(
                auto = scene.autoLoadMore,
                active = state.active,
                loading = section.loading,
                loadingMore = section.loadingMore,
                offset = section.nextOffset,
                onLoadMore = { scene.vm.loadMore(id) }
            )
        }
    }
}

@Composable
private fun ServerExploreControls(state: ServerExploreState, vm: ServerExploreViewModel) {
    val chipListState = rememberLazyListState()
    val showStartFade by remember(chipListState) { derivedStateOf { chipListState.canScrollBackward } }
    val showEndFade by remember(chipListState) { derivedStateOf { chipListState.canScrollForward } }
    // 与其它来源的筛选条一致：有自定义背景时药丸保持半透明
    val translucent = LocalHasCustomBackground.current
    val selectedAlpha = if (translucent) 0.86f else 1f
    val unselectedAlpha = if (translucent) 0.74f else 1f
    val borderAlpha = if (translucent) 0.58f else 1f
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = ServerExploreHorizontalPadding, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(
            state = chipListState,
            modifier = Modifier
                .weight(1f)
                .testTag(SERVER_EXPLORE_MODES_TAG)
                .exploreHorizontalEdgeFade(showStartFade = showStartFade, showEndFade = showEndFade),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.query.isBlank()) {
                items(ServerAlbumDiscovery.entries, key = { it.name }) { discovery ->
                    ExploreTagChip(
                        label = stringResource(serverDiscoveryLabel(discovery)),
                        selected = state.discovery == discovery,
                        onClick = { vm.setDiscovery(discovery) },
                        selectedAlpha = selectedAlpha,
                        unselectedAlpha = unselectedAlpha,
                        borderAlpha = borderAlpha
                    )
                }
            } else {
                items(ServerExploreSearchCategories, key = { it.name }) { category ->
                    ExploreTagChip(
                        label = stringResource(serverSearchCategoryLabel(category)),
                        icon = serverSearchCategoryIcon(category),
                        selected = state.category == category,
                        onClick = { vm.setCategory(category) },
                        selectedAlpha = selectedAlpha,
                        unselectedAlpha = unselectedAlpha,
                        borderAlpha = borderAlpha
                    )
                }
            }
        }
        ServerExploreMenuButton(state, vm)
    }
}

/** 只有一台服务器时就是刷新按钮；多台时展开为服务器筛选菜单，刷新收在菜单末尾 */
@Composable
private fun ServerExploreMenuButton(state: ServerExploreState, vm: ServerExploreViewModel) {
    val colors = MaterialTheme.colorScheme
    if (state.sections.size <= 1) {
        HapticIconButton(onClick = vm::refresh, enabled = state.sections.isNotEmpty()) {
            Icon(Icons.Outlined.Refresh, stringResource(CoreCommonR.string.server_refresh), tint = colors.onSurfaceVariant)
        }
        return
    }
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    fun pick(action: () -> Unit) {
        context.performHapticFeedback()
        expanded = false
        action()
    }
    Box {
        HapticIconButton(onClick = { expanded = true }, modifier = Modifier.testTag(SERVER_EXPLORE_FILTER_TAG)) {
            Icon(
                Icons.Outlined.FilterList,
                stringResource(CoreCommonR.string.server_explore_filter),
                tint = if (state.selectedProfileId == null) colors.onSurfaceVariant else colors.primary
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ServerExploreScopeItem(
                label = stringResource(CoreCommonR.string.server_explore_all),
                selected = state.selectedProfileId == null,
                onClick = { pick { vm.selectProfile(null) } }
            )
            state.sections.forEach { section ->
                ServerExploreScopeItem(
                    label = section.profile.label,
                    selected = state.selectedProfileId == section.profile.id,
                    onClick = { pick { vm.selectProfile(section.profile.id) } }
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.server_refresh)) },
                trailingIcon = { Icon(Icons.Outlined.Refresh, null) },
                onClick = { pick(vm::refresh) }
            )
        }
    }
}

@Composable
private fun ServerExploreScopeItem(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        // 勾和刷新图标都放行尾，Clean 的毛玻璃菜单本来就把图标排在行尾，两种风格下文字都能对齐
        trailingIcon = if (selected) {
            { Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) }
        } else {
            null
        },
        onClick = onClick,
        modifier = Modifier.semantics { this.selected = selected }
    )
}

/** 固定占位，已有内容时刷新不会把列表顶下去 */
@Composable
private fun ServerExploreRefreshIndicator(visible: Boolean) {
    Box(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = ServerExploreHorizontalPadding)) {
        if (visible) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun ServerExploreSectionHeader(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ServerExploreHorizontalPadding, end = ServerExploreHorizontalPadding, top = 14.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Dns, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ServerExploreMoreRow(
    auto: Boolean,
    active: Boolean,
    loading: Boolean,
    loadingMore: Boolean,
    offset: Int,
    onLoadMore: () -> Unit
) {
    if (auto) {
        // 滚到末尾即加载；刷新结束后页码可能不变，所以 loading 也要参与重启
        // 切到别的来源会取消在途的翻页，这一行可能一直留在组合里，切回来时靠 active 重新发起
        LaunchedEffect(offset, loading, active) { if (active && !loading) onLoadMore() }
        SearchLoadingMoreRow()
    } else if (loadingMore) {
        SearchLoadingMoreRow()
    } else {
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), Alignment.Center) {
            HapticTextButton(onClick = onLoadMore, enabled = !loading) {
                Text(stringResource(CoreCommonR.string.server_more))
            }
        }
    }
}

@Composable
private fun ServerExploreEmptyState(
    message: String,
    note: String? = null,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    actionTestTag: String = "",
    onAction: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Outlined.Album, null, Modifier.size(40.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.6f))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
        }
        if (actionLabel != null) {
            HapticTextButton(onClick = onAction, enabled = actionEnabled, modifier = Modifier.testTag(actionTestTag)) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun ServerRandomMixHeader(
    songs: List<SongItem>,
    loading: Boolean,
    offlineMode: Boolean,
    shuffleTestTag: String,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ServerExploreHorizontalPadding, vertical = 8.dp),
        shape = NeriDesign.tokens.cardShape,
        color = colors.onSurface.copy(alpha = 0.05f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ServerRandomMixCover(songs = songs, offlineMode = offlineMode, modifier = Modifier.size(96.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(CoreCommonR.string.server_explore_random),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    HapticIconButton(
                        onClick = onShuffle,
                        enabled = !loading,
                        modifier = Modifier.size(40.dp).testTag(shuffleTestTag)
                    ) {
                        Icon(
                            Icons.Outlined.Autorenew,
                            stringResource(CoreCommonR.string.server_explore_shuffle),
                            tint = colors.onSurfaceVariant
                        )
                    }
                }
                Text(
                    stringResource(CoreCommonR.string.server_explore_random_desc, songs.size),
                    modifier = Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(10.dp))
                HapticButton(
                    onClick = onPlayAll,
                    modifier = Modifier.height(36.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 16.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(CoreCommonR.string.player_play_all), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ServerRandomMixCover(
    songs: List<SongItem>,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val covers = remember(songs) { songs.mapNotNull { it.coverUrl?.takeIf(String::isNotBlank) }.distinct().take(4) }
    Surface(modifier = modifier, shape = NeriDesign.tokens.coverLargeShape, color = MaterialTheme.colorScheme.surfaceVariant) {
        when {
            covers.size >= 4 -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                covers.chunked(2).forEach { pair ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        pair.forEach { url -> ServerExploreCoverImage(url, offlineMode, Modifier.weight(1f).fillMaxSize()) }
                    }
                }
            }
            covers.isNotEmpty() -> ServerExploreCoverImage(covers.first(), offlineMode, Modifier.fillMaxSize())
            else -> ServerExploreCoverPlaceholder(iconSize = 32.dp)
        }
    }
}

@Composable
private fun ServerExploreCoverImage(url: String, offlineMode: Boolean, modifier: Modifier, description: String? = null) {
    AsyncImage(
        model = offlineCachedImageRequest(LocalContext.current, url, offlineMode = offlineMode),
        contentDescription = description,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

@Composable
private fun ServerExploreCoverPlaceholder(iconSize: Dp) {
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        Icon(
            Icons.Outlined.Album,
            null,
            Modifier.size(iconSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun ServerExploreAlbumGridRow(
    albums: List<ServerAlbum>,
    columns: Int,
    offlineMode: Boolean,
    onAlbumClick: (ServerAlbum) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ServerExploreHorizontalPadding, vertical = ServerExploreAlbumSpacing / 2),
        horizontalArrangement = Arrangement.spacedBy(ServerExploreAlbumSpacing)
    ) {
        albums.forEach { album ->
            ServerExploreAlbumCard(
                album = album,
                offlineMode = offlineMode,
                modifier = Modifier.weight(1f),
                onClick = { onAlbumClick(album) }
            )
        }
        repeat(columns - albums.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** 与网易云、YouTube Music 的探索卡片同一套圆角和文字层级 */
@Composable
private fun ServerExploreAlbumCard(
    album: ServerAlbum,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val shape = neriRoundedShape(12.dp)
    val songCountLabel = pluralStringResource(AppR.plurals.explore_song_count, album.songCount, album.songCount)
    val subtitle = listOf(album.artist, songCountLabel).filter { it.isNotBlank() }.joinToString(" · ")
    Column(
        modifier = modifier.clip(shape).modClickable({ album.modSubject() }) {
            context.performHapticFeedback()
            onClick()
        }
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            val coverUrl = album.coverUrl
            if (coverUrl.isNullOrBlank()) {
                ServerExploreCoverPlaceholder(iconSize = 40.dp)
            } else {
                ServerExploreCoverImage(coverUrl, offlineMode, Modifier.fillMaxSize(), description = album.name)
            }
        }
        Column(Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp, bottom = 4.dp)) {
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

private val ServerExploreSearchCategories =
    listOf(ServerLibraryCategory.SONGS, ServerLibraryCategory.ALBUMS, ServerLibraryCategory.ARTISTS)

internal fun serverDiscoveryLabel(discovery: ServerAlbumDiscovery): Int = when (discovery) {
    ServerAlbumDiscovery.NEWEST -> CoreCommonR.string.server_explore_newest
    ServerAlbumDiscovery.RECENT -> CoreCommonR.string.server_explore_recent
    ServerAlbumDiscovery.FREQUENT -> CoreCommonR.string.server_explore_frequent
    ServerAlbumDiscovery.HIGHEST -> CoreCommonR.string.server_explore_highest
    ServerAlbumDiscovery.RANDOM -> CoreCommonR.string.server_explore_random
}

internal fun serverSearchCategoryLabel(category: ServerLibraryCategory): Int = serverLibraryCategoryLabel(category)

private fun serverSearchCategoryIcon(category: ServerLibraryCategory): ImageVector = when (category) {
    ServerLibraryCategory.SONGS -> Icons.Outlined.MusicNote
    ServerLibraryCategory.ALBUMS -> Icons.Outlined.Album
    ServerLibraryCategory.ARTISTS -> Icons.Filled.AccountCircle
    ServerLibraryCategory.PLAYLISTS -> Icons.AutoMirrored.Outlined.QueueMusic
    ServerLibraryCategory.GENRES -> Icons.Outlined.LibraryMusic
    ServerLibraryCategory.RADIO -> Icons.Outlined.Radio
    ServerLibraryCategory.FAVORITES, ServerLibraryCategory.FAVORITE_ALBUMS,
    ServerLibraryCategory.FAVORITE_ARTISTS -> Icons.Outlined.FavoriteBorder
}
