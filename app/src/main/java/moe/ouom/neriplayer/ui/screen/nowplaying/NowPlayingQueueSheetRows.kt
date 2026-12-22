package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ThumbDown as ThumbDownFilled
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.ThumbDown as ThumbDownOutlined
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import org.burnoutcrew.reorderable.detectReorder
import org.burnoutcrew.reorderable.ReorderableLazyListState

@Composable
internal fun NowPlayingQueueRow(
    modifier: Modifier,
    index: Int,
    song: SongItem,
    isCurrent: Boolean,
    isFavoriteSong: Boolean,
    isDislikedSong: Boolean,
    offlineMode: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onPlay: () -> Unit,
    onLongPress: () -> Unit,
    onToggleSelect: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToEnd: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onDislikeToggle: () -> Unit,
    onRemoveFromQueue: () -> Unit,
    dragHandle: @Composable (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val containerColor = queueRowContainerColor(
        selected,
        isCurrent,
        colors.secondaryContainer,
        colors.primaryContainer,
        colors.surfaceVariant
    )
    val onClick = queueRowClick(selectionMode, onToggleSelect, onPlay)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clip(neriRoundedShape(20.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            ),
        shape = neriRoundedShape(20.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QueueRowSelectionIndicator(visible = selectionMode, selected = selected)
            QueueRowNumber(index = index, isCurrent = isCurrent)
            QueueRowArtwork(song = song, offlineMode = offlineMode)
            Spacer(Modifier.width(12.dp))
            QueueRowSongText(song = song, modifier = Modifier.weight(1f))
            QueueRowCurrentMarker(visible = shouldShowQueueCurrentMarker(isCurrent, selectionMode))
            QueueRowTrailingActions(
                selectionMode = selectionMode,
                isFavoriteSong = isFavoriteSong,
                isDislikedSong = isDislikedSong,
                // 「不喜欢」依赖网易云曲库身份，B 站 / YouTube 音源下与封面工具栏保持一致地隐藏
                dislikeAvailable = isNeteaseExclusiveFeatureAvailable(song),
                onPlayNext = onPlayNext,
                onAddToEnd = onAddToEnd,
                onFavoriteToggle = onFavoriteToggle,
                onDislikeToggle = onDislikeToggle,
                onRemoveFromQueue = onRemoveFromQueue,
                dragHandle = dragHandle
            )
        }
    }
}

internal fun queueRowClick(
    selectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit
): () -> Unit = if (selectionMode) onToggleSelect else onPlay

internal fun shouldShowQueueCurrentMarker(isCurrent: Boolean, selectionMode: Boolean): Boolean =
    isCurrent && !selectionMode

internal fun queueRowContainerColor(
    selected: Boolean,
    isCurrent: Boolean,
    selectedColor: Color,
    currentColor: Color,
    normalColor: Color
): Color =
    when {
        selected -> selectedColor.copy(alpha = 0.64f)
        isCurrent -> currentColor.copy(alpha = 0.42f)
        else -> normalColor.copy(alpha = 0.36f)
    }

@Composable
private fun QueueRowSelectionIndicator(visible: Boolean, selected: Boolean) {
    if (!visible) return
    QueueRowCheckmark(selected)
}

@Composable
private fun QueueRowCheckmark(selected: Boolean) {
    if (selected) {
        Icon(
            imageVector = Icons.Filled.CheckBox,
            contentDescription = stringResource(CoreCommonR.string.common_selected),
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.padding(end = 10.dp)
        )
    } else {
        Icon(
            imageVector = Icons.Filled.CheckBoxOutlineBlank,
            contentDescription = stringResource(CoreCommonR.string.action_select),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 10.dp)
        )
    }
}

@Composable
private fun QueueRowNumber(index: Int, isCurrent: Boolean) {
    Box(modifier = Modifier.width(34.dp), contentAlignment = Alignment.CenterStart) {
        Text(
            text = (index + 1).toString(),
            style = MaterialTheme.typography.labelLarge,
            color = if (isCurrent) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1
        )
    }
}

@Composable
private fun QueueRowArtwork(song: SongItem, offlineMode: Boolean) {
    val context = LocalContext.current
    val coverUrl = queueArtworkUrl(rememberSongDisplayCoverUrl(song))
    if (coverUrl != null) {
        AsyncImage(
            model = offlineCachedImageRequest(
                context = context,
                data = coverUrl,
                sizePx = 128,
                allowHardware = false,
                crossfade = true,
                offlineMode = offlineMode
            ),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp).clip(neriRoundedShape(14.dp))
        )
    } else {
        Surface(
            modifier = Modifier.size(52.dp),
            shape = neriRoundedShape(14.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.64f)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

internal fun queueArtworkUrl(url: String?): String? = url?.takeIf { it.isNotBlank() }

@Composable
private fun QueueRowSongText(song: SongItem, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = song.displayName(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = song.displayArtist(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun QueueRowCurrentMarker(visible: Boolean) {
    if (visible) {
        Icon(
            imageVector = Icons.Outlined.PlayArrow,
            contentDescription = stringResource(CoreCommonR.string.player_now_playing),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun QueueRowTrailingActions(
    selectionMode: Boolean,
    isFavoriteSong: Boolean,
    isDislikedSong: Boolean,
    dislikeAvailable: Boolean,
    onPlayNext: () -> Unit,
    onAddToEnd: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onDislikeToggle: () -> Unit,
    onRemoveFromQueue: () -> Unit,
    dragHandle: @Composable (() -> Unit)?
) {
    if (selectionMode) {
        QueueRowDragHandle(dragHandle)
    } else {
        QueueRowMoreMenu(
            isFavoriteSong = isFavoriteSong,
            isDislikedSong = isDislikedSong,
            dislikeAvailable = dislikeAvailable,
            onPlayNext = onPlayNext,
            onAddToEnd = onAddToEnd,
            onFavoriteToggle = onFavoriteToggle,
            onDislikeToggle = onDislikeToggle,
            onRemoveFromQueue = onRemoveFromQueue
        )
    }
}

@Composable
private fun QueueRowDragHandle(dragHandle: @Composable (() -> Unit)?) {
    dragHandle?.invoke()
}

@Composable
internal fun QueueRowReorderHandle(reorderState: ReorderableLazyListState) {
    Box(
        modifier = Modifier
            .padding(start = 8.dp)
            .size(44.dp)
            .clip(neriRoundedShape(14.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.48f))
            .detectReorder(reorderState)
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.DragHandle,
            contentDescription = stringResource(CoreCommonR.string.common_drag_handle),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun QueueRowMoreMenu(
    isFavoriteSong: Boolean,
    isDislikedSong: Boolean,
    dislikeAvailable: Boolean,
    onPlayNext: () -> Unit,
    onAddToEnd: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onDislikeToggle: () -> Unit,
    onRemoveFromQueue: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(CoreCommonR.string.common_more_actions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            QueueRowMenuAction(
                label = stringResource(CoreCommonR.string.local_playlist_play_next),
                icon = Icons.Outlined.SkipNext,
                onClick = { onPlayNext(); expanded = false }
            )
            QueueRowMenuAction(
                label = stringResource(CoreCommonR.string.playlist_add_to_end),
                icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                onClick = { onAddToEnd(); expanded = false }
            )
            QueueRowFavoriteAction(isFavoriteSong) { onFavoriteToggle(); expanded = false }
            if (dislikeAvailable) {
                QueueRowDislikeAction(isDislikedSong) { onDislikeToggle(); expanded = false }
            }
            QueueRowMenuAction(
                label = stringResource(CoreCommonR.string.nowplaying_queue_remove),
                icon = Icons.Outlined.DeleteOutline,
                onClick = { onRemoveFromQueue(); expanded = false }
            )
        }
    }
}

@Composable
private fun QueueRowFavoriteAction(isFavoriteSong: Boolean, onClick: () -> Unit) {
    QueueRowMenuAction(
        label = stringResource(queueFavoriteLabel(isFavoriteSong)),
        icon = queueFavoriteIcon(isFavoriteSong),
        onClick = onClick
    )
}

@Composable
private fun QueueRowDislikeAction(isDislikedSong: Boolean, onClick: () -> Unit) {
    QueueRowMenuAction(
        label = stringResource(
            if (isDislikedSong) {
                CoreCommonR.string.heartbeat_dislike_marked
            } else {
                CoreCommonR.string.heartbeat_dislike_action
            }
        ),
        icon = queueDislikeIcon(isDislikedSong),
        onClick = onClick
    )
}

private fun queueFavoriteLabel(isFavoriteSong: Boolean): Int =
    if (isFavoriteSong) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add

private fun queueFavoriteIcon(isFavoriteSong: Boolean): ImageVector =
    if (isFavoriteSong) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder

private fun queueDislikeIcon(isDislikedSong: Boolean): ImageVector =
    if (isDislikedSong) Icons.Filled.ThumbDownFilled else Icons.Outlined.ThumbDownOutlined

@Composable
private fun QueueRowMenuAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        onClick = onClick
    )
}
