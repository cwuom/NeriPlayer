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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.home/HomeMajorSectionBlocks
 * Created: 2026/11/20
 */

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.History
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankType
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionIdMapping
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.resolveVisibleHomeSubSectionIds

/**
 * 首页大模块渲染所需的共享上下文。
 */
internal class HomeMajorSectionEnv(
    val ui: HomeUiState,
    val showContinue: Boolean,
    val showTrending: Boolean,
    val showRadar: Boolean,
    val showRecommended: Boolean,
    val showPodcast: Boolean,
    val showBiliMusic: Boolean,
    val showOnlineFeeds: Boolean,
    val usageEntries: List<UsageEntry> = emptyList(),
    val usageLoaded: Boolean = true,
    val localPlaylistUsageLookup: Map<Long, LocalPlaylist> = emptyMap(),
    val downloadedPlaybackCoverCandidates: List<SongItem> = emptyList(),
    val onOpenRecent: (UsageEntry) -> Unit = {},
    val onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    val onItemClick: (PlaylistSummary) -> Unit = {},
    val onYouTubeMusicPlaylistClick: (YouTubeMusicPlaylist) -> Unit = {},
    val onYouTubeCreatorClick: (YouTubeMusicCreatorSummary) -> Unit = {},
    val favoriteSongLookup: FavoriteSongLookup = FavoriteSongLookup(emptyList()),
    val downloadPresenceVersion: Int = 0,
    val favoriteKeys: Set<String> = emptySet(),
    val onFavoriteToggle: (SongItem, Boolean) -> Unit = { _, _ -> },
    val onShowSnackbar: (String) -> Unit = {},
    val offlineMode: Boolean = false,
    val continueListState: LazyListState,
    val radarPlaylistListState: LazyListState,
    val loadingText: String,
    val registerKey: (String) -> String,
    val arrangement: HomeArrangement = HomeArrangement.None,
    val onBiliMusicRankMore: () -> Unit = {},
    val onBiliMusicHotMore: () -> Unit = {},
    val onBiliMusicRankPlay: (List<BiliVideoItem>, Int) -> Unit = { _, _ -> },
    val onBiliMusicHotPlay: (List<BiliVideoItem>, Int) -> Unit = { _, _ -> },
    val onBiliMusicTypeSelected: (moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankType) -> Unit = {},
    val onRetryBiliMusicRank: () -> Unit = {},
    val onRetryBiliMusicHot: () -> Unit = {},
    /** 点击网易云歌曲小模块标题，进入该小模块的详情页。 */
    val onSongSectionMore: (NeteaseHomeSongSource) -> Unit = {},
    /** 点击网易云歌单小模块标题，进入该分类的更多歌单页。 */
    val onPlaylistSectionMore: (NeteaseHomePlaylistSource) -> Unit = {},
    /** 点击首页播客栏目标题，进入该栏目的完整列表。 */
    val onPodcastSectionMore: (NeteaseHomePodcastSource) -> Unit = {},
    /** 点击首页播客卡片进入播客详情。 */
    val onPodcastClick: (moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio) -> Unit = {},
    val mods: HomeMods = HomeMods()
)

/**
 * 渲染「继续播放」大模块。
 */
internal fun LazyGridScope.addHomeContinueBlock(env: HomeMajorSectionEnv) {
    if (!env.showContinue) return
    homeItem(
        key = env.registerKey(HomeScrollKeyContinueHeader),
        span = { GridItemSpan(maxLineSpan) },
        contentType = HomeContentTypeHeader
    ) {
        SectionHeader(
            icon = Icons.Outlined.History,
            title = stringResource(CoreCommonR.string.player_continue)
        )
    }
    homeItem(
        key = env.registerKey(HomeScrollKeyContinueContent),
        span = { GridItemSpan(maxLineSpan) },
        contentType = if (env.usageLoaded) HomeContentTypeContinue else HomeContentTypeLoading
    ) {
        if (env.usageLoaded) {
            ContinueSection(
                items = env.usageEntries.take(HomeContinueEntryLimit),
                localPlaylistLookup = env.localPlaylistUsageLookup,
                localFilesCoverCandidates = env.downloadedPlaybackCoverCandidates,
                onClick = env.onOpenRecent,
                listState = env.continueListState,
                offlineMode = env.offlineMode
            )
        } else {
            SectionLoadingState(env.loadingText)
        }
    }
}

/**
 * 渲染 Bilibili 音乐大模块（版权音乐榜与音乐分区热门）。
 */
internal fun LazyGridScope.addHomeBiliMusicBlock(env: HomeMajorSectionEnv) {
    if (!env.showBiliMusic) return
    addBiliMusicRankSection(
        registerKey = env.registerKey,
        state = env.ui.biliMusicRank,
        onTypeSelected = env.onBiliMusicTypeSelected,
        onMoreClick = env.onBiliMusicRankMore,
        onPlay = env.onBiliMusicRankPlay,
        onRetry = env.onRetryBiliMusicRank,
        offlineMode = env.offlineMode
    )
    addBiliMusicHotSection(
        registerKey = env.registerKey,
        state = env.ui.biliMusicHot,
        onMoreClick = env.onBiliMusicHotMore,
        onPlay = env.onBiliMusicHotPlay,
        onRetry = env.onRetryBiliMusicHot,
        offlineMode = env.offlineMode
    )
}

/**
 * 渲染「热力与榜单」大模块的网易云部分。
 */
internal fun LazyGridScope.addHomeTrendingBlock(env: HomeMajorSectionEnv) {
    if (!env.showTrending || !env.showOnlineFeeds) return
    val visibleIds = resolveVisibleHomeSubSectionIds(
        defaults = HomeTrendingSubSectionIds.DEFAULT_ORDER,
        order = env.ui.layout.trendingOrder,
        hidden = env.ui.layout.trendingHidden
    )
    visibleIds.forEach { id ->
        val source = HomeSectionIdMapping.trendingSourceOf(id) ?: return@forEach
        val sectionState = env.ui.trendingSongSections.firstOrNull { it.source == source }
            ?.takeUnless { it.section.hidden }
            ?: return@forEach
        addNeteaseSongSection(
            sectionKey = homeNeteaseSongSectionKey(group = "trending", source = source),
            registerKey = env.registerKey,
            sectionState = sectionState,
            icon = neteaseSongSectionIcon(source),
            loadingText = env.loadingText,
            onSongClick = env.onSongClick,
            favoriteSongLookup = env.favoriteSongLookup,
            downloadPresenceVersion = env.downloadPresenceVersion,
            onFavoriteToggle = env.onFavoriteToggle,
            onShowSnackbar = env.onShowSnackbar,
            offlineMode = env.offlineMode,
            onHeaderClick = { env.onSongSectionMore(source) }
        )
    }
}

/**
 * 渲染「私人雷达」大模块的网易云部分。
 */
internal fun LazyGridScope.addHomeRadarBlock(env: HomeMajorSectionEnv) {
    if (!env.showRadar || !env.showOnlineFeeds) return
    val visibleIds = resolveVisibleHomeSubSectionIds(
        defaults = HomeRadarSubSectionIds.DEFAULT_ORDER,
        order = env.ui.layout.radarOrder,
        hidden = env.ui.layout.radarHidden
    )
    homeRadarRenderGroups(visibleIds).forEach { group ->
        val id = group.first()
        if (id == HomeRadarSubSectionIds.RADAR_PLAYLISTS) {
            addHomeRadarPlaylistBlock(env)
            return@forEach
        }
        if (id in HomeForYouSubSectionIds) {
            addHomeForYouBlock(env, group)
            return@forEach
        }
        val source = HomeSectionIdMapping.radarSourceOf(id) ?: return@forEach
        val sectionState = env.ui.radarSongSections.firstOrNull { it.source == source }
            ?.takeUnless { it.section.hidden }
            ?: return@forEach
        addNeteaseSongSection(
            sectionKey = homeNeteaseSongSectionKey(group = "radar", source = source),
            registerKey = env.registerKey,
            sectionState = sectionState,
            icon = neteaseSongSectionIcon(source),
            loadingText = env.loadingText,
            onSongClick = env.onSongClick,
            favoriteSongLookup = env.favoriteSongLookup,
            downloadPresenceVersion = env.downloadPresenceVersion,
            onFavoriteToggle = env.onFavoriteToggle,
            onShowSnackbar = env.onShowSnackbar,
            offlineMode = env.offlineMode,
            onHeaderClick = { env.onSongSectionMore(source) }
        )
    }
}

/** 以卡片而不是歌曲列表呈现的雷达小模块 */
internal val HomeForYouSubSectionIds = setOf(
    HomeRadarSubSectionIds.DAILY_RECOMMEND,
    HomeRadarSubSectionIds.PRIVATE_FM
)

/**
 * 把雷达小模块切成渲染分组：相邻的卡片类小模块并成一组（平板上并排成一行），
 * 其余各自一组。顺序完全沿用用户在设置里排的顺序。
 */
internal fun homeRadarRenderGroups(visibleIds: List<String>): List<List<String>> {
    val groups = ArrayList<MutableList<String>>()
    visibleIds.forEach { id ->
        val last = groups.lastOrNull()
        if (id in HomeForYouSubSectionIds && last != null && last.first() in HomeForYouSubSectionIds) {
            last += id
        } else {
            groups += mutableListOf(id)
        }
    }
    return groups
}

/** 渲染「每日推荐」「私人漫游」卡片；这两个来源都要登录，未登录时状态里没有它们，直接不渲染 */
internal fun LazyGridScope.addHomeForYouBlock(env: HomeMajorSectionEnv, ids: List<String>) {
    val sources = ids.mapNotNull { id ->
        val source = HomeSectionIdMapping.radarSourceOf(id) ?: return@mapNotNull null
        env.ui.radarSongSections.firstOrNull { it.source == source }
            ?.takeUnless { it.section.hidden }
            ?.source
    }
    if (sources.isEmpty()) return
    homeItem(
        key = env.registerKey(homeNeteaseSongSectionKey(group = "radar", source = sources.first()) + ":card"),
        span = { GridItemSpan(maxLineSpan) },
        contentType = HomeContentTypeForYouCards
    ) {
        HomeForYouCards(sources = sources, env = env)
    }
}

internal fun LazyGridScope.addHomeRadarPlaylistBlock(env: HomeMajorSectionEnv) {
    val radarPlaylistState: HomeSectionState<PlaylistSummary> = env.ui.radarPlaylists
    homeItem(
        key = env.registerKey(HomeScrollKeyNeteaseRadarPlaylistsHeader),
        span = { GridItemSpan(maxLineSpan) },
        contentType = HomeContentTypeHeader
    ) {
        SectionHeader(
            icon = Icons.Outlined.Explore,
            title = stringResource(CoreCommonR.string.home_netease_radar_playlists)
        )
    }
    sectionContent(
        section = radarPlaylistState,
        loadingText = env.loadingText,
        errorDetail = radarPlaylistState.error,
        keyPrefix = HomeScrollKeyNeteaseRadarPlaylists,
        registerKey = env.registerKey
    ) {
        homeItem(
            key = env.registerKey(HomeScrollKeyNeteaseRadarPlaylistsContent),
            span = { GridItemSpan(maxLineSpan) },
            contentType = HomeContentTypeRadarPlaylists
        ) {
            RadarPlaylistStrip(
                playlists = radarPlaylistState.items,
                favoriteKeys = env.favoriteKeys,
                listState = env.radarPlaylistListState,
                onClick = env.onItemClick,
                onShowSnackbar = env.onShowSnackbar,
                offlineMode = env.offlineMode
            )
        }
    }
}

/**
 * 渲染「推荐歌单」大模块的网易云部分。
 */
internal fun LazyGridScope.addHomeRecommendedBlock(env: HomeMajorSectionEnv) {
    if (!env.showRecommended || !env.showOnlineFeeds) return
    val visibleIds = resolveVisibleHomeSubSectionIds(
        defaults = HomeRecommendedSubSectionIds.DEFAULT_ORDER,
        order = env.ui.layout.recommendedOrder,
        hidden = env.ui.layout.recommendedHidden
    )
    visibleIds.forEach { id ->
        val source = HomeSectionIdMapping.recommendedSourceOf(id) ?: return@forEach
        val sectionState = env.ui.playlistSections.firstOrNull { it.source == source }
            ?.takeUnless { it.section.hidden }
            ?: return@forEach
        addNeteasePlaylistSection(
            sectionKey = homeNeteasePlaylistSectionKey(source),
            registerKey = env.registerKey,
            sectionState = sectionState,
            loadingText = env.loadingText,
            favoriteKeys = env.favoriteKeys,
            onItemClick = env.onItemClick,
            onShowSnackbar = env.onShowSnackbar,
            offlineMode = env.offlineMode,
            onHeaderClick = { env.onPlaylistSectionMore(source) }
        )
    }
}
