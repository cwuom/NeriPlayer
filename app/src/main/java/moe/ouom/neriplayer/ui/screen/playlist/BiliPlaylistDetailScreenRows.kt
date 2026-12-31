package moe.ouom.neriplayer.ui.screen.playlist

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
 * File: moe.ouom.neriplayer.ui.screen.playlist/BiliPlaylistDetailScreen
 * Created: 2025/8/15
 */

import moe.ouom.neriplayer.ui.screen.playlist.lyrics.PlaylistRowLyric
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import android.content.res.Resources
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.bilibili.api.image.buildBiliThumbnailUrl
import moe.ouom.neriplayer.platform.bilibili.skip.resolver.resolveBiliVideoSkipTargetOptions
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.BiliVideoSkipIntervalsSheet
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.screen.playlist.detail.HintedSongLine
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.hiddenWhenCramped
import moe.ouom.neriplayer.util.format.formatDurationSec
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.ui.util.copyMessageRes
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VideoRow(
    index: Int,
    video: BiliVideoItem,
    songItem: SongItem,
    isFavorite: Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    isCurrentSong: Boolean,
    animatePlayingIndicator: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    snackbarHostState: SnackbarHostState,
    offlineMode: Boolean,
    hint: String? = null,
    lyric: LyricHit? = null
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberStorageSafeScope()
    val title = songItem.displayName()
    val artist = songItem.displayArtist()
    val coverUrl = songItem.customCoverUrl ?: video.coverUrl
    val thumbnailUrl = remember(coverUrl) {
        buildBiliThumbnailUrl(
            imageUrl = coverUrl,
            width = 192,
            height = 108
        )
    }
    val coverRequest = remember(context, thumbnailUrl, offlineMode) {
        offlineCachedImageRequest(
            context = context,
            data = thumbnailUrl,
            sizePx = 192,
            crossfade = false,
            offlineMode = offlineMode
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = hapticRowAction(context, if (selectionMode) onToggleSelect else onClick),
                onLongClick = onLongPress
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VideoRowLeading(
            index = index,
            selectionMode = selectionMode,
            selected = selected,
            onToggleSelect = onToggleSelect
        )

        AsyncImage(
            model = coverRequest,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(width = 100.dp, height = 60.dp)
                .clip(neriRoundedShape(8.dp))
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                color = playlistSongTitleColor(isCurrentSong)
            )
            Spacer(Modifier.height(4.dp))
            HintedSongLine(hint, isCurrentSong) {
                Text(
                    modifier = Modifier.hiddenWhenCramped(),
                    text = artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = playlistModernListSecondaryContentColor()
                )
            }
            PlaylistRowLyric(lyric)
        }
        Spacer(Modifier.width(8.dp))
        VideoRowTrailing(
            isCurrentSong = isCurrentSong,
            animatePlayingIndicator = animatePlayingIndicator,
            durationSec = video.durationSec
        )
        
        // 更多操作菜单
        if (!selectionMode) {
            VideoRowMoreMenu(
                video = video,
                songItem = songItem,
                isFavorite = isFavorite,
                onFavoriteToggle = onFavoriteToggle,
                onPlayNext = onPlayNext,
                onAddToQueueEnd = onAddToQueueEnd,
                onCopySongInfo = copyVideoInfoAction(
                    scope = scope,
                    clipboard = clipboard,
                    snackbarHostState = snackbarHostState,
                    resources = composeResources,
                    songInfo = "$title-$artist"
                )
            )
        }
    }
}

private fun copyVideoInfoAction(
    scope: CoroutineScope,
    clipboard: Clipboard,
    snackbarHostState: SnackbarHostState,
    resources: Resources,
    songInfo: String
): () -> Unit = {
    scope.launch {
        val messageRes = clipboard.copyPlainTextSafely("text", songInfo).copyMessageRes()
        snackbarHostState.showNeriSnackbar(resources.getString(messageRes))
    }
}

@Composable
private fun VideoRowLeading(
    index: Int,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit
) {
    Box(
        modifier = Modifier.width(40.dp),
        contentAlignment = Alignment.Center
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() }
            )
        } else {
            Text(
                text = index.toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = playlistModernListTertiaryContentColor(),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun VideoRowTrailing(
    isCurrentSong: Boolean,
    animatePlayingIndicator: Boolean,
    durationSec: Int
) {
    if (isCurrentSong) {
        PlayingIndicator(
            color = playlistPlayingAccentColor(),
            animate = animatePlayingIndicator
        )
    } else {
        Text(
            text = formatDurationSec(durationSec),
            style = MaterialTheme.typography.bodySmall,
            color = playlistModernListSecondaryContentColor()
        )
    }
}

@Composable
private fun VideoRowMoreMenu(
    video: BiliVideoItem,
    songItem: SongItem,
    isFavorite: Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    onCopySongInfo: () -> Unit
) {
    var showMoreMenu by remember { mutableStateOf(false) }
    var showVideoSkipSheet by remember(video.bvid) { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { showMoreMenu = true }
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = stringResource(CoreCommonR.string.common_more_actions),
                tint = playlistModernListSecondaryContentColor()
            )
        }
        
        DropdownMenu(
            expanded = showMoreMenu,
            onDismissRequest = { showMoreMenu = false }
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
                    onPlayNext()
                    showMoreMenu = false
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
                    onAddToQueueEnd()
                    showMoreMenu = false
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
                    onFavoriteToggle(songItem, isFavorite)
                    showMoreMenu = false
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.bili_video_skip_manage)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.SkipNext,
                        contentDescription = null
                    )
                },
                onClick = {
                    showMoreMenu = false
                    showVideoSkipSheet = true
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
                    onCopySongInfo()
                    showMoreMenu = false
                }
            )
            ModMenuItems(songItem) { showMoreMenu = false }
        }
    }
    if (showVideoSkipSheet) {
        BiliVideoSkipIntervalsSheet(
            title = stringResource(CoreCommonR.string.bili_video_skip_title),
            targetResolverKey = video.bvid,
            loadTargetOptions = {
                resolveBiliVideoSkipTargetOptions(
                    bvid = video.bvid,
                    client = AppContainer.biliClient
                )
            },
            onDismiss = { showVideoSkipSheet = false }
        )
    }
}
