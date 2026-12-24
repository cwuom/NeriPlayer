package moe.ouom.neriplayer.ui.screen.tab.library

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.library/LibraryScreen
 * Created: 2025/8/8
 */

import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import androidx.compose.runtime.CompositionLocalProvider
import moe.ouom.neriplayer.ui.region.rememberInternationalSetting
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import android.content.Context
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.common.keepPagerOnTabAcrossReorder
import moe.ouom.neriplayer.ui.component.navigation.NeriLargeTopAppBar
import moe.ouom.neriplayer.ui.component.navigation.useCompactHeader
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.PlaybackStatsHotPlaylistPreview
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.stats.hotPlaybackStatsQuery
import moe.ouom.neriplayer.ui.screen.history.stats.StatsQueryDay
import moe.ouom.neriplayer.ui.screen.mod.page.ModBarButtons
import moe.ouom.neriplayer.ui.screen.mod.source.ModLibraryTab
import moe.ouom.neriplayer.ui.screen.history.stats.rememberStatsQueryDay
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistDeleteResultGlobally
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.screen.podcast.NeteasePodcastDiscoverScreen
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.playlist.biliWatchLaterPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.LibraryViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardColumn
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardPlaces
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModTabStates

internal const val NETEASE_CATEGORY_PLAYLIST = 0
internal const val NETEASE_CATEGORY_ALBUM = 1
internal const val NETEASE_CATEGORY_PODCAST = 2
internal const val FAVORITE_CATEGORY_PLAYLIST = 0
internal const val FAVORITE_CATEGORY_ARTIST = 1
internal const val FAVORITE_CATEGORY_HOT = 2
internal const val LOCAL_CATEGORY_PLAYLIST = 0
internal const val LOCAL_CATEGORY_ARTIST = 1
internal const val LIBRARY_UI_PREFS = "library_ui_preferences"
internal const val KEY_LOCAL_ARTIST_SORT_MODE = "local_artist_sort_mode"
internal val LibraryPrimaryTabShape = RoundedCornerShape(20.dp)

internal val HotPlaylistPeriods = listOf(
    PlaybackStatsPeriod.WEEK,
    PlaybackStatsPeriod.MONTH
)

internal fun hotPlaylistTitleResId(period: PlaybackStatsPeriod): Int = when (period) {
    PlaybackStatsPeriod.MONTH -> CoreCommonR.string.library_hot_playlist_month
    else -> CoreCommonR.string.library_hot_playlist_week
}

internal enum class LocalArtistSortMode {
    SONG_COUNT,
    RECENT_ADDED,
    NAME
}

internal fun resolveLocalArtistSortMode(storageValue: String?): LocalArtistSortMode {
    return LocalArtistSortMode.entries.firstOrNull { it.name == storageValue }
        ?: LocalArtistSortMode.SONG_COUNT
}

internal fun localArtistSortModeStorageValue(sortMode: LocalArtistSortMode): String {
    return sortMode.name
}

internal fun readLocalArtistSortMode(context: Context): LocalArtistSortMode {
    val prefs = context.getSharedPreferences(LIBRARY_UI_PREFS, Context.MODE_PRIVATE)
    return resolveLocalArtistSortMode(prefs.getString(KEY_LOCAL_ARTIST_SORT_MODE, null))
}

internal fun persistLocalArtistSortMode(context: Context, sortMode: LocalArtistSortMode) {
    context.getSharedPreferences(LIBRARY_UI_PREFS, Context.MODE_PRIVATE)
        .edit {
            putString(KEY_LOCAL_ARTIST_SORT_MODE, localArtistSortModeStorageValue(sortMode))
        }
}

@Composable
internal fun rememberHotPlaylists(
    retry: Int = 0,
    queryDay: StatsQueryDay = rememberStatsQueryDay().value,
    repository: PlaybackStatsRepository? = null
): Result<List<PlaybackStatsHotPlaylistPreview>>? {
    val hotPlaylists by produceState<Result<List<PlaybackStatsHotPlaylistPreview>>?>(
        initialValue = null, key1 = retry, key2 = queryDay.key, key3 = repository
    ) {
        value = null
        val statsRepository = repository ?: withContext(Dispatchers.IO) { AppContainer.playbackStatsRepo }
        statsRepository.revisionFlow.catch { error ->
            if (error is CancellationException) throw error
            value = Result.failure(error)
        }.collectLatest {
            value = try {
                Result.success(HotPlaylistPeriods.map { period ->
                    val query = hotPlaybackStatsQuery(period, queryDay.nowMillis)
                    PlaybackStatsHotPlaylistPreview(period, statsRepository.readPage(query, pageSize = 4).tracks, statsRepository.readSummary(query))
                })
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            }
        }
    }
    return hotPlaylists
}

/**
 * 点标签：先告诉宿主再走动画。动画途中标签顺序变了，或者还没读全的标签这时才出现，
 * 都要靠宿主记着的标签找回来，等停下来再说就晚了，会回到原来的标签。
 */
internal fun LibraryTabOrder.open(
    index: Int,
    pagerState: PagerState,
    scope: CoroutineScope,
    onTabChange: (LibraryTab) -> Unit
) {
    onTabChange(tabs[index])
    scope.launch { pagerState.animateScrollToPage(index) }
}

/**
 * 进入页面、标签顺序变化时让分页停在选中的标签上，并把用户切到的标签回报给宿主。
 * 只回报停下来的那一页：点较远的标签时会依次经过中间的页，它们不是用户的选择。
 * [initialTab] 平时变化都来自这里的回报或 [open]，分页已经在路上，不能再挪，否则会打断动画。
 * 顺序刚变化时分页还停在旧下标，那一轮不回报，否则会把旧下标上的别的标签当成用户选择；
 * 分页挪到原标签后页码变化会再触发一次回报。原来的标签没有了就打开第一个。
 * 标签由好几处的设置合成，读齐之前找不到不等于没有了，默认的顺序也不一定是用户的，这时既不挪也不回报，
 * 否则从模组的歌单返回会落到第一个标签。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryPagerTabSync(
    pagerState: PagerState,
    tabOrder: LibraryTabOrder,
    initialTab: LibraryTab?,
    onTabChange: (LibraryTab) -> Unit
) {
    val orderedTabs = tabOrder.tabs
    val missing = initialTab != null && initialTab.asVisibleLibraryTab() !in orderedTabs
    val waiting = !tabOrder.loaded && (missing || initialTab == null)
    LaunchedEffect(orderedTabs, waiting) {
        if (waiting) return@LaunchedEffect
        val targetPage = libraryTabPageOf(orderedTabs, initialTab)
        if (pagerState.currentPage != targetPage) {
            pagerState.scrollToPage(targetPage)
        }
    }
    // 还在等的时候自己滑到了别处，就留在那里
    val choose by rememberUpdatedState { page: Int -> orderedTabs.getOrNull(page)?.let(onTabChange) }
    LaunchedEffect(pagerState, waiting) {
        if (!waiting) return@LaunchedEffect
        pagerState.interactionSource.interactions.first { it is DragInteraction.Start }
        choose(snapshotFlow { pagerState.settledPage }.drop(1).first())
    }
    // 停回原来那一页也要回报：点标签时宿主已经先记下了目标，动画却可能被手指拉回来
    val restingPage = if (pagerState.isScrollInProgress) null else pagerState.currentPage
    var reportedTabs by remember { mutableStateOf<List<LibraryTab>?>(null) }
    LaunchedEffect(restingPage, orderedTabs, waiting, missing) {
        if (waiting) return@LaunchedEffect
        val moved = reportedTabs != orderedTabs
        reportedTabs = orderedTabs
        // 不能等页码变化：分页可能本来就在第一页，宿主会一直记着已经没有的标签，它再出现时就把用户拉走
        if (missing) onTabChange(orderedTabs.first())
        if (missing || moved && initialTab != null) return@LaunchedEffect
        val restingTab = restingPage?.let(orderedTabs::getOrNull) ?: return@LaunchedEffect
        if (restingTab != initialTab) {
            onTabChange(restingTab)
        }
    }
}

internal fun libraryTabPageOf(orderedTabs: List<LibraryTab>, tab: LibraryTab?): Int {
    if (tab == null) return 0
    return orderedTabs.indexOf(tab.asVisibleLibraryTab()).takeIf { it >= 0 } ?: 0
}

internal fun LibraryTab.asVisibleLibraryTab(): LibraryTab {
    return if (this == LibraryTab.NETEASEALBUM) LibraryTab.NETEASE else this
}

internal fun LibraryTab?.isRefreshable(): Boolean {
    return when (this?.asVisibleLibraryTab()) {
        LibraryTab.BILI,
        LibraryTab.YTMUSIC,
        LibraryTab.NETEASE -> true
        else -> false
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    // null 表示还没选过标签，进入时打开排序后的第一个
    initialTab: LibraryTab? = null,
    onTabChange: (LibraryTab) -> Unit = {},
    localListState: LazyListState,
    favoriteListState: LazyListState,
    neteaseAlbumState: LazyListState,
    neteaseListState: LazyListState,
    podcastListState: LazyListState,
    youtubeMusicListState: LazyListState,
    biliListState: LazyListState,
    qqMusicListState: LazyListState,
    topAppBarState: TopAppBarState,
    onLocalPlaylistClick: (LocalPlaylist) -> Unit = {},
    onServerAlbumClick: (ServerAlbum) -> Unit = {},
    onServerArtistClick: (ServerArtist) -> Unit = {},
    onLocalArtistClick: (LocalArtistSummary) -> Unit = {},
    onHotPlaylistClick: (PlaybackStatsPeriod) -> Unit = {},
    onNeteasePlaylistClick: (PlaylistSummary) -> Unit = {},
    onNeteaseAlbumClick: (AlbumSummary) -> Unit = {},
    onNeteasePodcastClick: (NeteasePodcastRadio) -> Unit = {},
    onNeteasePodcastDiscoverClick: () -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onNeteaseCloudClick: () -> Unit = {},
    onNeteaseArtistClick: (NeteaseArtistSummary) -> Unit = {},
    onBiliUploaderClick: (BiliUploaderSummary) -> Unit = {},
    onYouTubeMusicCreatorClick: (YouTubeMusicCreatorSummary) -> Unit = {},
    onYouTubeMusicPlaylistClick: (YouTubeMusicPlaylist) -> Unit = {},
    onBiliPlaylistClick: (BiliPlaylist) -> Unit = {},
    onBiliWatchLaterClick: (BiliPlaylist) -> Unit = {},
    onOpenRecent: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    offlineMode: Boolean = false,
    reselectRequests: MainTabReselectRequests? = null
) {
    val vm: LibraryViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val contentPreferences by YouTubeContentSettings.preferences.collectAsStateWithLifecycle()
    val localPlaylists = remember(ui.localPlaylists, contentPreferences.hideExplicit, contentPreferences.hideMusicVideos) {
        ui.localPlaylists.map { playlist ->
            val visible = contentPreferences.visiblePlaylistSongs(playlist.songs)
            if (visible.size == playlist.songs.size) playlist else playlist.copy(songs = visible.toMutableList())
        }
    }
    val context = LocalContext.current
    val defaultPlaylistName = stringResource(CoreCommonR.string.library_create_playlist_default)
    val watchLaterTitle = stringResource(CoreCommonR.string.library_bili_watch_later)
    val localPlaylistRepo = remember(context) {
        LocalPlaylistRepository.getInstance(context)
    }
    val tabOrder = rememberLibraryTabOrder(rememberInternationalSetting())
    val orderedTabs = tabOrder.tabs
    val initialPage = remember(orderedTabs, initialTab) { libraryTabPageOf(orderedTabs, initialTab) }

    val pagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { orderedTabs.size }
    )
    val shownTab = keepPagerOnTabAcrossReorder(pagerState, orderedTabs, holdTab = initialTab != null)
    var selectedNeteaseCategory by rememberSaveable {
        mutableIntStateOf(NETEASE_CATEGORY_PLAYLIST)
    }
    val pullGate = remember { LibraryPullGate() }
    var serverListState by remember { mutableStateOf<LazyListState?>(null) }
    val modTabs = rememberModTabStates()
    // 顶部栏折叠判定和重复点击回顶共用同一份「当前列表」
    fun activeListState(): LazyListState? = when (val tab = orderedTabs.getOrNull(pagerState.currentPage)) {
        LibraryTab.LOCAL -> localListState
        LibraryTab.FAVORITE -> favoriteListState
        LibraryTab.NETEASE,
        LibraryTab.NETEASEALBUM -> if (selectedNeteaseCategory == NETEASE_CATEGORY_ALBUM) {
            neteaseAlbumState
        } else {
            neteaseListState
        }
        LibraryTab.PODCAST -> podcastListState
        LibraryTab.YTMUSIC -> youtubeMusicListState
        LibraryTab.BILI -> biliListState
        LibraryTab.QQMUSIC -> qqMusicListState
        is LibraryTab.Mod -> modTabs.of(tab.tab).list
        LibraryTab.MY_MUSIC -> serverListState
        null -> null
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = topAppBarState,
        // follow the finger and stay put; a release snap reads as an unwanted bounce
        snapAnimationSpec = null,
        canScroll = {
            // an active pull owns the upward drag so it can be pushed back and cancelled
            if (pullGate.pulling) return@exitUntilCollapsedScrollBehavior false
            val activeListState = activeListState()
            shouldAllowCollapsingTopAppBar(
                canScrollForward = activeListState?.canScrollForward == true,
                canScrollBackward = activeListState?.canScrollBackward == true,
                collapsedFraction = topAppBarState.collapsedFraction
            )
        }
    )
    val scrollLibraryToTop: suspend () -> Unit = {
        scrollMainTabToTop(topAppBarState) { activeListState()?.scrollToTopForReselect() }
    }
    MainTabReselectEffect(reselectRequests, scrollLibraryToTop)
    val scope = rememberCoroutineScope()
    val windowWidthDp = currentWindowWidthDp()
    val isTabletLayout = windowWidthDp >= 720.dp
    val pageHorizontalPadding = if (isTabletLayout) 28.dp else 0.dp
    val headerGap = if (useCompactHeader()) 0.dp else 12.dp

    LibraryPagerTabSync(pagerState, tabOrder, initialTab, onTabChange)

    CompositionLocalProvider(LocalLibraryPullGate provides pullGate) {
    Column(
        Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        NeriLargeTopAppBar(
            title = { Text(stringResource(CoreCommonR.string.library_title)) },
            modifier = Modifier.scrollToTopOnTitleBarTap(scrollLibraryToTop),
            scrollBehavior = scrollBehavior,
            actions = {
                ModBarButtons(ModBars.LIBRARY)
                HapticIconButton(onClick = onOpenStats) {
                    Icon(
                        Icons.Filled.BarChart,
                        contentDescription = stringResource(AppR.string.stats_title)
                    )
                }
                HapticIconButton(onClick = onOpenRecent) {
                    Icon(
                        Icons.Outlined.History,
                        contentDescription = stringResource(CoreCommonR.string.library_recent_played)
                    )
                }
            }
        )

        Card(
            shape = neriRoundedShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0f)
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            modifier = Modifier
                // 底部不留外边距，列表要延伸到手势条下方
                .padding(start = pageHorizontalPadding, end = pageHorizontalPadding, top = headerGap)
                .widthIn(max = 1180.dp)
                .fillMaxWidth()
                .weight(1f)
        ) {
            ModCardColumn(ModCardPlaces.LIBRARY, canScroll = { activeListState()?.canScrollForward != false }) {
                val currentTab = orderedTabs.getOrNull(pagerState.currentPage)
                LibraryMainTabs(
                    tabs = orderedTabs,
                    selectedTabIndex = orderedTabs.indexOf(shownTab),
                    podcastUnreadCount = ui.podcastUnreadCounts.values.sum(),
                    onTabSelected = { index -> tabOrder.open(index, pagerState, scope, onTabChange) },
                    onReorder = tabOrder.save
                )

                LibraryPager(pagerState, tabOrder, onTabChange) { tab, stay ->
                    when (tab) {
                        LibraryTab.MY_MUSIC -> moe.ouom.neriplayer.ui.screen.server.MusicServerScreen(
                            onAlbumClick = { stay(); onServerAlbumClick(it) },
                            onArtistClick = { stay(); onServerArtistClick(it) },
                            showTitle = false,
                            onListStateAvailable = { serverListState = it },
                            offlineMode = offlineMode
                        )
                        LibraryTab.LOCAL -> LocalPlaylistList(
                            playlists = localPlaylists,
                            listState = localListState,
                            onCreate = { name ->
                                val finalName = name.trim().ifBlank { defaultPlaylistName }
                                vm.createLocalPlaylist(finalName)
                            },
                            onClick = { stay(); onLocalPlaylistClick(it) },
                            onArtistClick = { stay(); onLocalArtistClick(it) },
                            onRename = { playlistId, newName ->
                                vm.renameLocalPlaylist(playlistId, newName)
                            },
                            onDelete = { playlistIds ->
                                vm.deleteLocalPlaylists(playlistIds) { result ->
                                    showPlaylistDeleteResultGlobally(
                                        context = context,
                                        repository = localPlaylistRepo,
                                        result = result
                                    )
                                }
                            },
                            onReorder = { order ->
                                vm.reorderLocalPlaylists(order)
                            },
                            offlineMode = offlineMode
                        )

                        LibraryTab.FAVORITE -> FavoritePlaylistList(
                            listState = favoriteListState,
                            onHotPlaylistClick = { stay(); onHotPlaylistClick(it) },
                            onNeteasePlaylistClick = { stay(); onNeteasePlaylistClick(it) },
                            onNeteaseAlbumClick = { stay(); onNeteaseAlbumClick(it) },
                            onNeteaseArtistClick = { stay(); onNeteaseArtistClick(it) },
                            onBiliPlaylistClick = { stay(); onBiliPlaylistClick(it) },
                            onYouTubeMusicPlaylistClick = { stay(); onYouTubeMusicPlaylistClick(it) },
                            onYouTubeMusicCreatorClick = { stay(); onYouTubeMusicCreatorClick(it) },
                            onBiliUploaderClick = { stay(); onBiliUploaderClick(it) },
                            offlineMode = offlineMode
                        )

                        LibraryTab.NETEASE,
                        LibraryTab.NETEASEALBUM -> LibraryPullToRefresh(
                            refreshing = ui.neteaseRefreshing,
                            enabled = !offlineMode && topAppBarState.collapsedFraction <= 0.01f,
                            onRefresh = vm::refreshNeteaseLibrary
                        ) { NeteaseLibraryList(
                            playlists = ui.neteasePlaylists,
                            albums = ui.neteaseAlbums,
                            podcastRadios = ui.neteasePodcastRadios,
                            podcastUnreadCounts = ui.podcastUnreadCounts,
                            onMarkAllPodcastsRead = vm::markAllPodcastsRead,
                            playlistListState = neteaseListState,
                            albumListState = neteaseAlbumState,
                            selectedCategory = selectedNeteaseCategory,
                            onCategoryChange = { selectedNeteaseCategory = it },
                            onPlaylistClick = { stay(); onNeteasePlaylistClick(it) },
                            onAlbumClick = { stay(); onNeteaseAlbumClick(it) },
                            onPodcastClick = { stay(); onNeteasePodcastClick(it) },
                            onPodcastDiscoverClick = { stay(); onNeteasePodcastDiscoverClick() },
                            onCloudClick = { stay(); onNeteaseCloudClick() },
                            showCloudEntry = ui.neteaseLoggedIn,
                            offlineMode = offlineMode
                        ) }

                        LibraryTab.PODCAST -> NeteasePodcastDiscoverScreen(
                            onBack = {},
                            onRadioClick = onNeteasePodcastClick,
                            onProgramClick = { programs, index ->
                                onSongClick(programs.map { it.toSongItem() }, index)
                            },
                            offlineMode = offlineMode,
                            showTitle = false,
                            listState = podcastListState
                        )

                        LibraryTab.YTMUSIC -> LibraryPullToRefresh(
                            refreshing = ui.youtubeMusicRefreshing,
                            enabled = !offlineMode && topAppBarState.collapsedFraction <= 0.01f,
                            onRefresh = vm::refreshYouTubeMusicPlaylists
                        ) { YouTubeMusicPlaylistList(
                            playlists = ui.youtubeMusicPlaylists,
                            error = ui.youtubeMusicError,
                            listState = youtubeMusicListState,
                            onClick = { stay(); onYouTubeMusicPlaylistClick(it) },
                            onRetry = { vm.refreshYouTubeMusicPlaylists() },
                            offlineMode = offlineMode
                        ) }

                        LibraryTab.BILI -> LibraryPullToRefresh(
                            refreshing = ui.biliRefreshing,
                            enabled = !offlineMode && topAppBarState.collapsedFraction <= 0.01f,
                            onRefresh = vm::refreshBilibili
                        ) { BiliPlaylistList(
                            playlists = ui.biliPlaylists,
                            error = ui.biliError,
                            listState = biliListState,
                            onClick = { stay(); onBiliPlaylistClick(it) },
                            showWatchLaterEntry = ui.biliAccountMid != null,
                            onWatchLaterClick = {
                                ui.biliAccountMid?.let { mid ->
                                    stay(); onBiliWatchLaterClick(biliWatchLaterPlaylist(mid, watchLaterTitle))
                                }
                            },
                            offlineMode = offlineMode
                        ) }

                        LibraryTab.QQMUSIC -> QqMusicPlaylistList(qqMusicListState)
                        is LibraryTab.Mod -> ModLibraryTab(tab.tab, modTabs.of(tab.tab).list, offlineMode, canPull = !offlineMode && topAppBarState.collapsedFraction <= 0.01f)
                    }
                }
            }
        }
    }
    }
}
