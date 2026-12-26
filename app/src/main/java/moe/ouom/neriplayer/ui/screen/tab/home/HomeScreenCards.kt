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

import androidx.compose.runtime.key
import androidx.compose.ui.unit.Dp
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Radar
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.component.song.SongTitle
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest
import moe.ouom.neriplayer.util.format.formatPlayCount
import kotlin.math.ceil
import kotlin.math.min

@Composable
internal fun SectionLoadingState(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SectionErrorState(detail: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = detail,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = stringResource(CoreCommonR.string.home_retry_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 序号居中占一格, 和卡片左缘拉开距离, 两位数时也不贴边 */
@Composable
private fun SongRowIndex(index: Int?) {
    if (index == null) return
    Text(
        text = index.toString(),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .width(28.dp)
            .padding(end = 6.dp),
        maxLines = 1,
        overflow = TextOverflow.Clip
    )
}

@Composable
private fun SongRowMini(
    index: Int?,
    song: SongItem,
    onClick: () -> Unit,
    isFavorite: Boolean,
    downloadPresenceVersion: Int,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    val coverUrl = rememberOnlineSongRowCoverUrl(song, downloadPresenceVersion)
    val coverRequest = remember(context, coverUrl, offlineMode) {
        coverUrl?.let { url ->
            fastScrollableImageRequest(
                context = context,
                data = url,
                sizePx = 128,
                offlineMode = offlineMode
            )
        }
    }
    val subtitle = remember(song.artist, song.customArtist, song.album, context) {
        listOfNotNull(
            song.displayArtist().takeIf { it.isNotBlank() },
            song.displayAlbum(context).takeIf { it.isNotBlank() }
        ).joinToString(" / ")
    }
    var showMenu by remember { mutableStateOf(false) }
    var menuMounted by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(neriRoundedShape(8.dp))
            .clickable { onClick() }
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SongRowIndex(index)

        if (coverRequest != null) {
            AsyncImage(
                model = coverRequest,
                contentDescription = song.displayName(),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(44.dp)
                    .aspectRatio(1f)
                    .clip(neriRoundedShape(8.dp))
            )
            Spacer(Modifier.width(10.dp))
        } else {
            Spacer(Modifier.width(10.dp))
        }

        Column(
            Modifier
                .weight(1f)
                .padding(end = 4.dp)
        ) {
            SongTitle(song.displayName(), song.modInfo?.badges, MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Box {
            IconButton(
                onClick = {
                    menuMounted = true
                    showMenu = true
                },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(CoreCommonR.string.common_more_actions),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (menuMounted || showMenu) {
                SongRowMiniMenu(
                    expanded = showMenu,
                    song = song,
                    isFavorite = isFavorite,
                    onDismiss = { showMenu = false },
                    onFavoriteToggle = onFavoriteToggle,
                    onShowSnackbar = onShowSnackbar
                )
            }
        }
    }
}

@Composable
internal fun SongRowMiniMenu(
    expanded: Boolean,
    song: SongItem,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onShowSnackbar: (String) -> Unit
) {
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberStorageSafeScope()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.local_playlist_play_next)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    contentDescription = null
                )
            },
            onClick = {
                PlayerManager.addToQueueNext(song)
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.playlist_add_to_end)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                    contentDescription = null
                )
            },
            onClick = {
                PlayerManager.addToQueueEnd(song)
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (isFavorite) {
                            CoreCommonR.string.favorite_remove
                        } else {
                            CoreCommonR.string.favorite_add
                        }
                    )
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = if (isFavorite) {
                        Icons.Filled.Favorite
                    } else {
                        Icons.Outlined.FavoriteBorder
                    },
                    contentDescription = null
                )
            },
            onClick = {
                onFavoriteToggle(song, isFavorite)
                onDismiss()
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(CoreCommonR.string.action_copy_song_info)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null
                )
            },
            onClick = {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipEntry(
                            ClipData.newPlainText("text", buildHomeSongInfo(song))
                        )
                    )
                    onShowSnackbar(composeResources.getString(CoreCommonR.string.toast_copied))
                }
                onDismiss()
            }
        )
        ModMenuItems(song) { onDismiss() }
    }
}

@Composable
private fun NeteasePlaylistFavoriteMenu(
    expanded: Boolean,
    playlist: PlaylistSummary,
    isFavorite: Boolean,
    offlineMode: Boolean,
    onDismiss: () -> Unit,
    onShowSnackbar: (String) -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = {
                Text(
                    if (isFavorite) {
                        stringResource(CoreCommonR.string.home_unfavorite_playlist)
                    } else {
                        stringResource(CoreCommonR.string.home_favorite_playlist)
                    }
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = if (isFavorite) {
                        Icons.Filled.Favorite
                    } else {
                        Icons.Outlined.FavoriteBorder
                    },
                    contentDescription = null
                )
            },
            onClick = {
                onDismiss()
                val success = if (isFavorite) CoreCommonR.string.home_unfavorited else CoreCommonR.string.favorite_success
                scope.launch {
                    val result = AppContainer.neteasePlaylistFavoriteSync.setFavorite(
                        playlist = FavoritePlaylist(
                            id = playlist.id,
                            name = playlist.name,
                            coverUrl = playlist.picUrl,
                            trackCount = playlist.trackCount,
                            source = "netease",
                            songs = emptyList()
                        ),
                        favorite = !isFavorite,
                        offlineMode = offlineMode
                    ) { onShowSnackbar(resources.getString(success)) }
                    result.errorMessage?.let { onShowSnackbar(resources.getString(it)) }
                }
            }
        )
        ModMenuItems(playlist.modSubject(), onDismiss)
    }
}

@Composable
internal fun RadarPlaylistStrip(
    playlists: List<PlaylistSummary>,
    favoriteKeys: Set<String>,
    listState: LazyListState,
    onClick: (PlaylistSummary) -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean
) {
    val cardWidth = homeShelfCardWidth(currentWindowWidthDp())
    LazyRow(
        state = listState,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HomeShelfCardSpacing)
    ) {
        items(
            items = playlists,
            key = { playlist -> homeNeteaseRadarPlaylistScrollKey(playlist.id) },
            contentType = { HomeContentTypeRadarPlaylistCard }
        ) { playlist ->
            RadarPlaylistCard(
                playlist = playlist,
                isFavorite = favoriteKeys.contains("netease:${playlist.id}"),
                onClick = { onClick(playlist) },
                onShowSnackbar = onShowSnackbar,
                offlineMode = offlineMode,
                modifier = Modifier.width(cardWidth)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RadarPlaylistCard(
    playlist: PlaylistSummary,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var menuMounted by remember { mutableStateOf(false) }
    val coverRequest = remember(context, playlist.picUrl, offlineMode) {
        if (playlist.picUrl.isBlank()) {
            null
        } else {
            fastScrollableImageRequest(
                context = context,
                data = playlist.picUrl,
                sizePx = null,
                offlineMode = offlineMode
            )
        }
    }
    val playCountText = remember(context, playlist.playCount) {
        formatPlayCount(context, playlist.playCount)
    }

    Column(
        modifier = modifier
            .clip(neriRoundedShape(8.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    menuMounted = true
                    showMenu = true
                }
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(neriRoundedShape(8.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            if (coverRequest != null) {
                AsyncImage(
                    model = coverRequest,
                    contentDescription = playlist.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Radar,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(42.dp)
                )
            }
            Text(
                text = stringResource(CoreCommonR.string.home_netease_radar_badge),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(neriRoundedShape(8.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.86f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Column(modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp, bottom = 4.dp)) {
            Text(
                text = playlist.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(
                    CoreCommonR.string.home_play_count_format,
                    playCountText,
                    playlist.trackCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }

        if (menuMounted || showMenu) {
            NeteasePlaylistFavoriteMenu(
                expanded = showMenu,
                playlist = playlist,
                isFavorite = isFavorite,
                offlineMode = offlineMode,
                onDismiss = { showMenu = false },
                onShowSnackbar = onShowSnackbar
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistCard(
    playlist: PlaylistSummary,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onShowSnackbar: (String) -> Unit = {},
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var menuMounted by remember { mutableStateOf(false) }
    val cleanStyle = NeriDesign.isClean
    val cardShape = if (cleanStyle) NeriDesign.tokens.cardShape else neriRoundedShape(8.dp)
    val coverRequest = remember(context, playlist.picUrl, offlineMode) {
        fastScrollableImageRequest(
            context = context,
            data = playlist.picUrl,
            sizePx = null,
            offlineMode = offlineMode
        )
    }
    val playCountText = remember(context, playlist.playCount) {
        formatPlayCount(context, playlist.playCount)
    }

    Column(
        modifier = Modifier
            .clip(cardShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    menuMounted = true
                    showMenu = true
                }
            )
    ) {
        if (cleanStyle) {
            val backdropRequest = remember(context, playlist.picUrl, offlineMode) {
                if (playlist.picUrl.isBlank()) {
                    null
                } else {
                    homeFeaturedLabelBackdropRequest(
                        context = context,
                        data = playlist.picUrl,
                        offlineMode = offlineMode
                    )
                }
            }
            HomeFeaturedArtwork(
                model = coverRequest,
                backdropModel = backdropRequest,
                title = playlist.name,
                subtitle = stringResource(
                    CoreCommonR.string.home_play_count_format,
                    playCountText,
                    playlist.trackCount
                ),
                clipToCardShape = false
            )
        } else {
            AsyncImage(
                model = coverRequest,
                contentDescription = playlist.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                        .clip(neriRoundedShape(8.dp))
            )
            Column(modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp, bottom = 4.dp)) {
                Text(
                    text = playlist.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = stringResource(
                        CoreCommonR.string.home_play_count_format,
                        playCountText,
                        playlist.trackCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
            }
        }

        if (menuMounted || showMenu) {
            NeteasePlaylistFavoriteMenu(
                expanded = showMenu,
                playlist = playlist,
                isFavorite = isFavorite,
                offlineMode = offlineMode,
                onDismiss = { showMenu = false },
                onShowSnackbar = onShowSnackbar
            )
        }
    }
}

@Composable
internal fun ResponsiveSongPagerList(
    songs: List<SongItem>,
    onSongClick: (List<SongItem>, Int) -> Unit,
    favoriteSongLookup: FavoriteSongLookup,
    downloadPresenceVersion: Int,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onShowSnackbar: (String) -> Unit,
    offlineMode: Boolean,
    maxVisibleSongs: Int = HomeSongPagerMaxSongs,
    columns: Int = homeSongPagerColumns(currentWindowWidthDp()),
    numbered: Boolean = true
) {
    val rowsPerColumn = HomeSongPagerRowsPerColumn
    val perPage = (columns * rowsPerColumn).coerceAtLeast(1)
    val clean = NeriDesign.isClean
    val overImage = LocalHasCustomBackground.current
    // 背景图上两种风格都给榜单垫一层卡片: 高动效走毛玻璃, 低动效退回半透明底色
    val chartCard = !clean || overImage
    val chartCardShape = if (clean) NeriDesign.tokens.cardShape else HomeSongPagerCardShape
    val chartCardColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(
        alpha = if (overImage) HomeOverImageCardAlpha else 1f
    )

    val visibleCount = min(songs.size, maxVisibleSongs)
    val pageCount = ceil(visibleCount / perPage.toFloat()).toInt().coerceAtLeast(1)
    val pagerState = rememberPagerState(pageCount = { pageCount })

    Column(modifier = Modifier.fillMaxWidth()) {
    HorizontalPager(
        state = pagerState,
        key = { page -> page },
        pageSpacing = 12.dp,
        modifier = Modifier.fillMaxWidth()
    ) { page ->
        val start = page * perPage
        val end = min(start + perPage, visibleCount)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            for (columnIndex in 0 until columns) {
                if (!homeSongPagerColumnHasSongs(start, end, columnIndex, rowsPerColumn)) {
                    // 末页凑不满时空列只占位保持列宽, 不画空卡片
                    Spacer(Modifier.weight(1f))
                    continue
                }
                AdvancedGlassSurface(
                    role = AdvancedGlassRole.SettingsGroup,
                    modifier = Modifier.weight(1f),
                    shape = chartCardShape,
                    fallbackColor = if (chartCard) chartCardColor else Color.Transparent,
                    tintColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    enabled = overImage
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (chartCard) Modifier.padding(vertical = 6.dp) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(if (chartCard) 2.dp else 6.dp)
                ) {
                    for (rowIndex in 0 until rowsPerColumn) {
                        val absoluteIndex = start + (columnIndex * rowsPerColumn + rowIndex)
                        if (absoluteIndex < end) {
                            val song = songs[absoluteIndex]
                            // 换了歌就是另一行，开着的菜单不能落到新来的那首上
                            key(song.stableKey()) {
                                SongRowMini(
                                    index = (absoluteIndex + 1).takeIf { numbered },
                                    song = song,
                                    onClick = { onSongClick(songs, absoluteIndex) },
                                    isFavorite = favoriteSongLookup.contains(song),
                                    downloadPresenceVersion = downloadPresenceVersion,
                                    onFavoriteToggle = onFavoriteToggle,
                                    onShowSnackbar = onShowSnackbar,
                                    offlineMode = offlineMode
                                )
                            }
                        } else {
                            Spacer(Modifier.height(0.dp))
                        }
                    }
                }
                }
            }
        }
    }
    if (pageCount > 1) {
        // 用页码点提示可以横滑, 不露出下一页的内容
        HomePagerDots(
            pageCount = pageCount,
            currentPage = { pagerState.currentPage },
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 10.dp)
        )
    }
    }
}

private fun homeSongPagerColumns(window: Dp): Int = when {
    window >= 840.dp -> 3
    window >= 600.dp -> 2
    else -> 1
}

internal fun homeSongPagerColumnHasSongs(
    pageStart: Int,
    pageEnd: Int,
    columnIndex: Int,
    rowsPerColumn: Int
): Boolean = pageStart + columnIndex * rowsPerColumn < pageEnd

private const val HomeSongPagerRowsPerColumn = 4
internal const val HomeSongPagerMaxSongs = 28
// 背景图上的容器底色: 低动效时直接显示这层半透明, 高动效时作为毛玻璃的底色
internal const val HomeOverImageCardAlpha = 0.82f
private val HomeSongPagerCardShape = RoundedCornerShape(24.dp)

internal fun buildHomeSongInfo(song: SongItem): String {
    return "${song.displayName()}-${song.displayArtist()}"
}
