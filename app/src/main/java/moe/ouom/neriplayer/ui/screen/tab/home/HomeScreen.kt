package moe.ouom.neriplayer.ui.screen.tab.home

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
 * File: moe.ouom.neriplayer.ui.screen.tab.home/HomeScreen
 * Created: 2025/8/8
 */

import android.app.Application
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Star
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.di.downloadedLibrarySongsOrEmpty
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankType
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeItem
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.playlist.usage.buildLocalPlaylistUsageLookup
import moe.ouom.neriplayer.data.playlist.usage.resolveLocalPlaylistUsageId
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeMusicParser
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.mod.list.rememberModHome
import moe.ouom.neriplayer.ui.screen.mod.page.ModBarButtons
import moe.ouom.neriplayer.ui.screen.mod.place.ModCardPlaces
import moe.ouom.neriplayer.ui.screen.mod.place.homeGridTop
import moe.ouom.neriplayer.ui.screen.mod.place.homeModCards
import moe.ouom.neriplayer.ui.screen.mod.place.rememberHasModCards
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePlaylistSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteaseSongSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.util.platform.PHONE_SMALLEST_SCREEN_WIDTH_DP

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    showContinueCard: Boolean = true,
    showTrendingCard: Boolean = true,
    showRadarCard: Boolean = true,
    showRecommendedCard: Boolean = true,
    showBilibiliCard: Boolean = true,
    usageEntries: List<UsageEntry> = emptyList(),
    usageLoaded: Boolean = true,
    offlineMode: Boolean = false,
    continueListState: LazyListState = rememberLazyListState(),
    onItemClick: (PlaylistSummary) -> Unit = {},
    onYouTubeMusicPlaylistClick: (YouTubeMusicPlaylist) -> Unit = {},
    onYouTubeCreatorClick: (YouTubeMusicCreatorSummary) -> Unit = {},
    gridState: LazyGridState,
    radarPlaylistListState: LazyListState,
    topAppBarState: TopAppBarState,
    onScrollAnchorIndexesChanged: (Map<String, Int>) -> Unit = {},
    onOpenRecent: (UsageEntry) -> Unit = {},
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onBiliMusicRankMore: (BiliMusicRankType) -> Unit = {},
    onBiliMusicHotMore: () -> Unit = {},
    onBiliMusicRankPlay: (List<BiliVideoItem>, Int) -> Unit = { _, _ -> },
    onBiliMusicHotPlay: (List<BiliVideoItem>, Int) -> Unit = { _, _ -> },
    /** 点击网易云歌曲小模块标题，进入该小模块的详情页。 */
    onNeteaseSongSectionMore: (NeteaseHomeSongSource) -> Unit = {},
    /** 点击网易云歌单小模块标题，进入该分类的更多歌单页。 */
    onNeteasePlaylistSectionMore: (NeteaseHomePlaylistSource) -> Unit = {},
    onOpenLanguageSettings: () -> Unit = {},
    onOpenGeneralSettings: () -> Unit = {},
    onOpenAccounts: () -> Unit = {}
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val vm: HomeViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = appContext as Application
                HomeViewModel(app, initialOfflineMode = offlineMode)
            }
        }
    )
    val ui = rememberModHome(vm.uiState.collectAsStateWithLifecycle().value)
    var localPlaylistRepo by remember { mutableStateOf<LocalPlaylistRepository?>(null) }
    var localPlaylists by remember {
        mutableStateOf<List<LocalPlaylist>>(
            value = emptyList(),
            policy = referentialEqualityPolicy()
        )
    }
    var localPlaylistsReady by remember { mutableStateOf(false) }
    var localPlaylistSnapshotVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(appContext) {
        localPlaylistsReady = false
        val initializedRepo = withContext(Dispatchers.IO) {
            LocalPlaylistRepository.getInstance(appContext)
                .takeIf { repository -> repository.awaitInitialized() }
        }
        localPlaylistRepo = initializedRepo
        if (initializedRepo == null) return@LaunchedEffect
        initializedRepo.playlists.collect { playlists ->
            localPlaylists = playlists
            localPlaylistSnapshotVersion += 1
            localPlaylistsReady = true
        }
    }
    val favoriteRepo = remember(context) { FavoritePlaylistRepository.getInstance(context) }
    val favorites by favoriteRepo.favorites.collectAsStateWithLifecycle()
    val downloadedSongs by downloadedLibrarySongsOrEmpty().collectAsStateWithLifecycle()
    val downloadedPlaybackCoverCandidates = remember(downloadedSongs) { homeLocalFilesCoverCandidates(downloadedSongs) }
    val downloadPresenceVersion by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val favoriteKeys = remember(favorites) {
        favorites.mapTo(mutableSetOf()) { "${it.source}:${it.id}" }
    }
    val favoriteSongLookup = remember(localPlaylistSnapshotVersion, context) {
        FavoriteSongLookup(
            localPlaylists
                .firstOrNull { FavoritesPlaylist.isSystemPlaylist(it, context) }
                ?.songs
                .orEmpty()
        )
    }
    val localPlaylistCoverFallbackIds = remember(usageEntries, appContext) {
        usageEntries.asSequence()
            .take(HomeContinueEntryLimit)
            .filter { entry ->
                entry.source == PlaylistUsageRepository.SOURCE_LOCAL &&
                    shouldValidateHomeContinueCoverReference(entry.picUrl)
            }
            .mapTo(linkedSetOf()) { entry -> resolveLocalPlaylistUsageId(entry, appContext) }
    }
    val localPlaylistUsageLookup by produceState(
        initialValue = emptyMap(),
        key1 = localPlaylistSnapshotVersion,
        key2 = localPlaylistCoverFallbackIds,
        key3 = appContext
    ) {
        value = if (localPlaylistCoverFallbackIds.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.Default) {
                buildLocalPlaylistUsageLookup(
                    playlists = localPlaylists,
                    context = appContext,
                    requestedPlaylistIds = localPlaylistCoverFallbackIds,
                    maxSongsPerPlaylist = HomeLocalPlaylistCoverCandidateLimit
                )
            }
        }
    }

    if (localPlaylistsReady) {
        SyncLocalUsageCards(usageEntries, localPlaylists, localPlaylistSnapshotVersion, downloadedSongs, downloadedPlaybackCoverCandidates)
    }

    val titleOptions = listOf(
        stringResource(CoreCommonR.string.app_name),
        stringResource(CoreCommonR.string.home_title_brand_loud),
        stringResource(CoreCommonR.string.home_title_brand_wave),
        stringResource(CoreCommonR.string.home_title_brand_call)
    ).distinct()
    val titleSeed = rememberSaveable { (0..Int.MAX_VALUE).random() }
    val appBarTitle = titleOptions[titleSeed % titleOptions.size]
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = topAppBarState,
        // 松手吸附到完全展开或完全收起, 半折叠时大标题会被裁成一道残影; 临界阻尼不回弹
        snapAnimationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
        canScroll = {
            shouldAllowCollapsingTopAppBar(
                canScrollForward = gridState.canScrollForward,
                canScrollBackward = gridState.canScrollBackward,
                collapsedFraction = topAppBarState.collapsedFraction
            )
        }
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val favoriteAddedText = stringResource(CoreCommonR.string.favorite_added)
    val favoriteRemovedText = stringResource(CoreCommonR.string.favorite_removed)
    val isInternational = ui.internationalizationEnabled
    val internationalLayout = ui.internationalHomeLayout
    val shelves = remember(ui.ytMusicHomeShelves.items) { buildInternationalHomeShelves(ui.ytMusicHomeShelves.items) }
    var homeKind by rememberSaveable(isInternational) { mutableStateOf<InternationalHomeKind?>(null) }
    val feed = remember(shelves, homeKind, internationalLayout.hiddenFeedKinds) {
        InternationalHomeFeed(shelves, internationalLayout, homeKind)
    }
    val scope = rememberCoroutineScope()
    val showContinue = shouldShowHomeContinueSection(
        showContinueCard = if (isInternational) InternationalHomeSectionIds.CONTINUE in internationalLayout.visibleSections else showContinueCard,
        usageLoaded = usageLoaded,
        hasUsage = usageEntries.isNotEmpty()
    )
    val showBiliMusic = showBilibiliCard && ui.biliMusicHomeEnabled
    val showNeteaseTrending = showTrendingCard
    val showNeteaseRadar = showRadarCard
    val showOnlineFeeds = !offlineMode
    val windowWidthDp = currentWindowWidthDp()
    val isTabletLayout = isHomeTabletLayout(windowWidthDp)
    val isTabletDevice =
        LocalConfiguration.current.smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP
    val cleanStyle = NeriDesign.isClean
    val gridSpec = homeGridSpec(isTabletLayout, cleanStyle)
    val pageHorizontalPadding = gridSpec.pageHorizontalPadding
    val gridContentPadding = gridSpec.contentPadding
    val gridSpacing = gridSpec.spacing
    val gridColumns = remember(gridSpec) { gridSpec.columns }

    fun toggleHomeSongFavorite(song: SongItem, isFavorite: Boolean) {
        scope.launch {
            val repository = localPlaylistRepo ?: withContext(Dispatchers.IO) {
                LocalPlaylistRepository.getInstance(appContext)
            }
            if (isFavorite) {
                repository.removeFromFavorites(song)
                snackbarHostState.showNeriSnackbar(favoriteRemovedText)
            } else {
                repository.addToFavorites(song)
                snackbarHostState.showNeriSnackbar(favoriteAddedText)
            }
        }
    }
    val showHomeSnackbar: (String) -> Unit = remember(scope, snackbarHostState) {
        { message ->
            scope.launch {
                snackbarHostState.showNeriSnackbar(message)
            }
        }
    }

    HomeFeeds(vm, offlineMode)

    if (!ui.homeSourceReady) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val hasVisibleBiliMusicSections = showBiliMusic && showOnlineFeeds && (
            ui.biliMusicRank.songs.isNotEmpty() ||
                    ui.biliMusicRank.loading ||
                    ui.biliMusicRank.error != null ||
                    ui.biliMusicHot.items.isNotEmpty() ||
                    ui.biliMusicHot.loading ||
                    ui.biliMusicHot.error != null
            )

    // 大模块顺序来自设置页
    var previousHomeMode by rememberSaveable { mutableStateOf(isInternational) }
    LaunchedEffect(isInternational) {
        if (previousHomeMode != isInternational) {
            gridState.requestScrollToItem(0)
            topAppBarState.heightOffset = 0f
            topAppBarState.contentOffset = 0f
            previousHomeMode = isInternational
        }
    }
    val homeMods = rememberHomeMods(offlineMode)
    val arrangement = LocalHomeArrangement.current
    val majorOrder = if (isInternational) {
        arrangement.follow(gridState, homeMods.order(internationalLayout.order, internationalLayout.visibleSections::contains))
    } else arrangement.follow(gridState, homeMods.order(ui.layout.majorOrder)) { id ->
        when (id) {
            HomeMajorSectionIds.CONTINUE -> showContinue
            HomeMajorSectionIds.BILIBILI -> hasVisibleBiliMusicSections
            HomeMajorSectionIds.TRENDING -> showOnlineFeeds && showNeteaseTrending
            HomeMajorSectionIds.RADAR -> showOnlineFeeds && showNeteaseRadar
            HomeMajorSectionIds.RECOMMENDED -> showOnlineFeeds && showRecommendedCard
            else -> true
        }
    }
    val hasModCards = rememberHasModCards(ModCardPlaces.HOME)
    val hasVisibleSections = hasModCards || !homeMods.isEmpty || if (isInternational) internationalLayout.visibleSections.isNotEmpty() else
        showContinue || hasVisibleBiliMusicSections ||
            (showOnlineFeeds && (showNeteaseTrending || showNeteaseRadar || showRecommendedCard))

    val nativeRefresh = !offlineMode && (!isInternational || (ui.youtubeHomeEnabled && internationalLayout.hasOnlineSections))
    val refreshHome = homeMods.refreshAfter { if (nativeRefresh) if (isInternational) vm.refreshYtMusicHome() else vm.refreshNeteaseHome() }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = if (isTabletDevice) 8.dp else 0.dp)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
        ) {
            val homeActions: @Composable RowScope.() -> Unit = {
                ModBarButtons(ModBars.HOME)
                if (isInternational) {
                    HapticIconButton(onClick = onOpenLanguageSettings) {
                        Icon(Icons.Outlined.Language, stringResource(CoreCommonR.string.settings_page_language))
                    }
                }
                HapticIconButton(
                    enabled = nativeRefresh || homeMods.active,
                    onClick = refreshHome
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(CoreCommonR.string.recommend_refresh)
                    )
                }
            }
            HomeTitleBar(
                title = appBarTitle,
                gridSpec = gridSpec,
                scrollBehavior = scrollBehavior,
                actions = homeActions,
                modifier = Modifier.scrollToTopOnTitleBarTap {
                    scrollMainTabToTop(topAppBarState) { gridState.scrollToTopForReselect() }
                }
            )

            HomeRefreshBox(
                homeMods, refreshHome, atTop = { topAppBarState.collapsedFraction <= 0.01f },
                modifier = Modifier
                    // 底部不留外边距，网格要延伸到手势条下方，末尾留白由 contentPadding 承担
                    .padding(start = pageHorizontalPadding, end = pageHorizontalPadding, top = 4.dp)
                    .widthIn(max = 1240.dp)
                    .fillMaxWidth()
                    .weight(1f)
                    .align(Alignment.CenterHorizontally)
            ) {
                if (!hasVisibleSections) {
                    SideEffect {
                        onScrollAnchorIndexesChanged(emptyMap())
                    }
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (offlineMode) {
                                stringResource(CoreCommonR.string.home_offline_no_continue)
                            } else {
                                stringResource(CoreCommonR.string.home_all_cards_hidden)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    return@HomeRefreshBox
                }

                val miniPlayerHeight = LocalMiniPlayerHeight.current
                val homeLoadingText = stringResource(CoreCommonR.string.home_loading)
                val scrollAnchorIndexes = linkedMapOf<String, Int>()
                var nextGridItemIndex = 0
                fun registerGridItemKey(key: String): String {
                    scrollAnchorIndexes[key] = nextGridItemIndex
                    nextGridItemIndex += 1
                    return key
                }
                val majorEnv = HomeMajorSectionEnv(
                    ui = ui,
                    showContinue = showContinue,
                    showTrending = showNeteaseTrending,
                    showRadar = showNeteaseRadar,
                    showRecommended = showRecommendedCard,
                    showBiliMusic = showBiliMusic,
                    showOnlineFeeds = showOnlineFeeds,
                    usageEntries = usageEntries,
                    usageLoaded = usageLoaded,
                    localPlaylistUsageLookup = localPlaylistUsageLookup,
                    downloadedPlaybackCoverCandidates = downloadedPlaybackCoverCandidates,
                    continueListState = continueListState,
                    onOpenRecent = onOpenRecent,
                    onSongClick = onSongClick,
                    onItemClick = onItemClick,
                    onYouTubeMusicPlaylistClick = onYouTubeMusicPlaylistClick,
                    onYouTubeCreatorClick = onYouTubeCreatorClick,
                    favoriteSongLookup = favoriteSongLookup,
                    downloadPresenceVersion = downloadPresenceVersion,
                    favoriteKeys = favoriteKeys,
                    onFavoriteToggle = ::toggleHomeSongFavorite,
                    onShowSnackbar = showHomeSnackbar,
                    offlineMode = offlineMode,
                    radarPlaylistListState = radarPlaylistListState,
                    loadingText = homeLoadingText,
                    registerKey = ::registerGridItemKey,
                    arrangement = arrangement,
                    onBiliMusicRankMore = { onBiliMusicRankMore(ui.biliMusicRank.type) },
                    onBiliMusicHotMore = onBiliMusicHotMore,
                    onBiliMusicRankPlay = onBiliMusicRankPlay,
                    onBiliMusicHotPlay = onBiliMusicHotPlay,
                    onBiliMusicTypeSelected = vm::selectBiliMusicRankType,
                    onRetryBiliMusicRank = { vm.loadBiliMusicRank(force = true) },
                    onRetryBiliMusicHot = { vm.loadBiliMusicHot(force = true) },
                    onSongSectionMore = onNeteaseSongSectionMore,
                    onPlaylistSectionMore = onNeteasePlaylistSectionMore,
                    mods = homeMods
                )

                val rowSpacing = if (cleanStyle && !isTabletLayout) 10.dp else gridSpacing
                LazyVerticalGrid(
                    state = gridState,
                    columns = gridColumns,
                    contentPadding = PaddingValues(
                        start = gridContentPadding,
                        end = gridContentPadding,
                        top = homeGridTop(gridContentPadding, rowSpacing, hasModCards),
                        bottom = gridContentPadding + miniPlayerHeight + 4.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(rowSpacing),
                    horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                    modifier = Modifier.fillMaxSize()
                ) {
                    homeModCards(hasModCards, ::registerGridItemKey, offlineMode)
                    if (isInternational) {
                        addInternationalHome(
                            env = majorEnv, shelves = shelves, recommendations = feed,
                            onSelectKind = { homeKind = it },
                            actions = InternationalHomeActions(
                                onRetry = vm::refreshYtMusicHome,
                                onRetryContinuation = vm::retryYouTubeHomeContinuation,
                                onEnableYouTube = onOpenGeneralSettings,
                                onSignIn = onOpenAccounts
                            )
                        )
                    } else majorOrder.forEach { majorId ->
                        if (!homeMods.add(this, majorId, majorEnv)) when (majorId) {
                            HomeMajorSectionIds.CONTINUE -> addHomeContinueBlock(majorEnv)
                            HomeMajorSectionIds.BILIBILI -> addHomeBiliMusicBlock(majorEnv)
                            HomeMajorSectionIds.TRENDING -> addHomeTrendingBlock(majorEnv)
                            HomeMajorSectionIds.RADAR -> addHomeRadarBlock(majorEnv)
                            HomeMajorSectionIds.RECOMMENDED -> addHomeRecommendedBlock(majorEnv)
                        }
                    }
                }
                HomeScrollEdgeFadeOverlay(
                    gridState = gridState,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
                SideEffect {
                    onScrollAnchorIndexesChanged(scrollAnchorIndexes.toMap())
                }
            }
        }

        NeriOverlaySnackbarHost(
            hostState = snackbarHostState,
            bottomPadding = LocalMiniPlayerHeight.current
        )
    }
}

internal fun <T> LazyGridScope.sectionContent(
    section: HomeSectionState<T>,
    loadingText: String,
    errorDetail: UiText?,
    keyPrefix: String,
    registerKey: (String) -> String,
    content: LazyGridScope.() -> Unit
) {
    when {
        section.items.isNotEmpty() -> content()
        section.loading -> {
            homeItem(
                key = registerKey("$keyPrefix:loading"),
                span = { GridItemSpan(maxLineSpan) },
                contentType = HomeContentTypeLoading
            ) {
                SectionLoadingState(loadingText)
            }
        }

        errorDetail != null -> {
            homeItem(
                key = registerKey("$keyPrefix:error"),
                span = { GridItemSpan(maxLineSpan) },
                contentType = HomeContentTypeError
            ) {
                SectionErrorState(errorDetail.asString())
            }
        }
    }
}

internal fun LazyGridScope.addNeteaseSongSection(
    sectionKey: String,
    registerKey: (String) -> String,
    sectionState: HomeNeteaseSongSectionState,
    icon: ImageVector,
    loadingText: String,
    onSongClick: (List<SongItem>, Int) -> Unit,
    favoriteSongLookup: FavoriteSongLookup,
    downloadPresenceVersion: Int,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean,
    onHeaderClick: (() -> Unit)? = null
) {
    homeItem(
        key = registerKey("$sectionKey:header"),
        span = { GridItemSpan(maxLineSpan) },
        contentType = HomeContentTypeHeader
    ) {
        SectionHeader(
            icon = icon,
            title = stringResource(sectionState.source.titleRes),
            onClick = onHeaderClick
        )
    }
    sectionContent(
        section = sectionState.section,
        loadingText = loadingText,
        errorDetail = sectionState.section.error,
        keyPrefix = sectionKey,
        registerKey = registerKey
    ) {
        homeItem(
            key = registerKey("$sectionKey:content"),
            span = { GridItemSpan(maxLineSpan) },
            contentType = HomeContentTypeSongPager
        ) {
            ResponsiveSongPagerList(
                songs = sectionState.section.items,
                onSongClick = onSongClick,
                favoriteSongLookup = favoriteSongLookup,
                downloadPresenceVersion = downloadPresenceVersion,
                onFavoriteToggle = onFavoriteToggle,
                onShowSnackbar = onShowSnackbar,
                offlineMode = offlineMode
            )
        }
    }
}

internal fun LazyGridScope.addNeteasePlaylistSection(
    sectionKey: String,
    registerKey: (String) -> String,
    sectionState: HomeNeteasePlaylistSectionState,
    loadingText: String,
    favoriteKeys: Set<String>,
    onItemClick: (PlaylistSummary) -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean,
    onHeaderClick: (() -> Unit)? = null
) {
    homeItem(
        key = registerKey("$sectionKey:header"),
        span = { GridItemSpan(maxLineSpan) },
        contentType = HomeContentTypeHeader
    ) {
        SectionHeader(
            icon = Icons.Outlined.Star,
            title = stringResource(sectionState.source.titleRes),
            onClick = onHeaderClick
        )
    }
    when {
        sectionState.section.items.isNotEmpty() -> {
            sectionState.section.items.forEach { playlist ->
                homeItem(
                    key = registerKey(
                        homeNeteasePlaylistScrollKey(sectionKey, playlist.id)
                    ),
                    contentType = HomeContentTypePlaylistCard
                ) {
                    PlaylistCard(
                        playlist = playlist,
                        isFavorite = favoriteKeys.contains("netease:${playlist.id}"),
                        onClick = { onItemClick(playlist) },
                        onShowSnackbar = onShowSnackbar,
                        offlineMode = offlineMode
                    )
                }
            }
        }
        sectionState.section.loading -> {
            homeItem(
                key = registerKey("$sectionKey:loading"),
                span = { GridItemSpan(maxLineSpan) },
                contentType = HomeContentTypeLoading
            ) {
                SectionLoadingState(loadingText)
            }
        }
        sectionState.section.error != null -> {
            homeItem(
                key = registerKey("$sectionKey:error"),
                span = { GridItemSpan(maxLineSpan) },
                contentType = HomeContentTypeError
            ) {
                SectionErrorState(detail = sectionState.section.error.asString())
            }
        }
    }
}

internal fun neteaseSongSectionIcon(source: NeteaseHomeSongSource): ImageVector {
    return when (source) {
        NeteaseHomeSongSource.PERSONAL_RADAR -> Icons.Outlined.Radar
        NeteaseHomeSongSource.TOP_SOARING,
        NeteaseHomeSongSource.PERSONALIZED_NEW_SONGS,
        NeteaseHomeSongSource.TOP_HOT,
        NeteaseHomeSongSource.TOP_NEW -> Icons.Outlined.Bolt
        NeteaseHomeSongSource.DAILY_RECOMMEND,
        NeteaseHomeSongSource.PRIVATE_FM -> Icons.Outlined.Explore
    }
}

internal fun YouTubeMusicHomeItem.isPlaylistItem(): Boolean =
    browseId.isNotBlank() && (pageType.endsWith("_PLAYLIST") || pageType.endsWith("_ALBUM") ||
        (pageType.isBlank() && (browseId.startsWith("VL") || browseId.startsWith("MPRE"))))

internal fun YouTubeMusicHomeItem.toCreator(): YouTubeMusicCreatorSummary? =
    if (browseId.isNotBlank() && (pageType.endsWith("_ARTIST") || pageType.endsWith("_USER_CHANNEL") ||
            (pageType.isBlank() && browseId.startsWith("UC")))) {
        YouTubeMusicCreatorSummary(browseId, title, subtitle, coverUrl)
    } else null

internal fun YouTubeMusicHomeItem.toPlaylist(): YouTubeMusicPlaylist? {
    if (!isPlaylistItem()) {
        return null
    }
    return YouTubeMusicPlaylist(
        browseId = browseId,
        playlistId = browseId.removePrefix("VL"),
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        trackCount = 0
    )
}

internal fun YouTubeMusicHomeItem.toPlayableSongItem(sectionTitle: String): SongItem? {
    if (videoId.isBlank()) {
        return null
    }
    val metadata = YouTubeMusicParser.parseHomeSongMetadata(
        subtitle = subtitle,
        fallbackAlbum = sectionTitle
    )
    val playlistId = browseId.removePrefix("VL").ifBlank { null }
    return SongItem(
        youtubeContentLabel = contentLabel,
        id = stableYouTubeMusicId(videoId),
        name = title,
        artist = artist.ifBlank { metadata.artist },
        album = album.ifBlank { if (artist.isNotBlank()) sectionTitle else metadata.album },
        albumId = stableYouTubeMusicId((playlistId ?: sectionTitle).ifBlank { videoId }),
        durationMs = durationMs,
        coverUrl = coverUrl.ifBlank { null },
        mediaUri = buildYouTubeMusicMediaUri(
            videoId = videoId,
            playlistId = playlistId
        ),
        originalName = title,
        originalArtist = artist.ifBlank { metadata.artist },
        originalCoverUrl = coverUrl.ifBlank { null },
        channelId = "youtubeMusic",
        audioId = videoId
    )
}
