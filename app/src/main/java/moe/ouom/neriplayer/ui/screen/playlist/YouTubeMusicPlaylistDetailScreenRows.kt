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
 * File: moe.ouom.neriplayer.ui.screen.playlist/YouTubeMusicPlaylistDetailScreen
 * Updated: 2026/3/23
 */

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import moe.ouom.neriplayer.ui.screen.playlist.lyrics.PlaylistRowLyric
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.screen.playlist.detail.HintedSongLine
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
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
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.format.formatDuration
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import moe.ouom.neriplayer.ui.component.download.hiddenWhenCramped

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun YouTubeMusicSongRow(
    downloadPresenceVersion: Int,
    index: Int,
    song: SongItem,
    isCurrentSong: Boolean,
    animatePlayingIndicator: Boolean,
    isFavorite: Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    snackbarHostState: SnackbarHostState,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    onDownload: () -> Unit,
    offlineMode: Boolean,
    hint: String? = null,
    lyric: LyricHit? = null
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberStorageSafeScope()
    var showMenu by remember { mutableStateOf(false) }
    val displayName = song.displayName()
    val displayArtist = song.displayArtist()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = hapticRowAction(context, onClick),
                onLongClick = hapticRowAction(context, onLongPress)
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        YouTubeMusicSongRowLeading(
            index = index,
            selectionMode = selectionMode,
            selected = selected,
            onToggleSelect = onToggleSelect
        )
        PlaylistSongRowThumbnail(
            coverUrl = rememberOnlineSongRowCoverUrl(song, downloadPresenceVersion),
            contentDescription = displayName,
            offlineMode = offlineMode
        )

        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = playlistSongTitleColor(isCurrentSong)
            )
            HintedSongLine(hint, isCurrentSong) {
                Text(
                    modifier = Modifier.hiddenWhenCramped(),
                    text = youTubeMusicSongSubtitle(displayArtist, song.album),
                    style = MaterialTheme.typography.bodySmall,
                    color = playlistModernListSecondaryContentColor(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            PlaylistRowLyric(lyric)
        }

        YouTubeMusicSongRowTrailing(
            isCurrentSong = isCurrentSong,
            animatePlayingIndicator = animatePlayingIndicator,
            durationMs = song.durationMs
        )

        if (!selectionMode) {
            YouTubeMusicSongRowMenu(
                expanded = showMenu,
                onExpandedChange = { showMenu = it },
                song = song,
                isFavorite = isFavorite,
                onFavoriteToggle = onFavoriteToggle,
                onPlayNext = onPlayNext,
                onAddToQueueEnd = onAddToQueueEnd,
                onDownload = onDownload,
                onCopySongInfo = copySongInfoAction(
                    scope = scope,
                    clipboard = clipboard,
                    snackbarHostState = snackbarHostState,
                    resources = composeResources,
                    songInfo = "${displayName}-${displayArtist}"
                )
            )
        }
    }
}

internal fun youTubeMusicSongSubtitle(displayArtist: String, album: String): String =
    listOfNotNull(
        displayArtist.takeIf { it.isNotBlank() },
        album.takeIf { it.isNotBlank() }
    ).joinToString(" · ")

@Composable
private fun YouTubeMusicSongRowLeading(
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
            moe.ouom.neriplayer.ui.component.control.Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() }
            )
        } else {
            Text(
                text = index.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = playlistModernListTertiaryContentColor(),
                maxLines = 1
            )
        }
    }
}


@Composable
private fun YouTubeMusicSongRowTrailing(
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
            style = MaterialTheme.typography.bodySmall,
            color = playlistModernListSecondaryContentColor()
        )
    }
}

@Composable
private fun YouTubeMusicSongRowMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    song: SongItem,
    isFavorite: Boolean,
    onFavoriteToggle: (SongItem, Boolean) -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    onDownload: () -> Unit,
    onCopySongInfo: () -> Unit
) {
    Box {
        IconButton(onClick = { onExpandedChange(true) }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(CoreCommonR.string.common_more_actions),
                tint = playlistModernListSecondaryContentColor()
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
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
                    onExpandedChange(false)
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
                    onExpandedChange(false)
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
                    onExpandedChange(false)
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.download_to_local)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null
                    )
                },
                onClick = {
                    onDownload()
                    onExpandedChange(false)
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
                    onExpandedChange(false)
                }
            )
            ModMenuItems(song) { onExpandedChange(false) }
        }
    }
}
