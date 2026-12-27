package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.player.BigGlyphButton
import moe.ouom.neriplayer.ui.bigscreen.player.BigQueuePanel
import moe.ouom.neriplayer.ui.bigscreen.player.GlyphShare
import moe.ouom.neriplayer.ui.bigscreen.player.bigRepeatLabel
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.common.MorphIcon
import moe.ouom.neriplayer.ui.screen.nowplaying.neteaseFavoriteFailureText
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingFavorite

private val PlaySize = 62.dp
private val SkipSize = 54.dp
private val SmallSize = 46.dp
private const val PlayContainerAlpha = 0.16f
private const val GlyphShare = 0.56f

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

    /** 播放页里有没有哪一项拿着焦点 */
    var inside = false
}

@Composable
internal fun TvTransportButtons(playing: Boolean, focus: TvPlayerFocus, modifier: Modifier = Modifier, scale: Float = 1f) {
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        BigGlyphButton(
            Icons.Rounded.Shuffle, stringResource(CoreCommonR.string.player_shuffle), { PlayerManager.setShuffle(!shuffle) }, SmallSize * scale, on = shuffle
        )
        BigGlyphButton(Icons.Rounded.SkipPrevious, stringResource(CoreCommonR.string.player_previous), { PlayerManager.previous() }, SkipSize * scale)
        BigSurface(
            onClick = { PlayerManager.togglePlayPause() },
            shape = CircleShape,
            colors = BigSurfaceDefaults.filled().let { it.copy(container = it.content.copy(alpha = PlayContainerAlpha)) },
            focusedScale = 1.08f,
            modifier = Modifier.size(PlaySize * scale).focusRequester(focus.play)
        ) {
            MorphIcon(
                icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                size = PlaySize * (GlyphShare * scale),
                contentDescription = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play)
            )
        }
        BigGlyphButton(Icons.Rounded.SkipNext, stringResource(CoreCommonR.string.player_next), { PlayerManager.next() }, SkipSize * scale)
        BigGlyphButton(
            icon = if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            label = stringResource(bigRepeatLabel(repeat)),
            onClick = { PlayerManager.cycleRepeatMode() },
            size = SmallSize * scale,
            on = repeat != Player.REPEAT_MODE_OFF,
            modifier = Modifier.focusRequester(focus.last).focusProperties { right = focus.side }
        )
    }
}

/** 喜欢、队列、更多 */
@Composable
internal fun TvSideButtons(song: SongItem?, panels: BigPanelState, showMenu: () -> Unit, focus: TvPlayerFocus, modifier: Modifier = Modifier) {
    val screen = LocalBigScreen.current
    val playlists by PlayerManager.playlistsFlow.collectAsStateWithLifecycle()
    val ready by PlayerManager.localPlaylistsReadyFlow.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val favorite = rememberNowPlayingFavorite(song, playlists, ready, remoteActionsEnabled = !screen.offlineMode) { reason ->
        screen.tell(resources.neteaseFavoriteFailureText(reason))
    }
    val queueTitle = stringResource(CoreCommonR.string.playlist_queue)
    Row(
        modifier.focusRequester(focus.side).focusProperties { left = focus.last }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        BigGlyphButton(
            icon = if (favorite.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(if (favorite.liked) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add),
            onClick = { favorite.onRemoteClick?.invoke() ?: PlayerManager.toggleCurrentFavorite() },
            size = SmallSize,
            enabled = favorite.enabled && song != null
        )
        BigGlyphButton(Icons.AutoMirrored.Rounded.QueueMusic, queueTitle, size = SmallSize, onClick = {
            panels.show(queueTitle) { BigQueuePanel(onPlay = { index -> PlayerManager.playFromQueue(index) }) }
        })
        BigGlyphButton(Icons.Rounded.MoreHoriz, stringResource(CoreCommonR.string.nowplaying_more_options), size = SmallSize, onClick = showMenu)
    }
}
