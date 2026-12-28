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
 * File: moe.ouom.neriplayer.ui.screen.tab.home/NeteaseHomeSongListExtras
 * Created: 2026/12/16
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportAddedResult
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportCreatedResult
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseDailyRecommendLoader
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseDailyRecommendPages
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource

/** 歌曲行里封面右缘到行左缘的距离：行内边距 16 + 序号 48 + 封面 48 + 间距 12 */
private val SongRowTextStart = 124.dp

/**
 * 每日推荐二级页多出来的状态：每首歌的推荐理由，以及历史日推的日期切换。
 *
 * [selectedDate] 是用户点选的日期，null 表示今天；[shownDate] 是列表里这些歌真正所属的日期。
 * 两者在切换日期的加载期间不同：标题跟着 [shownDate] 走，免得新日期的标题下面还是旧日期的歌。
 */
@Stable
internal class NeteaseDailyRecommendListState(
    private val loader: NeteaseDailyRecommendPages
) {
    var historyDates by mutableStateOf<List<String>>(emptyList())
        private set
    var selectedDate by mutableStateOf<String?>(null)
    var shownDate by mutableStateOf<String?>(null)
        private set
    var reasons by mutableStateOf<Map<Long, String>>(emptyMap())
        private set

    /**
     * 换日期失败时把选中项退回列表里还显示着的那一天；
     * 同一天刷新失败则什么都不动，旧列表照常可用
     */
    suspend fun load(): Result<List<SongItem>> {
        val target = selectedDate
        return runCatching {
            val page = target?.let { loader.loadHistory(it) } ?: loader.loadToday()
            reasons = page.reasons
            shownDate = target
            page.songs
        }.onFailure { error ->
            if (error !is CancellationException && selectedDate == target) selectedDate = shownDate
        }
    }

    /** 历史日期拿不到（非会员、网络失败）时只是不显示切换条，不影响今天的列表 */
    suspend fun loadHistoryDates() {
        historyDates = try {
            loader.loadHistoryDates()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** 只有「每日推荐」来源有这份状态，其余来源返回 null，页面按原样渲染 */
@Composable
internal fun rememberNeteaseDailyRecommendListState(
    source: NeteaseHomeSongSource,
    offlineMode: Boolean
): NeteaseDailyRecommendListState? {
    if (source != NeteaseHomeSongSource.DAILY_RECOMMEND) return null
    val state = remember { NeteaseDailyRecommendListState(NeteaseDailyRecommendLoader()) }
    LaunchedEffect(state, offlineMode) {
        if (!offlineMode) state.loadHistoryDates()
    }
    return state
}

@Composable
internal fun neteaseHomeSongListTitle(
    source: NeteaseHomeSongSource,
    daily: NeteaseDailyRecommendListState?
): String {
    val date = daily?.shownDate ?: return stringResource(source.titleRes)
    return stringResource(CoreCommonR.string.home_daily_history_title, neteaseDailyDateLabel(date))
}

/** `2026-12-15` 显示成 `12/15`；格式不对时原样显示 */
internal fun neteaseDailyDateLabel(date: String): String {
    val parts = date.split("-")
    val month = parts.getOrNull(1)?.toIntOrNull()
    val day = parts.getOrNull(2)?.toIntOrNull()
    return if (parts.size == 3 && month != null && day != null) "$month/$day" else date
}

/** 「今天 / 12/15 / 12/14 …」切换条，只在拿到历史日期时出现 */
@Composable
internal fun NeteaseDailyHistoryDateRow(state: NeteaseDailyRecommendListState) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "today") {
            FilterChip(
                selected = state.selectedDate == null,
                onClick = { state.selectedDate = null },
                label = { Text(stringResource(CoreCommonR.string.home_daily_history_today)) }
            )
        }
        items(state.historyDates, key = { it }) { date ->
            FilterChip(
                selected = state.selectedDate == date,
                onClick = { state.selectedDate = date },
                label = { Text(neteaseDailyDateLabel(date)) }
            )
        }
    }
}

/** 在歌曲行下方补一行推荐理由（如「超 70% 人播放」），和歌名左对齐 */
@Composable
internal fun NeteaseDailySongRowFrame(reason: String?, row: @Composable () -> Unit) {
    if (reason.isNullOrBlank()) {
        row()
        return
    }
    Column {
        row()
        Text(
            text = reason,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = SongRowTextStart, end = 16.dp, bottom = 12.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/**
 * 二级页的两个导出面板：导出选中的歌、导出整个列表。
 *
 * [scope] 必须是页面的作用域：点了导出面板就关，写歌单、结果提示和撤销都得活过面板
 */
@Composable
internal fun NeteaseHomeSongExportSheets(
    showSelected: Boolean,
    showAll: Boolean,
    songs: List<SongItem>,
    selectedIds: Set<Long>,
    playlists: List<LocalPlaylist>,
    repo: LocalPlaylistRepository,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    onExitSelection: () -> Unit,
    onDismissSelected: () -> Unit,
    onDismissAll: () -> Unit
) {
    if (showSelected) {
        NeteaseHomeSongExportSheet(
            songs = { songs.filter { it.id in selectedIds } },
            count = selectedIds.size,
            createOperation = "createPlaylistFromNeteaseHomeSection",
            exportOperation = "exportSongsFromNeteaseHomeSection",
            playlists = playlists,
            repo = repo,
            snackbarHostState = snackbarHostState,
            scope = scope,
            onDismiss = onDismissSelected,
            onExported = onExitSelection
        )
    }
    if (showAll) {
        NeteaseHomeSongExportSheet(
            songs = { songs },
            count = songs.size,
            createOperation = "createPlaylistFromNeteaseHomeSectionAll",
            exportOperation = "exportAllSongsFromNeteaseHomeSection",
            playlists = playlists,
            repo = repo,
            snackbarHostState = snackbarHostState,
            scope = scope,
            onDismiss = onDismissAll,
            onExported = onDismissAll
        )
    }
}

@Composable
private fun NeteaseHomeSongExportSheet(
    songs: () -> List<SongItem>,
    count: Int,
    createOperation: String,
    exportOperation: String,
    playlists: List<LocalPlaylist>,
    repo: LocalPlaylistRepository,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
    onExported: () -> Unit
) {
    val context = LocalContext.current
    PlaylistExportSheet(
        title = stringResource(CoreCommonR.string.playlist_export_to_local),
        playlists = playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) },
        selectedCount = count,
        onDismissRequest = onDismiss,
        onCreateAndExport = { name ->
            val exported = songs()
            scope.launchLocalPlaylistMutation(
                operation = createOperation,
                onResult = { result ->
                    scope.showPlaylistBatchExportCreatedResult(
                        context = context,
                        snackbarHostState = snackbarHostState,
                        repository = repo,
                        result = result
                    )
                }
            ) {
                repo.createPlaylistWithSongs(name, exported)
            }
            onExported()
        },
        onExportToPlaylist = { playlist ->
            val exported = songs()
            scope.launchLocalPlaylistMutation(
                operation = exportOperation,
                onResult = { result ->
                    scope.showPlaylistBatchExportAddedResult(
                        context = context,
                        snackbarHostState = snackbarHostState,
                        repository = repo,
                        targetPlaylistId = playlist.id,
                        targetPlaylistName = playlist.name,
                        result = result
                    )
                }
            ) {
                repo.addSongsToPlaylistWithResult(playlist.id, exported)
            }
            onExported()
        }
    )
}
