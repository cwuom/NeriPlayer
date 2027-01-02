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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.SongDownloadSubtitle
import moe.ouom.neriplayer.ui.component.song.PlayingRowInset
import moe.ouom.neriplayer.ui.component.song.SongTitleWithFavoriteHeart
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
    /** 第二行最前面的小标签：排序的依据，或者上次听到哪 */
    hint: String? = null,
    caption: SongCaption? = null,
    lyric: LyricHit? = null,
    /** 已经收藏的歌在歌名旁标红心 */
    isFavorite: Boolean = false,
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
                    SongTitleWithFavoriteHeart(
                        song, isFavorite, MaterialTheme.typography.titleMedium,
                        color = playlistSongTitleColor(current), badges = song.modInfo?.badges
                    )
                    if (compact) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            hint?.let { PlaylistHintBadge(it, current) }
                            SongDownloadSubtitle(
                                text = song.displayArtist(), downloaded = downloaded,
                                modifier = Modifier.weight(1f), color = playlistModernListSecondaryContentColor()
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(formatDuration(song.durationMs), style = MaterialTheme.typography.bodySmall,
                                color = playlistModernListSecondaryContentColor())
                        }
                    } else if (hint != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlaylistHintBadge(hint, current)
                            SongSecondLine(song, caption, downloaded, Modifier.weight(1f), afterHint = true)
                        }
                    } else {
                        SongSecondLine(song, caption, downloaded)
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
                                // 第二行写满时，不和时长挨在一起
                                modifier = Modifier.padding(start = 8.dp),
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

/** 代替歌手写在第二行的内容。[extra] 是次要的一段，放不下就不显示 */
internal data class SongCaption(val text: String, val extra: String? = null)

/** 放不了的歌只写原因。[afterHint] 时前面的小标签占了位置，[caption] 的每一段都是放得下才写 */
@Composable
private fun SongSecondLine(
    song: SongItem, caption: SongCaption?, downloaded: Boolean, modifier: Modifier = Modifier, afterHint: Boolean = false
) {
    val shown = song.disabledReason?.let { SongCaption(it) } ?: caption ?: SongCaption(song.displayArtist())
    val wholeOnly = afterHint && shown === caption
    SongDownloadSubtitle(
        text = if (wholeOnly) "" else shown.text,
        downloaded = downloaded,
        modifier = modifier,
        color = playlistModernListSecondaryContentColor(),
        extra = listOfNotNull(shown.text.takeIf { wholeOnly }, shown.extra)
    )
}

/** 第二行：[hint] 是排在 [line] 前面的小标签 */
@Composable
internal fun HintedSongLine(hint: String?, current: Boolean, line: @Composable () -> Unit) {
    if (hint == null) return line()
    Row(verticalAlignment = Alignment.CenterVertically) {
        PlaylistHintBadge(hint, current)
        line()
    }
}

private val HintTime = Regex("""\d+(:\d{2})+""")

/**
 * 按统计或时间排序时把排序依据直接标在歌曲旁，用户不用猜列表为什么是这个顺序。没听完的播客标的是听到哪，窄屏上写不下时只写时间
 */
@Composable
internal fun PlaylistHintBadge(text: String, current: Boolean = false) {
    val accent = if (current) playlistSongTitleColor(true) else playlistReadableAccentColor()
    val time = remember(text) { HintTime.find(text)?.value }
    Layout(
        content = {
            HintText(text, accent)
            // 读屏一直念上面完整的那句
            if (time != null) HintText(time, accent, Modifier.clearAndSetSemantics {})
        }
    ) { hints, constraints ->
        val whole = hints.first()
        val hint = if (whole.maxIntrinsicWidth(constraints.maxHeight) <= constraints.maxWidth) whole else hints.last()
        val shown = hint.measure(constraints.copy(minWidth = 0))
        layout(shown.width, shown.height) { shown.placeRelative(0, 0) }
    }
}

@Composable
private fun HintText(text: String, accent: Color, modifier: Modifier = Modifier) = Text(
    text = text,
    style = MaterialTheme.typography.labelSmall,
    color = accent,
    maxLines = 1,
    softWrap = false,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier
        .padding(end = 6.dp)
        .background(accent.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
        .padding(horizontal = 6.dp, vertical = 1.dp)
)
