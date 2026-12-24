package moe.ouom.neriplayer.ui.screen.host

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
 * File: moe.ouom.neriplayer.ui.screen.host/HomeHostScreen
 * Created: 2025/1/17
 */

import android.content.Context
import moe.ouom.neriplayer.ui.navigation.HostSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.PassThroughHostSceneRenderer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankType
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.playlist.usage.resolveLocalPlaylistUsageId
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.screen.playlist.BiliPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.home.BiliMusicHotDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.home.BiliMusicRankDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteaseAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteasePlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.playlist.YouTubeMusicPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.home.HomeScreen
import moe.ouom.neriplayer.ui.screen.tab.home.HomeStage
import moe.ouom.neriplayer.ui.screen.tab.home.HomeStageState
import moe.ouom.neriplayer.ui.screen.tab.home.NeteaseHomePlaylistListScreen
import moe.ouom.neriplayer.ui.screen.tab.home.NeteaseHomeSongListScreen
import moe.ouom.neriplayer.ui.screen.tab.home.NeteaseHomePodcastListScreen
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.effect.glass.advancedGlassHostNavigationTransition
import moe.ouom.neriplayer.ui.effect.glass.animateAdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.navigation.animateMainTabDetailCloseRootRevealFraction
import moe.ouom.neriplayer.ui.navigation.clipMainTabDetailCloseRoot
import moe.ouom.neriplayer.ui.navigation.rememberMainTabSceneRestoredEntry
import moe.ouom.neriplayer.ui.navigation.shouldSuppressRestoredMainTabHostEntry
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.ui.screen.podcast.NeteasePodcastDetailScreen
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.util.restoreBiliPlaylist
import moe.ouom.neriplayer.ui.util.restoreAlbumSummary
import moe.ouom.neriplayer.ui.util.restorePlaylistSummary
import moe.ouom.neriplayer.ui.util.restoreYouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.util.SAVED_TYPE_KEY
import moe.ouom.neriplayer.ui.util.biliPlaylistKindOrDefault
import moe.ouom.neriplayer.ui.util.restoreSavedByType
import moe.ouom.neriplayer.ui.util.savedMap
import moe.ouom.neriplayer.ui.util.savedNonBlankString
import moe.ouom.neriplayer.ui.util.savedNumber
import moe.ouom.neriplayer.ui.util.toSaveMap

// 用密封类承载四种目标
internal sealed class HomeSelectedItem {
    abstract fun saveState(): Map<String, Any?>

    data class Netease(val playlist: PlaylistSummary) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "netease", "playlist" to playlist.toSaveMap())
    }
    data class NeteasePodcast(
        val radio: NeteasePodcastRadio,
        val parentSource: NeteaseHomePodcastSource? = null
    ) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteasePodcast",
            "id" to radio.id,
            "name" to radio.name,
            "coverUrl" to radio.coverUrl,
            "creatorName" to radio.creatorName,
            "description" to radio.description,
            "category" to radio.category,
            "programCount" to radio.programCount,
            "subCount" to radio.subCount,
            "playCount" to radio.playCount,
            "rcmdText" to radio.rcmdText,
            "parentSource" to parentSource?.name
        )
    }
    data class NeteaseAlbumList(val album: AlbumSummary) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseAlbum", "album" to album.toSaveMap())
    }
    data class Local(val playlistId: Long) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "local", "playlistId" to playlistId)
    }
    data class LocalArtist(val artistName: String) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "localArtist", "artistName" to artistName)
    }
    data class Bili(val playlist: BiliPlaylist) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "bili", "playlist" to playlist.toSaveMap())
    }
    data class YouTubeMusic(val playlist: YouTubeMusicPlaylist) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "ytmusic", "playlist" to playlist.toSaveMap())
    }
    // Bilibili 音乐模块的详情页复用首页同一个 HomeViewModel，因此这里不需要携带额外参数。
    // 榜单类型（热门榜 / 原创榜）不放在这里：它是详情页内部可切换的展示状态，若并入导航身份，
    // 详情内切换类型就会改变 AnimatedContent 的 targetState 而触发一次多余的转场动画。类型单独
    // 持久化在宿主侧（见 biliMusicRankTypeKey），与导航身份解耦。
    object BiliMusicRank : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "biliMusicRank")
    }
    object BiliMusicHot : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "biliMusicHot")
    }
    /**
     * 首页网易云歌曲小模块的二级页。
     */
    data class NeteaseSongSection(val source: NeteaseHomeSongSource) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseSongSection", "source" to source.name)
    }
    /**
     * 首页网易云歌单分类的二级页（推荐歌单大模块下的五个分类）。
     */
    data class NeteasePlaylistSection(val source: NeteaseHomePlaylistSource) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteasePlaylistSection", "source" to source.name)
    }
    /** 首页播客栏目的完整列表页。 */
    data class NeteasePodcastSection(val source: NeteaseHomePodcastSource) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteasePodcastSection", "source" to source.name)
    }
    /**
     * 从「更多歌单」分类页点进某个歌单后的详情页。
     *
     * 单独拆一个类型而不是复用 [Netease]，是为了把父级分类页记在导航状态里：
     * 否则分类页会被覆盖，从歌单详情返回时会直接回到首页，
     * 丢掉分类页本身以及它的滚动位置。
     */
    data class NeteasePlaylistSectionDetail(
        val playlist: PlaylistSummary,
        val parentSource: NeteaseHomePlaylistSource
    ) : HomeSelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteasePlaylistSectionDetail",
            "playlist" to playlist.toSaveMap(),
            "source" to parentSource.name
        )
    }
}

private val HomeSelectedItem?.navigationDepth: Int
    get() = when {
        this == null -> 0
        // 歌单 / 播客详情比各自的栏目页多一层，用来区分前进 / 返回的转场方向。
        this is HomeSelectedItem.NeteasePlaylistSectionDetail -> 2
        this is HomeSelectedItem.NeteasePodcast && parentSource != null -> 2
        else -> 1
    }

private fun HomeSelectedItem?.predictiveBackTarget(): HomeSelectedItem? = when (this) {
    is HomeSelectedItem.NeteasePlaylistSectionDetail ->
        HomeSelectedItem.NeteasePlaylistSection(parentSource)
    is HomeSelectedItem.NeteasePodcast -> parentSource?.let(HomeSelectedItem::NeteasePodcastSection)
    else -> null
}

@Stable
class HomeHostRuntimeState {
    val gridState: LazyGridState = LazyGridState(
        firstVisibleItemIndex = 0,
        firstVisibleItemScrollOffset = 0
    )
    val radarPlaylistListState: LazyListState = LazyListState(
        firstVisibleItemIndex = 0,
        firstVisibleItemScrollOffset = 0
    )
    val continueListState: LazyListState = LazyListState(
        firstVisibleItemIndex = 0,
        firstVisibleItemScrollOffset = 0
    )
    val topAppBarState: TopAppBarState = TopAppBarState(
        initialHeightOffsetLimit = -Float.MAX_VALUE,
        initialHeightOffset = 0f,
        initialContentOffset = 0f
    )
    var pendingGridRestoreIndex by mutableStateOf<Int?>(null)
    var pendingGridRestoreOffset by mutableIntStateOf(0)
    var pendingGridRestoreKey by mutableStateOf<String?>(null)
    var pendingGridRestoreArmed by mutableStateOf(false)
    var pendingRadarPlaylistRestoreIndex by mutableStateOf<Int?>(null)
    var pendingRadarPlaylistRestoreOffset by mutableIntStateOf(0)
    var homeScrollAnchorIndexes by mutableStateOf<Map<String, Int>>(emptyMap())
    /**
     * 「更多歌单」分类页的列表滚动状态，按分类缓存。
     *
     * 从分类页进入歌单详情再返回时，分类页会离开 Composition 再重新挂载，
     * 若不把滚动状态提到这里，返回后列表就会跳回顶部。
     */
    val playlistSectionGridStates = mutableMapOf<NeteaseHomePlaylistSource, LazyGridState>()
    /** 播客栏目页离开 Composition 后继续保留各栏目的滚动位置。 */
    val podcastSectionListStates = mutableMapOf<NeteaseHomePodcastSource, LazyListState>()

    /** 模组换掉首页时用到的状态 */
    internal val stage = HomeStageState()
}

/**
 * 取（并在缺失时创建）某个歌单分类页的列表滚动状态。
 */
internal fun HomeHostRuntimeState.playlistSectionGridState(
    source: NeteaseHomePlaylistSource
): LazyGridState = playlistSectionGridStates.getOrPut(source) { LazyGridState() }

internal fun HomeHostRuntimeState.podcastSectionListState(
    source: NeteaseHomePodcastSource
): LazyListState = podcastSectionListStates.getOrPut(source) { LazyListState() }

@Composable
fun rememberHomeHostRuntimeState(): HomeHostRuntimeState {
    return remember { HomeHostRuntimeState() }
}

@Composable
internal fun HomeHostScreen(
    onYouTubeCreatorClick: (YouTubeMusicCreatorSummary) -> Unit = {},
    showContinueCard: Boolean = true,
    showTrendingCard: Boolean = true,
    showRadarCard: Boolean = true,
    showRecommendedCard: Boolean = true,
    showPodcastCard: Boolean = true,
    showBilibiliCard: Boolean = true,
    homeUsageEntries: List<UsageEntry> = emptyList(),
    homeUsageLoaded: Boolean = true,
    offlineMode: Boolean = false,
    runtimeState: HomeHostRuntimeState = rememberHomeHostRuntimeState(),
    reselectRequests: MainTabReselectRequests? = null,
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onSongClickWithSourceRoute: (List<SongItem>, Int, String?) -> Unit = { songs, index, _ ->
        onSongClick(songs, index)
    },
    onPlayBiliAudioWithSourceRoute: (List<BiliVideoItem>, Int, String?) -> Unit = { videos, index, _ ->
        PlayerManager.playBiliVideoAsAudio(videos, index)
    },
    onPlayBiliPartsWithSourceRoute: (
        VideoBasicInfo,
        Int,
        String,
        String?
    ) -> Unit = { videoInfo, index, coverUrl, _ ->
        PlayerManager.playBiliVideoParts(videoInfo, index, coverUrl)
    },
    neteasePlaylistSourceRoute: (PlaylistSummary) -> String? = { null },
    neteaseAlbumSourceRoute: (AlbumSummary) -> String? = { null },
    biliPlaylistSourceRoute: (BiliPlaylist) -> String? = { null },
    localPlaylistSourceRoute: (Long) -> String? = { null },
    coherentFeedbackEnabled: Boolean = false,
    renderScene: HostSceneRenderer = PassThroughHostSceneRenderer,
    onOpenHomeSettings: (SettingsPage) -> Unit = {}
) {
    var selected by rememberSaveable(stateSaver = homeSelectedItemSaver) {
        mutableStateOf(null)
    }
    var skipDetailCloseAnimation by rememberSaveable { mutableStateOf(false) }
    // 榜单详情页当前展示的榜单类型（热门榜 / 原创榜）。它与导航身份分开保存：详情页内部切换
    // 类型时只更新这里，AnimatedContent 的 targetState 不变，因此不会触发多余的转场动画，也不会
    // 重跑 LaunchedEffect(selected) 而破坏返回时的滚动恢复。用 rememberSaveable 保证进程恢复后
    // 仍回到用户上次选择的榜单。
    var biliMusicRankTypeKey by rememberSaveable { mutableStateOf(BiliMusicRankType.HOT.cacheKey) }
    val biliMusicRankType = remember(biliMusicRankTypeKey) { biliMusicRankTypeOf(biliMusicRankTypeKey) }
    val context = LocalContext.current
    val gridState = runtimeState.gridState

    fun clearPendingHomeScrollRestore() {
        runtimeState.pendingGridRestoreIndex = null
        runtimeState.pendingGridRestoreOffset = 0
        runtimeState.pendingGridRestoreKey = null
        runtimeState.pendingGridRestoreArmed = false
        runtimeState.pendingRadarPlaylistRestoreIndex = null
        runtimeState.pendingRadarPlaylistRestoreOffset = 0
    }

    fun captureHomeScrollPosition() {
        val position = gridState.captureHostScrollPosition()
        runtimeState.pendingGridRestoreIndex = position.index
        runtimeState.pendingGridRestoreOffset = position.offset
        runtimeState.pendingGridRestoreKey = position.key
        val radarPosition = runtimeState.radarPlaylistListState.captureHostScrollPosition()
        runtimeState.pendingRadarPlaylistRestoreIndex = radarPosition.index
        runtimeState.pendingRadarPlaylistRestoreOffset = radarPosition.offset
        runtimeState.pendingGridRestoreArmed = false
    }

    fun ensureHomeScrollPositionCaptured() {
        if (runtimeState.pendingGridRestoreIndex == null) {
            captureHomeScrollPosition()
        }
    }

    fun openHomeSelectedItem(item: HomeSelectedItem) {
        ensureHomeScrollPositionCaptured()
        selected = item
    }

    fun closeSelectedDetail() {
        skipDetailCloseAnimation = false
        // 从「更多歌单」分类页进入的歌单详情，返回时先回到分类页，
        // 而不是直接退回首页，避免丢掉分类列表与它的滚动位置。
        val playlistParent = (selected as? HomeSelectedItem.NeteasePlaylistSectionDetail)?.parentSource
        val podcastParent = (selected as? HomeSelectedItem.NeteasePodcast)?.parentSource
        selected = when {
            playlistParent != null -> HomeSelectedItem.NeteasePlaylistSection(playlistParent)
            podcastParent != null -> HomeSelectedItem.NeteasePodcastSection(podcastParent)
            else -> null
        }
    }

    fun closeDeletedLocalPlaylist() {
        skipDetailCloseAnimation = true
        selected = null
    }

    MainTabReselectEffect(reselectRequests) {
        if (selected != null) {
            // 直接回首页而不是逐级返回，首页滚动位置仍按原逻辑恢复
            skipDetailCloseAnimation = false
            selected = null
        } else if (!runtimeState.stage.scrollToTop()) {
            clearPendingHomeScrollRestore()
            scrollMainTabToTop(runtimeState.topAppBarState) {
                gridState.scrollToTopForReselect()
            }
        }
    }

    LaunchedEffect(selected) {
        if (selected != null) {
            skipDetailCloseAnimation = false
            if (runtimeState.pendingGridRestoreIndex != null) {
                runtimeState.pendingGridRestoreArmed = true
                runtimeState.homeScrollAnchorIndexes = emptyMap()
            }
        }
    }

    // 从栏目详情返回时，预测性返回手势的目标是记录的父级栏目页而不是首页。
    val backTargetState = remember(selected) { selected.predictiveBackTarget() }
    val navigationTransition = rememberHostPredictiveBackTransition(
        targetState = selected,
        backEnabled = selected != null,
        backTargetState = backTargetState,
        onBack = { closeSelectedDetail() },
        label = "home_host_switch"
    )

    val pendingGridRestoreIndex = runtimeState.pendingGridRestoreIndex
    val pendingGridRestoreOffset = runtimeState.pendingGridRestoreOffset
    val pendingGridRestoreKey = runtimeState.pendingGridRestoreKey
    val pendingGridRestoreArmed = runtimeState.pendingGridRestoreArmed
    val homeScrollAnchorIndexes = runtimeState.homeScrollAnchorIndexes
    LaunchedEffect(
        selected,
        pendingGridRestoreIndex,
        pendingGridRestoreKey,
        pendingGridRestoreArmed,
        homeScrollAnchorIndexes
    ) {
        val restoreIndex = pendingGridRestoreIndex ?: return@LaunchedEffect
        if (selected != null) return@LaunchedEffect
        if (!pendingGridRestoreArmed) return@LaunchedEffect
        val restoreKey = pendingGridRestoreKey
        val resolvedIndex = restoreKey?.let { homeScrollAnchorIndexes[it] }
        if (restoreKey != null && resolvedIndex == null && homeScrollAnchorIndexes.isEmpty()) {
            return@LaunchedEffect
        }
        gridState.restoreHostScrollPosition(
            HostScrollPosition(
                index = restoreIndex,
                offset = pendingGridRestoreOffset,
                key = restoreKey
            ),
            resolvedIndex = resolvedIndex
        )
        val radarRestoreIndex = runtimeState.pendingRadarPlaylistRestoreIndex
        if (radarRestoreIndex != null) {
            runtimeState.radarPlaylistListState.restoreHostScrollPosition(
                HostScrollPosition(
                    index = radarRestoreIndex,
                    offset = runtimeState.pendingRadarPlaylistRestoreOffset
                )
            )
        }
        clearPendingHomeScrollRestore()
    }
    val suppressRestoredSceneEntry = rememberMainTabSceneRestoredEntry()
    val detailCloseRootRevealFraction =
        navigationTransition.animateMainTabDetailCloseRootRevealFraction(
            navigationDepth = { item -> item.navigationDepth },
            label = "home_host_detail_close"
        )

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
        navigationTransition.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (
                    shouldSuppressRestoredMainTabHostEntry(
                        restoredEntry = suppressRestoredSceneEntry,
                        initialDepth = initialState.navigationDepth,
                        targetDepth = targetState.navigationDepth
                    )
                ) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (targetState == null && skipDetailCloseAnimation) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    advancedGlassHostNavigationTransition(
                        forward = targetState.navigationDepth > initialState.navigationDepth,
                        coherentFeedbackEnabled = coherentFeedbackEnabled,
                        targetContentZIndex = targetState.navigationDepth.toFloat()
                    )
                }.using(SizeTransform(clip = true))
            }
        ) { current ->
            val suppressRestoredSceneMotion = shouldSuppressRestoredMainTabHostEntry(
                restoredEntry = suppressRestoredSceneEntry,
                initialDepth = navigationTransition.currentState.navigationDepth,
                targetDepth = navigationTransition.targetState.navigationDepth
            )
            val sceneMotion = if (suppressRestoredSceneMotion) {
                AdvancedGlassSceneMotion.None
            } else {
                navigationTransition.animateAdvancedGlassSceneMotion(
                    sceneState = current,
                    coherentFeedbackEnabled = coherentFeedbackEnabled,
                    navigationDepth = { item -> item.navigationDepth },
                    label = "home_host_scene"
                )
            }
            renderScene(sceneMotion, current.navigationDepth) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (current == null) HomeStage(
                        runtimeState.stage, offlineMode, onOpenSettings = { onOpenHomeSettings(SettingsPage.Personalization) },
                        pageModifier = Modifier.clipMainTabDetailCloseRoot(detailCloseRootRevealFraction)
                    ) {
                        Box(Modifier.fillMaxSize().clipMainTabDetailCloseRoot(detailCloseRootRevealFraction)) {
                            HomeScreen(
                                onOpenLanguageSettings = { onOpenHomeSettings(SettingsPage.Language) },
                                onOpenGeneralSettings = { onOpenHomeSettings(SettingsPage.General) },
                                onOpenAccounts = { onOpenHomeSettings(SettingsPage.Accounts) },
                                showContinueCard = showContinueCard,
                                showTrendingCard = showTrendingCard,
                                showRadarCard = showRadarCard,
                                showRecommendedCard = showRecommendedCard,
                                showPodcastCard = showPodcastCard,
                                showBilibiliCard = showBilibiliCard,
                                usageEntries = homeUsageEntries,
                                usageLoaded = homeUsageLoaded,
                                offlineMode = offlineMode,
                                continueListState = runtimeState.continueListState,
                                gridState = gridState,
                                radarPlaylistListState = runtimeState.radarPlaylistListState,
                                topAppBarState = runtimeState.topAppBarState,
                                onScrollAnchorIndexesChanged = { indexes ->
                                    if (runtimeState.homeScrollAnchorIndexes != indexes) {
                                        runtimeState.homeScrollAnchorIndexes = indexes
                                    }
                                },
                                onItemClick = { pl ->
                                    if (selected != null) return@HomeScreen
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = pl.id,
                                            name = pl.name,
                                            picUrl = pl.picUrl,
                                            trackCount = pl.trackCount,
                                            source = "netease"
                                        )
                                    }
                                    openHomeSelectedItem(HomeSelectedItem.Netease(pl))
                                },
                                onYouTubeCreatorClick = onYouTubeCreatorClick,
                                onYouTubeMusicPlaylistClick = { pl ->
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = stableYouTubeMusicId(
                                                pl.playlistId.ifBlank { pl.browseId }
                                            ),
                                            name = pl.title,
                                            picUrl = pl.coverUrl,
                                            trackCount = pl.trackCount,
                                            source = "youtubeMusic",
                                            browseId = pl.browseId,
                                            playlistId = pl.playlistId
                                        )
                                    }
                                    openHomeSelectedItem(HomeSelectedItem.YouTubeMusic(pl))
                                },
                                onOpenRecent = { entry ->
                                    if (selected != null) return@HomeScreen
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    AppContainer.launchBackgroundIo {
                                        AppContainer.playlistUsageRepo.recordOpen(
                                            id = entry.id,
                                            name = entry.name,
                                            picUrl = entry.picUrl,
                                            trackCount = entry.trackCount,
                                            source = entry.source,
                                            fid = entry.fid ?: 0L,
                                            mid = entry.mid ?: 0L,
                                            browseId = entry.browseId,
                                            playlistId = entry.playlistId,
                                            subtype = entry.subtype,
                                            subtitle = entry.subtitle,
                                            updateLastOpened = false
                                        )
                                    }
                                    openRecent(entry, context, ::openHomeSelectedItem)
                                },
                                onSongClick = onSongClick,
                                onBiliMusicRankMore = { activeRankType ->
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    // 记住用户点开「查看全部」时首页选中的榜单类型，详情页据此对齐
                                    biliMusicRankTypeKey = activeRankType.cacheKey
                                    openHomeSelectedItem(HomeSelectedItem.BiliMusicRank)
                                },
                                onBiliMusicHotMore = {
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    openHomeSelectedItem(HomeSelectedItem.BiliMusicHot)
                                },
                                onBiliMusicRankPlay = { videos, index ->
                                    onPlayBiliAudioWithSourceRoute(videos, index, null)
                                },
                                onBiliMusicHotPlay = { videos, index ->
                                    onPlayBiliAudioWithSourceRoute(videos, index, null)
                                },
                                onNeteaseSongSectionMore = { source ->
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    openHomeSelectedItem(HomeSelectedItem.NeteaseSongSection(source))
                                },
                                onNeteasePlaylistSectionMore = { source ->
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    openHomeSelectedItem(HomeSelectedItem.NeteasePlaylistSection(source))
                                },
                                onPodcastSectionMore = { source ->
                                    if (selected != null) return@HomeScreen
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    openHomeSelectedItem(HomeSelectedItem.NeteasePodcastSection(source))
                                },
                                onPodcastClick = { radio ->
                                    if (selected != null) return@HomeScreen
                                    skipDetailCloseAnimation = false
                                    captureHomeScrollPosition()
                                    openHomeSelectedItem(HomeSelectedItem.NeteasePodcast(radio))
                                }
                            )
                        }
                    } else {
                        when (current) {
                            is HomeSelectedItem.NeteasePodcastSection -> {
                                NeteaseHomePodcastListScreen(
                                    source = current.source,
                                    listState = runtimeState.podcastSectionListState(current.source),
                                    onBack = { closeSelectedDetail() },
                                    onPodcastClick = { radio ->
                                        openHomeSelectedItem(
                                            HomeSelectedItem.NeteasePodcast(radio, current.source)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.NeteasePodcast -> {
                                NeteasePodcastDetailScreen(
                                    radio = current.radio,
                                    onBack = { closeSelectedDetail() },
                                    onSongClick = { programs, index ->
                                        onSongClickWithSourceRoute(
                                            programs.map { it.toSongItem() },
                                            index,
                                            null
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.NeteaseAlbumList -> {
                                NeteaseAlbumDetailScreen(
                                    album = current.album,
                                    onBack = { selected = null },
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(
                                            songs,
                                            index,
                                            neteaseAlbumSourceRoute(current.album)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.Netease -> {
                                NeteasePlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = { selected = null },
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(
                                            songs,
                                            index,
                                            neteasePlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.Local -> {
                                LocalPlaylistDetailScreen(
                                    playlistId = current.playlistId,
                                    onBack = ::closeSelectedDetail,
                                    onDeleted = ::closeDeletedLocalPlaylist,
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(
                                            songs,
                                            index,
                                            localPlaylistSourceRoute(current.playlistId)
                                        )
                                    },
                                    offlineMode = offlineMode,
                                    onPlayBiliParts = { info, index, coverUrl ->
                                        onPlayBiliPartsWithSourceRoute(
                                            info, index, coverUrl, localPlaylistSourceRoute(current.playlistId)
                                        )
                                    }
                                )
                            }

                            is HomeSelectedItem.LocalArtist -> {
                                LocalArtistDetailScreen(
                                    artistName = current.artistName,
                                    onBack = ::closeSelectedDetail,
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.Bili -> {
                                BiliPlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = { selected = null },
                                    onPlayAudio = { videos, index ->
                                        onPlayBiliAudioWithSourceRoute(
                                            videos,
                                            index,
                                            biliPlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    onPlayParts = { videoInfo, index, coverUrl ->
                                        onPlayBiliPartsWithSourceRoute(
                                            videoInfo,
                                            index,
                                            coverUrl,
                                            biliPlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.YouTubeMusic -> {
                                YouTubeMusicPlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = { selected = null },
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.BiliMusicRank -> {
                                BiliMusicRankDetailScreen(
                                    onBack = { selected = null },
                                    onPlay = { videos, index ->
                                        onPlayBiliAudioWithSourceRoute(videos, index, null)
                                    },
                                    offlineMode = offlineMode,
                                    activeRankType = biliMusicRankType,
                                    onRankTypeSelected = { biliMusicRankTypeKey = it.cacheKey }
                                )
                            }

                            HomeSelectedItem.BiliMusicHot -> {
                                BiliMusicHotDetailScreen(
                                    onBack = { selected = null },
                                    onPlay = { videos, index ->
                                        onPlayBiliAudioWithSourceRoute(videos, index, null)
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.NeteaseSongSection -> {
                                NeteaseHomeSongListScreen(
                                    source = current.source,
                                    onBack = { selected = null },
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(songs, index, null)
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.NeteasePlaylistSection -> {
                                NeteaseHomePlaylistListScreen(
                                    source = current.source,
                                    onBack = { selected = null },
                                    gridState = runtimeState.playlistSectionGridState(current.source),
                                    onPlaylistClick = { playlist ->
                                        if (selected != current) return@NeteaseHomePlaylistListScreen
                                        skipDetailCloseAnimation = false
                                        captureHomeScrollPosition()
                                        openHomeSelectedItem(
                                            HomeSelectedItem.NeteasePlaylistSectionDetail(
                                                playlist = playlist,
                                                parentSource = current.source
                                            )
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }

                            is HomeSelectedItem.NeteasePlaylistSectionDetail -> {
                                NeteasePlaylistDetailScreen(
                                    playlist = current.playlist,
                                    onBack = { closeSelectedDetail() },
                                    onSongClick = { songs, index ->
                                        onSongClickWithSourceRoute(
                                            songs,
                                            index,
                                            neteasePlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val homeSelectedItemSaver = mapSaver<HomeSelectedItem?>(
    save = { item -> item?.saveState().orEmpty() },
    restore = { saved -> restoreSavedByType(saved, homeSelectedItemRestorers) }
)

private val homeSelectedItemRestorers: Map<String, (Map<String, Any?>) -> HomeSelectedItem?> = mapOf(
    "local" to { saved -> saved.savedNumber("playlistId")?.toLong()?.let(HomeSelectedItem::Local) },
    "localArtist" to { saved -> saved.savedNonBlankString("artistName")?.let(HomeSelectedItem::LocalArtist) },
    "neteaseAlbum" to { saved -> restoreAlbumSummary(saved.savedMap("album"))?.let(HomeSelectedItem::NeteaseAlbumList) },
    "neteasePodcast" to { saved ->
        val id = saved.savedNumber("id")?.toLong()
        val name = saved.savedNonBlankString("name")
        if (id != null && id > 0L && name != null) {
            HomeSelectedItem.NeteasePodcast(
                NeteasePodcastRadio(
                    id = id,
                    name = name,
                    coverUrl = saved["coverUrl"] as? String,
                    creatorName = saved["creatorName"] as? String ?: "",
                    description = saved["description"] as? String,
                    category = saved["category"] as? String,
                    programCount = saved.savedNumber("programCount")?.toInt() ?: 0,
                    subCount = saved.savedNumber("subCount")?.toLong() ?: 0L,
                    playCount = saved.savedNumber("playCount")?.toLong() ?: 0L,
                    rcmdText = saved["rcmdText"] as? String
                ),
                parentSource = saved.savedNonBlankString("parentSource")
                    ?.let { name -> NeteaseHomePodcastSource.entries.firstOrNull { it.name == name } }
            )
        } else {
            null
        }
    },
    "netease" to { saved -> restorePlaylistSummary(saved.savedMap("playlist"))?.let(HomeSelectedItem::Netease) },
    "bili" to { saved -> restoreBiliPlaylist(saved.savedMap("playlist"))?.let(HomeSelectedItem::Bili) },
    "ytmusic" to { saved -> restoreYouTubeMusicPlaylist(saved.savedMap("playlist"))?.let(HomeSelectedItem::YouTubeMusic) },
    "biliMusicRank" to { _ -> HomeSelectedItem.BiliMusicRank },
    "biliMusicHot" to { _ -> HomeSelectedItem.BiliMusicHot },
    "neteaseSongSection" to { saved ->
        saved.savedNonBlankString("source")
            ?.let { name -> NeteaseHomeSongSource.entries.firstOrNull { it.name == name } }
            ?.let(HomeSelectedItem::NeteaseSongSection)
    },
    "neteasePlaylistSection" to { saved ->
        saved.savedNonBlankString("source")
            ?.let { name -> NeteaseHomePlaylistSource.entries.firstOrNull { it.name == name } }
            ?.let(HomeSelectedItem::NeteasePlaylistSection)
    },
    "neteasePodcastSection" to { saved ->
        saved.savedNonBlankString("source")
            ?.let { name -> NeteaseHomePodcastSource.entries.firstOrNull { it.name == name } }
            ?.let(HomeSelectedItem::NeteasePodcastSection)
    },
    "neteasePlaylistSectionDetail" to { saved ->
        val playlist = restorePlaylistSummary(saved.savedMap("playlist"))
        val parentSource = saved.savedNonBlankString("source")
            ?.let { name -> NeteaseHomePlaylistSource.entries.firstOrNull { it.name == name } }
        if (playlist != null && parentSource != null) {
            HomeSelectedItem.NeteasePlaylistSectionDetail(
                playlist = playlist,
                parentSource = parentSource
            )
        } else {
            null
        }
    }
)

private fun biliMusicRankTypeOf(cacheKey: String): BiliMusicRankType =
    BiliMusicRankType.entries.firstOrNull { it.cacheKey == cacheKey } ?: BiliMusicRankType.HOT

/** 根据 UsageEntry 分发到不同平台详情 */
private fun openRecent(
    entry: UsageEntry,
    context: Context,
    onSelected: (HomeSelectedItem) -> Unit
) {
    recentSelectedItem(entry, context)?.let(onSelected)
}

internal fun recentSelectedItem(entry: UsageEntry, context: Context? = null): HomeSelectedItem? {
    val resolved = if (entry.source == PlaylistUsageRepository.SOURCE_LOCAL) {
        entry.copy(id = resolveLocalPlaylistUsageId(entry, context))
    } else {
        entry
    }
    return recentSelectedItemFactories[entry.source.lowercase()]?.invoke(resolved)
}

private val recentSelectedItemFactories: Map<String, (UsageEntry) -> HomeSelectedItem?> = mapOf(
    "netease" to ::recentNeteaseItem,
    "neteasealbum" to ::recentNeteaseAlbumItem,
    "local" to { entry -> HomeSelectedItem.Local(entry.id) },
    PlaylistUsageRepository.SOURCE_LOCAL_ARTIST.lowercase() to { entry -> HomeSelectedItem.LocalArtist(entry.name) },
    "bili" to ::recentBiliItem,
    "youtubemusic" to ::recentYouTubeMusicItem
)

private fun recentNeteaseItem(entry: UsageEntry): HomeSelectedItem = HomeSelectedItem.Netease(
    PlaylistSummary(
        id = entry.id,
        name = entry.name,
        picUrl = entry.picUrl.orEmpty(),
        playCount = 0L,
        trackCount = entry.trackCount
    )
)

private fun recentNeteaseAlbumItem(entry: UsageEntry): HomeSelectedItem = HomeSelectedItem.NeteaseAlbumList(
    AlbumSummary(
        id = entry.id,
        name = entry.name,
        picUrl = entry.picUrl.orEmpty(),
        size = entry.trackCount
    )
)

private fun recentBiliItem(entry: UsageEntry): HomeSelectedItem = HomeSelectedItem.Bili(
    BiliPlaylist(
        mediaId = entry.id,
        title = entry.name,
        coverUrl = entry.picUrl.orEmpty(),
        count = entry.trackCount,
        fid = entry.fid ?: 0L,
        mid = entry.mid ?: 0L,
        kind = biliPlaylistKindOrDefault(entry.subtype),
        subtitle = entry.subtitle.orEmpty()
    )
)

private fun recentYouTubeMusicItem(entry: UsageEntry): HomeSelectedItem? {
    val browseId = recentYouTubeMusicBrowseId(entry) ?: return null
    return HomeSelectedItem.YouTubeMusic(
        YouTubeMusicPlaylist(
            browseId = browseId,
            playlistId = entry.playlistId.orEmpty().ifBlank { browseId.removePrefix(YOUTUBE_PLAYLIST_BROWSE_PREFIX) },
            title = entry.name,
            subtitle = "",
            coverUrl = entry.picUrl.orEmpty(),
            trackCount = entry.trackCount
        )
    )
}

private fun recentYouTubeMusicBrowseId(entry: UsageEntry): String? =
    entry.browseId?.takeIf(String::isNotBlank)
        ?: entry.playlistId?.takeIf(String::isNotBlank)
            ?.let { YOUTUBE_PLAYLIST_BROWSE_PREFIX + it.removePrefix(YOUTUBE_PLAYLIST_BROWSE_PREFIX) }

private const val YOUTUBE_PLAYLIST_BROWSE_PREFIX = "VL"
