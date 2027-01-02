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
 * File: moe.ouom.neriplayer.ui.screen.playlist/NeteaseCollectionDetailScreen
 * Created: 2025/8/10
 */

import moe.ouom.neriplayer.ui.screen.playlist.lyrics.PlaylistRowLyric
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.ui.animation.PlayingBarSpec
import moe.ouom.neriplayer.ui.animation.rememberPlayingBarsState
import android.content.ClipData
import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FavoriteBorder
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.component.song.SongTitleWithFavoriteHeart
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.hiddenWhenCramped
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.screen.playlist.detail.HintedSongLine
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongRow(
    downloadPresenceVersion: Int,
    index: Int,
    song: SongItem,
    isCurrentSong: Boolean,
    animatePlayingIndicator: Boolean,
    isFavorite: () -> Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    showCover: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    snackbarHostState: SnackbarHostState,
    offlineMode: Boolean,
    modifier: Modifier = Modifier,
    liked: Boolean = false,
    hint: String? = null,
    lyric: LyricHit? = null
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberStorageSafeScope()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = hapticRowAction(context, if (selectionMode) onToggleSelect else onClick),
                onLongClick = onLongPress
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SongRowLeading(
            index = index,
            selectionMode = selectionMode,
            selected = selected,
            onToggleSelect = onToggleSelect
        )
        if (showCover) {
            PlaylistSongRowThumbnail(rememberOnlineSongRowCoverUrl(song, downloadPresenceVersion), song.displayName(), offlineMode)
        }

        Column(Modifier.weight(1f)) {
            SongTitleWithFavoriteHeart(
                song = song,
                liked = liked,
                style = MaterialTheme.typography.titleMedium,
                color = playlistSongTitleColor(isCurrentSong)
            )
            HintedSongLine(hint, isCurrentSong) {
                Text(
                    modifier = Modifier.hiddenWhenCramped(),
                    text = neteaseSongSubtitle(song.displayArtist(), song.album),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = playlistModernListSecondaryContentColor()
                )
            }
            PlaylistRowLyric(lyric)
        }

        SongRowTrailing(
            isCurrentSong = isCurrentSong,
            animatePlayingIndicator = animatePlayingIndicator,
            durationMs = song.durationMs
        )

        // 更多操作菜单
        if (!selectionMode) {
            SongRowMoreMenu(
                song = song,
                isFavorite = isFavorite,
                onFavoriteToggle = onFavoriteToggle,
                onPlayNext = onPlayNext,
                onAddToQueueEnd = onAddToQueueEnd,
                onCopySongInfo = copySongInfoAction(
                    scope = scope,
                    clipboard = clipboard,
                    snackbarHostState = snackbarHostState,
                    resources = composeResources,
                    songInfo = "${song.displayName()}-${song.displayArtist()}"
                )
            )
        }
    }
}

internal fun neteaseSongSubtitle(displayArtist: String, album: String): String = listOfNotNull(
    displayArtist.takeIf { it.isNotBlank() },
    album.takeIf { it.isNotBlank() }?.replace("Netease", "") ?: ""
).joinToString(" · ")

@Composable
private fun SongRowLeading(
    index: Int,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit
) {
    Box(
        modifier = Modifier.width(48.dp),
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
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = playlistModernListTertiaryContentColor(),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun SongRowTrailing(
    isCurrentSong: Boolean,
    animatePlayingIndicator: Boolean,
    durationMs: Long
) {
    if (isCurrentSong) {
        PlayingIndicator(
            color = playlistPlayingAccentColor(),
            animate = animatePlayingIndicator
        )
    } else {
        Text(
            text = formatDuration(durationMs),
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = playlistModernListSecondaryContentColor()
        )
    }
}

@Composable
private fun SongRowMoreMenu(
    song: SongItem,
    isFavorite: () -> Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    onCopySongInfo: () -> Unit
) {
    // Null until first opened. Keep the menu composed on dismissal for its exit animation.
    var showMoreMenu by remember { mutableStateOf<Boolean?>(null) }
    Box {
        IconButton(
            onClick = { showMoreMenu = true }
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = stringResource(CoreCommonR.string.cd_more_actions),
                tint = playlistModernListSecondaryContentColor()
            )
        }

        val expanded = showMoreMenu ?: return@Box
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { showMoreMenu = false }
        ) {
            val favorite = isFavorite()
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
                            if (favorite) {
                                CoreCommonR.string.favorite_remove
                            } else {
                                CoreCommonR.string.favorite_add
                            }
                        )
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (favorite) {
                            Icons.Filled.Favorite
                        } else {
                            Icons.Outlined.FavoriteBorder
                        },
                        contentDescription = null
                    )
                },
                onClick = {
                    onFavoriteToggle(song, favorite)
                    showMoreMenu = false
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
            ModMenuItems(song) { showMoreMenu = false }
        }
    }
}

internal fun hapticRowAction(context: Context, action: () -> Unit): () -> Unit = {
    context.performHapticFeedback()
    action()
}

internal fun copySongInfoAction(
    scope: CoroutineScope,
    clipboard: Clipboard,
    snackbarHostState: SnackbarHostState,
    resources: Resources,
    songInfo: String
): () -> Unit = {
    scope.launch {
        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("text", songInfo)))
        snackbarHostState.showNeriSnackbar(resources.getString(CoreCommonR.string.toast_copied))
    }
}

private val PlayingIndicatorBarSpecs = listOf(
    PlayingBarSpec(from = 0.3f, to = 1f, durationMillis = 300),
    PlayingBarSpec(from = 0.5f, to = 1f, durationMillis = 350),
    PlayingBarSpec(from = 0.4f, to = 1f, durationMillis = 400)
)
private const val PlayingIndicatorFlatHeight = 0.35f
private val PlayingIndicatorBarWidth = 3.dp
private val PlayingIndicatorBarGap = 1.dp
private val PlayingIndicatorBarMaxHeight = 12.dp

@Composable
fun PlayingIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    animate: Boolean = true
) {
    val bars = rememberPlayingBarsState(PlayingIndicatorBarSpecs, PlayingIndicatorFlatHeight, animate)
    // 在绘制阶段读取高度并按布局同样的整像素取整, 每帧只重绘不重组
    Spacer(
        modifier
            .height(PlayingIndicatorBarMaxHeight)
            .width(PlayingIndicatorBarWidth * 3 + PlayingIndicatorBarGap * 2)
            // 独立图层: 每帧只重录这三根条, 不连带整行列表文字一起重录
            .graphicsLayer()
            .drawBehind {
                val barWidthPx = PlayingIndicatorBarWidth.roundToPx().toFloat()
                val stepPx = barWidthPx + PlayingIndicatorBarGap.roundToPx()
                for (index in 0 until bars.size) {
                    val barHeightPx = (PlayingIndicatorBarMaxHeight * bars[index]).roundToPx().toFloat()
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(index * stepPx, size.height - barHeightPx),
                        size = Size(barWidthPx, barHeightPx),
                        cornerRadius = CornerRadius(minOf(barWidthPx, barHeightPx) / 2f)
                    )
                }
            }
    )
}
