package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import moe.ouom.neriplayer.ui.screen.playlist.lyrics.PlaylistRowLyric
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.ui.component.control.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.SongDownloadSubtitle
import moe.ouom.neriplayer.ui.component.song.PlayingRowInset
import moe.ouom.neriplayer.ui.component.song.SongTitle
import moe.ouom.neriplayer.ui.component.song.dimmedWhenDisabled
import moe.ouom.neriplayer.ui.component.song.disabledReason
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistSongArtwork
import moe.ouom.neriplayer.ui.screen.playlist.PlayingIndicator
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernListItemSurface
import moe.ouom.neriplayer.ui.screen.playlist.playlistReadableAccentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListSecondaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListTertiaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistPlayingAccentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistSongTitleColor
import moe.ouom.neriplayer.ui.screen.playlist.shouldResolveLocalPlaylistRowArtworkFallback
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.util.format.formatDuration

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun PlaylistModernSongRow(
    song: SongItem,
    index: Int,
    coverUrl: String?,
    offlineMode: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    current: Boolean,
    playing: Boolean,
    downloaded: Boolean,
    downloadPresenceVersion: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelection: () -> Unit,
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    compact: Boolean = false,
    sortHint: String? = null,
    caption: String? = null,
    lyric: LyricHit? = null,
    trailing: @Composable RowScope.() -> Unit
) {
    val context = LocalContext.current
    // 多选时底色只表示勾选状态，当前歌曲仍用歌名强调色区分
    val rowContainerColor = if (selectionMode && selected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
    } else Color.Transparent
    PlaylistModernListItemSurface(
        coverUrl, offlineMode, modifier,
        current = current && !selectionMode,
        highlightInset = if (compact) 0.dp else PlayingRowInset
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().background(rowContainerColor)
                .combinedClickable(
                    onClick = { context.performHapticFeedback(); onClick() },
                    onLongClick = onLongClick
                ).padding(horizontal = if (compact) 0.dp else 16.dp, vertical = if (compact) 10.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(if (compact && !selectionMode) 28.dp else 48.dp), contentAlignment = Alignment.Center) {
                    if (selectionMode) {
                        Checkbox(checked = selected, onCheckedChange = { onToggleSelection() })
                    } else {
                        Text(
                            (index + 1).toString(),
                            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleSmall,
                            color = playlistModernListTertiaryContentColor(),
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                }
                val resolveArtworkFallback = shouldResolveLocalPlaylistRowArtworkFallback()
                Box(contentAlignment = Alignment.Center) {
                    LocalPlaylistSongArtwork(
                        song = song,
                        offlineMode = offlineMode,
                        resolveLocalFallback = resolveArtworkFallback,
                        downloadPresenceVersion = downloadPresenceVersion,
                        allowEmbeddedCoverFallback = resolveArtworkFallback,
                        downloaded = downloaded
                    )
                    // 壁纸上歌名统一用正文色，多选时行尾又要留给手柄
                    if (selectionMode && current && LocalHasCustomBackground.current) {
                        val label = stringResource(CoreCommonR.string.player_now_playing)
                        PlayingIndicator(
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                .padding(7.dp)
                                .semantics { stateDescription = label },
                            color = Color.White,
                            animate = playing
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).dimmedWhenDisabled(song)) {
                    SongTitle(
                        song.displayName(), song.modInfo?.badges, MaterialTheme.typography.titleMedium,
                        color = playlistSongTitleColor(current)
                    )
                    if (compact) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            sortHint?.let { PlaylistSortHintBadge(it, current) }
                            SongDownloadSubtitle(
                                text = song.displayArtist(), downloaded = downloaded,
                                modifier = Modifier.weight(1f), color = playlistModernListSecondaryContentColor()
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(formatDuration(song.durationMs), style = MaterialTheme.typography.bodySmall,
                                color = playlistModernListSecondaryContentColor())
                        }
                    } else if (sortHint != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlaylistSortHintBadge(sortHint, current)
                            SongDownloadSubtitle(
                                text = song.displayArtist(), downloaded = downloaded,
                                modifier = Modifier.weight(1f),
                                color = playlistModernListSecondaryContentColor()
                            )
                        }
                    } else {
                        SongDownloadSubtitle(
                            text = song.disabledReason ?: caption ?: song.displayArtist(), downloaded = downloaded,
                            color = playlistModernListSecondaryContentColor()
                        )
                    }
                    PlaylistRowLyric(lyric)
                }
            }
            if (selectionMode) {
                trailing()
            } else {
                AnimatedVisibility(
                    visible = !isDragging,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(100))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (current) {
                            PlayingIndicator(color = playlistPlayingAccentColor(), animate = playing)
                        } else if (!compact) {
                            Text(
                                formatDuration(song.durationMs),
                                color = playlistModernListSecondaryContentColor(),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        trailing()
                    }
                }
            }
        }
    }
}

/** 按统计或时间排序时把排序依据直接标在歌曲旁，用户不用猜列表为什么是这个顺序 */
@Composable
private fun PlaylistSortHintBadge(text: String, current: Boolean) {
    val accent = if (current) playlistSongTitleColor(true) else playlistReadableAccentColor()
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = accent,
        maxLines = 1,
        modifier = Modifier
            .padding(end = 6.dp)
            .background(accent.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    )
}
