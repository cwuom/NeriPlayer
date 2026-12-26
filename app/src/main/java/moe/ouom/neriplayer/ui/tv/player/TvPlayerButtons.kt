package moe.ouom.neriplayer.ui.tv.player

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingFavorite
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.tv.component.TvMorphIcon
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.component.TvSurface
import moe.ouom.neriplayer.ui.tv.component.TvSurfaceDefaults
import moe.ouom.neriplayer.ui.tv.shell.LocalTv

private val PlaySize = 62.dp
private val SkipSize = 54.dp
private val SmallSize = 46.dp
private const val PlayContainerAlpha = 0.16f
private const val RestAlpha = 0.55f
private const val GlyphShare = 0.56f
private val DotRadius = 2.dp
private val DotInset = 4.dp

/**
 * 播放页上的焦点怎么走
 *
 * 左边的播放键和右下角的几个按钮离得远，中间是歌词，要说清楚从哪里走到哪里
 */
@Stable
internal class TvPlayerFocus {
    val play = FocusRequester()
    val last = FocusRequester()
    val side = FocusRequester()
}

/**
 * 播放页的图标按钮：平时没有底色，拿到焦点才变成实心的圆
 *
 * [on] 为空时只是一个动作；开关类的关着时暗一点，开着时全亮，下面多一个小点
 */
@Composable
internal fun TvGlyphButton(
    icon: ImageVector, label: String, onClick: () -> Unit, size: Dp, modifier: Modifier = Modifier, on: Boolean? = null, enabled: Boolean = true
) {
    val lit = animateFloatAsState(if (on == false) 0f else 1f, NeriMotion.smooth(), label = "tv_glyph_lit")
    val dot = animateFloatAsState(if (on == true) 1f else 0f, NeriMotion.bouncy(), label = "tv_glyph_dot")
    TvSurface(
        onClick = onClick,
        shape = CircleShape,
        enabled = enabled,
        colors = TvSurfaceDefaults.quiet(),
        focusedScale = 1.1f,
        modifier = modifier.size(size).semantics {
            contentDescription = label
            if (on != null) selected = on
        }
    ) { focused ->
        val color = LocalContentColor.current
        val tint = if (focused) color else color.copy(alpha = RestAlpha + (1f - RestAlpha) * lit.value.coerceIn(0f, 1f))
        TvMorphIcon(icon, size * GlyphShare, tint = tint)
        TvStateDot(tint, { dot.value }, Modifier.matchParentSize())
    }
}

@Composable
private fun TvStateDot(color: Color, shown: () -> Float, modifier: Modifier) = Box(
    modifier.drawBehind {
        val radius = DotRadius.toPx() * shown()
        if (radius > 0f) drawCircle(color, radius, Offset(size.width / 2, size.height - DotInset.toPx() - DotRadius.toPx()))
    }
)

@Composable
internal fun TvTransportButtons(playing: Boolean, focus: TvPlayerFocus, modifier: Modifier = Modifier, scale: Float = 1f) {
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TvGlyphButton(
            Icons.Rounded.Shuffle, stringResource(CoreCommonR.string.player_shuffle), { PlayerManager.setShuffle(!shuffle) }, SmallSize * scale, on = shuffle
        )
        TvGlyphButton(Icons.Rounded.SkipPrevious, stringResource(CoreCommonR.string.player_previous), { PlayerManager.previous() }, SkipSize * scale)
        TvSurface(
            onClick = { PlayerManager.togglePlayPause() },
            shape = CircleShape,
            colors = TvSurfaceDefaults.filled().let { it.copy(container = it.content.copy(alpha = PlayContainerAlpha)) },
            focusedScale = 1.08f,
            modifier = Modifier.size(PlaySize * scale).focusRequester(focus.play)
        ) {
            TvMorphIcon(
                icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                size = PlaySize * (GlyphShare * scale),
                contentDescription = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play)
            )
        }
        TvGlyphButton(Icons.Rounded.SkipNext, stringResource(CoreCommonR.string.player_next), { PlayerManager.next() }, SkipSize * scale)
        TvGlyphButton(
            icon = if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            label = stringResource(tvRepeatLabel(repeat)),
            onClick = { PlayerManager.cycleRepeatMode() },
            size = SmallSize * scale,
            on = repeat != Player.REPEAT_MODE_OFF,
            modifier = Modifier.focusRequester(focus.last).focusProperties { right = focus.side }
        )
    }
}

@StringRes
internal fun tvRepeatLabel(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_ONE -> CoreCommonR.string.playlist_mode_repeat_one
    Player.REPEAT_MODE_ALL -> CoreCommonR.string.playlist_mode_repeat_all
    else -> CoreCommonR.string.playlist_mode_repeat_off
}

/** 喜欢、队列、更多 */
@Composable
internal fun TvSideButtons(song: SongItem?, panels: TvPanelState, showMenu: () -> Unit, focus: TvPlayerFocus, modifier: Modifier = Modifier) {
    val tv = LocalTv.current
    val playlists by PlayerManager.playlistsFlow.collectAsStateWithLifecycle()
    val ready by PlayerManager.localPlaylistsReadyFlow.collectAsStateWithLifecycle()
    val failed = stringResource(AppR.string.tv_favorite_failed)
    val favorite = rememberNowPlayingFavorite(song, playlists, ready, remoteActionsEnabled = !tv.offlineMode) { tv.tell(failed) }
    val queueTitle = stringResource(CoreCommonR.string.playlist_queue)
    Row(
        modifier.focusRequester(focus.side).focusProperties { left = focus.last }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        TvGlyphButton(
            icon = if (favorite.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(if (favorite.liked) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add),
            onClick = { favorite.onRemoteClick?.invoke() ?: PlayerManager.toggleCurrentFavorite() },
            size = SmallSize,
            enabled = favorite.enabled && song != null
        )
        TvGlyphButton(Icons.AutoMirrored.Rounded.QueueMusic, queueTitle, size = SmallSize, onClick = {
            panels.show(queueTitle) { TvQueuePanel(onPlay = { index -> PlayerManager.playFromQueue(index) }) }
        })
        TvGlyphButton(Icons.Rounded.MoreHoriz, stringResource(CoreCommonR.string.nowplaying_more_options), size = SmallSize, onClick = showMenu)
    }
}
