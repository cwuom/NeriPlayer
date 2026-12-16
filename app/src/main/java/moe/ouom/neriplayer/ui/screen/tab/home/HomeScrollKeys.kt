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
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.home/HomeScrollKeys
 * Created: 2026/10/16
 */

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import java.util.Locale
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource

/**
 * 首页滚动锚点 key。LazyGrid item 的 key 需要在重组之间保持稳定，
 * 这些常量集中放在这里，便于与 HomeScreen.kt 中的使用点保持一致。
 *
 * 使用 internal 而非 private：这些声明与 HomeScreen.kt 中的使用点分属不同文件，
 * 而 Kotlin 没有包私有可见性。
 */

internal const val HomeScrollKeyContinueHeader = "home:continue:header"
internal const val HomeScrollKeyContinueContent = "home:continue:content"
internal const val HomeScrollKeyNeteaseRadarPlaylists = "home:netease:radar-playlists"
internal const val HomeScrollKeyNeteaseRadarPlaylistsHeader = "$HomeScrollKeyNeteaseRadarPlaylists:header"
internal const val HomeScrollKeyNeteaseRadarPlaylistsContent = "$HomeScrollKeyNeteaseRadarPlaylists:content"

internal const val HomeContentTypeHeader = "home:header"
internal const val HomeContentTypeContinue = "home:continue"
internal const val HomeContentTypeContinueCard = "home:continue-card"
internal const val HomeContentTypeSongPager = "home:song-pager"
internal const val HomeContentTypeForYouCards = "home:for-you-cards"
internal const val HomeContentTypeRadarPlaylists = "home:radar-playlists"
internal const val HomeContentTypeRadarPlaylistCard = "home:radar-playlist-card"
internal const val HomeContentTypeBiliHeader = "home:bili-header"
internal const val HomeContentTypeBiliRankHeader = "home:bili-rank-header"
internal const val HomeContentTypeBiliRankStrip = "home:bili-rank-strip"
internal const val HomeContentTypeBiliRankCard = "home:bili-rank-card"
internal const val HomeContentTypeBiliHotStrip = "home:bili-hot-strip"
internal const val HomeContentTypeBiliHotCard = "home:bili-hot-card"
internal const val HomeContentTypePlaylistCard = "home:playlist-card"
internal const val HomeContentTypeLoading = "home:loading"
internal const val HomeContentTypeError = "home:error"

/** 首页唯一的平板断点：页边距、网格和横向卡片一起切换，600-719dp 的窗口不会混用两套密度 */
private val HomeTabletLayoutMinWidth = 720.dp

internal fun isHomeTabletLayout(windowWidth: Dp): Boolean = windowWidth >= HomeTabletLayoutMinWidth

/**
 * 雷达歌单的横向卡片宽度。用固定 dp 而不是按行宽切槽位，
 * 卡片才会随系统显示大小和应用界面缩放等比变化，也不会在槽位数切换处跳变
 */
internal fun homeShelfCardWidth(windowWidth: Dp): Dp =
    if (isHomeTabletLayout(windowWidth)) 172.dp else 148.dp

internal val HomeShelfCardSpacing = 12.dp

/** 首页及其"更多"二级页共用的网格尺寸, 保证两处卡片大小与间距一致 */
internal data class HomeGridSpec(
    val pageHorizontalPadding: Dp,
    val contentPadding: Dp,
    val spacing: Dp,
    val minCellSize: Dp,
    val twoColumnPhone: Boolean
) {
    val columns: GridCells
        get() = if (twoColumnPhone) HomePhoneGridCells(minCellSize) else GridCells.Adaptive(minCellSize)
}

// clean style trades a little density for calmer rhythm: wider gutters, larger tablet tiles
internal fun homeGridSpec(tabletLayout: Boolean, clean: Boolean): HomeGridSpec = HomeGridSpec(
    pageHorizontalPadding = if (tabletLayout) 28.dp else 16.dp,
    contentPadding = if (tabletLayout) 14.dp else 8.dp,
    spacing = when {
        tabletLayout && clean -> 18.dp
        tabletLayout -> 14.dp
        clean -> 14.dp
        else -> 10.dp
    },
    minCellSize = when {
        tabletLayout && clean -> 172.dp
        tabletLayout -> 156.dp
        // two large tiles per row on phones reads calmer than three thumbnails
        clean -> 150.dp
        else -> 120.dp
    },
    twoColumnPhone = clean && !tabletLayout
)

/**
 * 首页 Clean 风格的手机网格：至少两列，避免 20dp 页边距下自适应格只剩一列。
 */
internal class HomePhoneGridCells(minSize: Dp) : GridCells {
    private val adaptive = GridCells.Adaptive(minSize)
    private val twoColumns = GridCells.Fixed(2)

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val sizes = with(adaptive) { calculateCrossAxisCellSizes(availableSize, spacing) }
        // use the measured space so padding and fractional density cannot turn two tiles into one
        return if (sizes.size == 1 && availableSize - spacing >= 2) {
            with(twoColumns) { calculateCrossAxisCellSizes(availableSize, spacing) }
        } else sizes
    }
}

/**
 * 首页滚动锚点 key 生成规则。所有辅助函数都从原始 id / 标题派生 key，
 * 保证相同输入总是得到相同的滚动锚点。
 */

internal fun homeNeteaseSongSectionKey(
    group: String,
    source: NeteaseHomeSongSource
): String {
    return "home:netease:$group:${source.name.lowercase(Locale.ROOT)}"
}

internal fun homeNeteasePlaylistSectionKey(
    source: NeteaseHomePlaylistSource
): String {
    return "home:netease:playlist:${source.name.lowercase(Locale.ROOT)}"
}

internal fun homeNeteasePlaylistScrollKey(
    sectionKey: String,
    id: Long
): String {
    return "$sectionKey:playlist:$id"
}

internal fun homeNeteaseRadarPlaylistScrollKey(id: Long): String {
    return "$HomeScrollKeyNeteaseRadarPlaylists:playlist:$id"
}
