package moe.ouom.neriplayer.ui.screen.download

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
 * File: moe.ouom.neriplayer.ui.screen.download/DownloadManagerScreen
 * Updated: 2026/3/23
 */


import moe.ouom.neriplayer.ui.component.playlist.selection.aboveSelectionTray
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.ui.component.appicon.rememberAppIconPainter
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.util.format.formatDate
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import java.io.File

internal fun filterDownloadedSongs(
    downloadedSongs: List<DownloadedSong>,
    searchQuery: String
): List<DownloadedSong> {
    if (searchQuery.isBlank()) return downloadedSongs
    return downloadedSongs.filter { song -> song.matchesDownloadSearch(searchQuery) }
}

private fun DownloadedSong.matchesDownloadSearch(query: String): Boolean =
    displayName().contains(query, ignoreCase = true) ||
        displayArtist().contains(query, ignoreCase = true) ||
        name.contains(query, ignoreCase = true) ||
        artist.contains(query, ignoreCase = true) ||
        album.contains(query, ignoreCase = true)

@Composable
internal fun DownloadedSongsList(
    downloadedSongs: List<DownloadedSong>,
    legacyPreviewClips: Map<String, Long>,
    isRefreshing: Boolean,
    searchQuery: String,
    listState: LazyListState,
    selectionMode: Boolean,
    selectedSongKeys: Set<String>,
    deletionInProgress: Boolean,
    offlineMode: Boolean,
    onPlay: (DownloadedSong) -> Unit,
    onDeleteRequest: (DownloadedSong) -> Unit,
    onSelectionToggle: (String, Boolean) -> Unit,
    onLongClick: (DownloadedSong) -> Unit
) {
    val miniPlayerHeight = LocalMiniPlayerHeight.current

    // 过滤搜索结果
    val filteredSongs = remember(downloadedSongs, searchQuery) {
        filterDownloadedSongs(downloadedSongs, searchQuery)
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        if (filteredSongs.isEmpty()) {
            Box(Modifier.padding(bottom = miniPlayerHeight)) {
                DownloadedSongsEmptyState(searchActive = searchQuery.isNotBlank())
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .downloadPageContentWidth()
                    .fillMaxHeight()
                    .testTag(DOWNLOAD_MANAGER_LIST_TAG),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 16.dp,
                    bottom = 16.dp + miniPlayerHeight
                ).aboveSelectionTray(listState),
            ) {
                items(filteredSongs, key = { it.deletionIdentity() }) { song ->
                    DownloadedSongItem(
                        song = song,
                        isLegacyPreviewClip = legacyPreviewClips[song.filePath] == song.fileSize,
                        isSelected = selectedSongKeys.contains(song.deletionIdentity()),
                        selectionMode = selectionMode,
                        onPlay = { onPlay(song) },
                        onDelete = { onDeleteRequest(song) },
                        deletionInProgress = deletionInProgress,
                        onSelectionChanged = { selected ->
                            onSelectionToggle(song.deletionIdentity(), selected)
                        },
                        onLongClick = { onLongClick(song) },
                        offlineMode = offlineMode
                    )
                }
            }
        }

        if (isRefreshing) {
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .downloadPageContentWidth()
                    .padding(horizontal = 16.dp)
                    .clip(neriRoundedShape(999.dp))
                    .height(3.dp),
                trackColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.18f)
            )
        }
    }
}

@Composable
private fun DownloadedSongsEmptyState(searchActive: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(32.dp)
    ) {
        Icon(
            Icons.Outlined.MusicNote,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            stringResource(
                if (searchActive) CoreCommonR.string.download_no_match else CoreCommonR.string.download_no_songs
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            stringResource(
                if (searchActive) CoreCommonR.string.download_try_other_keywords else CoreCommonR.string.download_songs_hint
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DownloadedSongItem(
    song: DownloadedSong,
    isLegacyPreviewClip: Boolean,
    isSelected: Boolean,
    selectionMode: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
    onSelectionChanged: (Boolean) -> Unit,
    onLongClick: () -> Unit,
    deletionInProgress: Boolean,
    offlineMode: Boolean
) {
    val resolvedCover = remember(song.coverPath, song.customCoverUrl, song.coverUrl) {
        resolveDownloadedSongCoverReference(song)
    }

    val shape = neriRoundedShape(12.dp)
    val fallbackColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
    } else {
        Color.Transparent
    }
    val tintColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = fallbackColor,
        tintColor = tintColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = {
                        if (selectionMode) {
                            onSelectionChanged(!isSelected)
                        } else {
                            onPlay()
                        }
                    },
                    onLongClick = onLongClick
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 多选复选框
            if (selectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onSelectionChanged(it) },
                    modifier = Modifier.padding(end = 12.dp),
                    colors = CheckboxDefaults.colors(
                        checkedColor = MaterialTheme.colorScheme.primary,
                        uncheckedColor = MaterialTheme.colorScheme.outline
                    )
                )
            }

            DownloadedSongCover(resolvedCover = resolvedCover, offlineMode = offlineMode)

            Spacer(modifier = Modifier.width(16.dp))

            DownloadedSongInfo(
                song = song,
                isLegacyPreviewClip = isLegacyPreviewClip,
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(8.dp))


            // 操作按钮
            if (!selectionMode) {
                DownloadedSongActions(
                    deletionInProgress = deletionInProgress,
                    onPlay = onPlay,
                    onDelete = onDelete
                )
            }
        }
    }
}

@Composable
private fun DownloadedSongCover(resolvedCover: String?, offlineMode: Boolean) {
    val context = LocalContext.current
    // 封面或音乐图标
    if (!resolvedCover.isNullOrBlank()) {
        AsyncImage(
            model = remember(context, resolvedCover, offlineMode) {
                offlineCachedImageRequest(
                    context = context,
                    data = resolvedCover,
                    sizePx = 128,
                    allowHardware = false,
                    offlineMode = offlineMode
                )
            },
            contentDescription = null,
            modifier = Modifier
                .size(48.dp)
                .clip(neriRoundedShape(12.dp)),
            contentScale = ContentScale.Crop,
            error = rememberAppIconPainter(sizePx = 128)
        )
    } else {
        // 显示默认音乐图标
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(neriRoundedShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Outlined.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

@Composable
private fun DownloadedSongInfo(
    song: DownloadedSong,
    isLegacyPreviewClip: Boolean,
    modifier: Modifier = Modifier
) {
    // 歌曲信息
    Column(modifier = modifier) {
        Text(
            text = song.displayName(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = song.displayArtist(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${formatFileSize(song.fileSize)} • ${formatDate(song.downloadTime)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (isLegacyPreviewClip) {
            Text(
                text = stringResource(CoreCommonR.string.download_legacy_preview_clip),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun DownloadedSongActions(
    deletionInProgress: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit
) {
    Row {
        IconButton(onClick = onPlay) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = stringResource(CoreCommonR.string.download_play),
                tint = MaterialTheme.colorScheme.primary
            )
        }

        IconButton(onClick = onDelete, enabled = !deletionInProgress) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(CoreCommonR.string.download_delete),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

internal fun resolveDownloadedSongCoverReference(song: DownloadedSong): String? =
    song.customCoverUrl.usableCoverReference()
        ?: song.coverPath.usableCoverReference()?.let(::resolveDownloadedCoverPath)
        ?: song.coverUrl.usableCoverReference()

private fun String?.usableCoverReference(): String? =
    takeUnless { it.isNullOrBlank() || isMediaStoreCoverReference(it) }

private fun resolveDownloadedCoverPath(coverPath: String): String? {
    if (!coverPath.startsWith("/")) return coverPath
    return File(coverPath).takeIf(File::exists)?.toURI()?.toString()
}
