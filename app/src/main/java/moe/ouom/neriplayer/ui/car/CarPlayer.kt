package moe.ouom.neriplayer.ui.car

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigSwap
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.home.rememberBigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.library.BigScanButton
import moe.ouom.neriplayer.ui.bigscreen.player.BigGlyphButton
import moe.ouom.neriplayer.ui.bigscreen.player.BigSeekBar
import moe.ouom.neriplayer.ui.bigscreen.player.bigRepeatLabel
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.common.CoverSwap
import moe.ouom.neriplayer.ui.component.common.MorphIcon
import moe.ouom.neriplayer.ui.screen.nowplaying.neteaseFavoriteFailureText
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingFavorite
import moe.ouom.neriplayer.ui.theme.NeriMotion

@Immutable
internal class CarPlayerActions(val song: SongItem?, val coverUrl: String?, val view: CarView, val onToggle: (CarView) -> Unit)

internal val CarPlayerBarHeight = 236.dp
private val PlayerShape = RoundedCornerShape(24.dp)
private val TransportGap = 10.dp
private val PaneInset = 14.dp

/** 播放器上三档按钮各有多大 */
@Immutable
internal class CarButtonSizes(val play: Dp, val skip: Dp, val side: Dp) {
    /** 左边的播放器至少要这么宽，三个播放按钮才排得下。再窄的话最右边的“下一首”会被压扁 */
    val paneWidth: Dp get() = play + skip * 2 + TransportGap * 2 + PaneInset * 2
}

internal val CarButtons = CarButtonSizes(play = 80.dp, skip = 64.dp, side = 56.dp)
private val StartHeight = 64.dp

/** 封面以外的内容要占这么高，剩下的都给封面 */
private val PaneFixedHeight = 306.dp
private val MinCover = 84.dp

/** 横屏时一直停在左边的播放器 */
@Composable
internal fun CarPlayerPane(actions: CarPlayerActions, modifier: Modifier) = CarPlayerCard(modifier) {
    val song = actions.song ?: return@CarPlayerCard CarPlayerStart(stacked = true, Modifier.fillMaxSize().padding(16.dp))
    val play = remember { FocusRequester() }
    BoxWithConstraints(Modifier.playFirst(play).fillMaxSize().padding(horizontal = PaneInset, vertical = 12.dp)) {
        val cover = (maxHeight - PaneFixedHeight).coerceAtMost(maxWidth)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            if (cover >= MinCover) {
                CarCover(actions, cover)
                Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) { CarSongText(song, TextAlign.Center) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CarCover(actions, MinCover)
                    Column(Modifier.weight(1f)) { CarSongText(song, TextAlign.Start) }
                }
            }
            Spacer(Modifier.weight(1f))
            BigSeekBar(song, Modifier.fillMaxWidth(), stacked = true)
            CarTransport(play, Modifier.padding(top = 2.dp, bottom = 8.dp))
            CarSideButtons(actions, Modifier.fillMaxWidth())
        }
    }
}

/** 竖屏和方屏时停在最下面的播放器 */
@Composable
internal fun CarPlayerBar(actions: CarPlayerActions, modifier: Modifier) = CarPlayerCard(modifier) {
    val song = actions.song ?: return@CarPlayerCard CarPlayerStart(stacked = false, Modifier.fillMaxSize().padding(16.dp))
    val play = remember { FocusRequester() }
    Column(Modifier.playFirst(play).fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CarCover(actions, 64.dp)
            Column(Modifier.weight(1f)) { CarSongText(song, TextAlign.Start) }
            CarFavoriteButton(song)
            CarViewButton(actions, CarView.Lyrics)
            CarViewButton(actions, CarView.Queue)
        }
        BigSeekBar(song, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            CarShuffleButton()
            CarTransport(play, Modifier)
            CarRepeatButton()
        }
    }
}

/** 从页面走进播放器先到播放键：停在进度条上的话，再按左右就变成快进快退了 */
internal fun Modifier.playFirst(play: FocusRequester): Modifier = focusProperties {
    onEnter = { if (requestedFocusDirection in ArrowDirections) play.requestFocus() }
}.focusGroup()

private val ArrowDirections = setOf(FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down)

@Composable
internal fun CarPlayerCard(modifier: Modifier, content: @Composable () -> Unit) =
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer, PlayerShape)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }

/** 还没有歌在放：能随机播放就给一个大按钮，点一下就有声音；什么歌都没有就直接带去登录或扫描。有 [hint] 时只说这句话，行驶时不带人去设置 */
@Composable
internal fun CarPlayerStart(stacked: Boolean, modifier: Modifier, @StringRes hint: Int? = null) {
    val screen = LocalBigScreen.current
    val quick = rememberBigQuickPlay()
    Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (stacked) Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(if (quick != null) AppR.string.tv_start_ready else hint ?: AppR.string.tv_start_empty),
            style = BigText.title, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(vertical = 14.dp)
        )
        when {
            quick != null -> BigButton(
                stringResource(quick.labelRes), { screen.playShuffled(quick.songs) }, Modifier.fillMaxWidth().height(StartHeight), icon = Icons.Rounded.Shuffle
            )
            hint != null -> Unit
            stacked -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { CarStartButtons(Modifier.fillMaxWidth().height(StartHeight)) }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { CarStartButtons(Modifier.weight(1f).height(StartHeight)) }
        }
    }
}

@Composable
private fun CarStartButtons(modifier: Modifier) {
    val screen = LocalBigScreen.current
    BigButton(stringResource(CoreCommonR.string.login_title), { screen.navigator.select(BigSection.Settings) }, modifier, icon = Icons.Rounded.AccountCircle)
    BigScanButton("car/scan", modifier)
}

/** 点封面和点歌词按钮一样 */
@Composable
private fun CarCover(actions: CarPlayerActions, size: Dp) {
    val label = stringResource(CoreCommonR.string.lyrics_title)
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    val scale = animateFloatAsState(if (playing) 1f else 0.92f, NeriMotion.smooth(), label = "car_cover")
    BigSurface(
        onClick = { actions.onToggle(CarView.Lyrics) },
        shape = RoundedCornerShape(16.dp),
        colors = BigSurfaceDefaults.card(),
        focusedScale = 1.03f,
        modifier = Modifier.size(size).semantics { contentDescription = label }
    ) {
        CoverSwap(actions.coverUrl, Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }) { url -> BigCover(url, size, Modifier.size(size), shape = RoundedCornerShape(16.dp)) }
    }
}

@Composable
private fun CarSongText(song: SongItem, align: TextAlign) = BigSwap(song, key = { it.stableKey() }) { shown ->
    // 暂停以后字也停下，不然便宜的车机会一直在画
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (align == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start) {
        BigLine(shown.displayName(), BigText.section, scrolling = playing, songSubtitle = shown.subtitle)
        BigLine(shown.displayArtist(), BigText.body, alpha = 0.72f)
    }
}

@Composable
internal fun CarTransport(play: FocusRequester, modifier: Modifier, sizes: CarButtonSizes = CarButtons) {
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TransportGap)) {
        BigGlyphButton(Icons.Rounded.SkipPrevious, stringResource(CoreCommonR.string.player_previous), { PlayerManager.previous() }, sizes.skip)
        BigSurface(
            onClick = { PlayerManager.togglePlayPause() },
            shape = CircleShape,
            colors = BigSurfaceDefaults.accent(),
            focusedScale = 1.06f,
            modifier = Modifier.focusRequester(play).size(sizes.play)
        ) {
            MorphIcon(
                icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                size = sizes.play * 0.55f,
                contentDescription = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play)
            )
        }
        BigGlyphButton(Icons.Rounded.SkipNext, stringResource(CoreCommonR.string.player_next), { PlayerManager.next() }, sizes.skip)
    }
}

@Composable
private fun CarSideButtons(actions: CarPlayerActions, modifier: Modifier) = Row(modifier, horizontalArrangement = Arrangement.SpaceBetween) {
    CarFavoriteButton(actions.song)
    CarPlayModeButton()
    CarViewButton(actions, CarView.Lyrics)
    CarViewButton(actions, CarView.Queue)
}

@Composable
private fun CarViewButton(actions: CarPlayerActions, target: CarView) = BigIconButton(
    icon = if (target == CarView.Queue) Icons.AutoMirrored.Rounded.QueueMusic else Icons.Rounded.Lyrics,
    label = stringResource(if (target == CarView.Queue) CoreCommonR.string.playlist_queue else CoreCommonR.string.lyrics_title),
    onClick = { actions.onToggle(target) },
    active = actions.view == target,
    size = CarButtons.side
)

@Composable
internal fun CarFavoriteButton(song: SongItem?, size: Dp = CarButtons.side) {
    val screen = LocalBigScreen.current
    val playlists by PlayerManager.playlistsFlow.collectAsStateWithLifecycle()
    val ready by PlayerManager.localPlaylistsReadyFlow.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val favorite = rememberNowPlayingFavorite(song, playlists, ready, remoteActionsEnabled = !screen.offlineMode) { reason ->
        screen.tell(resources.neteaseFavoriteFailureText(reason))
    }
    BigGlyphButton(
        icon = if (favorite.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        label = stringResource(if (favorite.liked) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add),
        enabled = favorite.enabled && song != null,
        onClick = { favorite.onRemoteClick?.invoke() ?: PlayerManager.toggleCurrentFavorite() },
        size = size
    )
}

@Composable
private fun CarShuffleButton() {
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    BigGlyphButton(Icons.Rounded.Shuffle, stringResource(CoreCommonR.string.player_shuffle), { PlayerManager.setShuffle(!shuffle) }, CarButtons.side, on = shuffle)
}

@Composable
private fun CarRepeatButton() {
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    BigGlyphButton(
        icon = if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
        label = stringResource(bigRepeatLabel(repeat)),
        on = repeat != Player.REPEAT_MODE_OFF,
        onClick = { PlayerManager.cycleRepeatMode() },
        size = CarButtons.side
    )
}

/** 随机和循环合成一个按钮，横屏的播放器放不下五个大按钮；单曲循环最影响听歌，开着时优先显示 */
internal enum class CarPlayMode {
    Plain, Shuffle, RepeatAll, RepeatOne;

    companion object {
        fun of(shuffle: Boolean, repeat: Int): CarPlayMode = when {
            repeat == Player.REPEAT_MODE_ONE -> RepeatOne
            shuffle -> Shuffle
            repeat == Player.REPEAT_MODE_ALL -> RepeatAll
            else -> Plain
        }
    }
}

@Composable
internal fun CarPlayModeButton(size: Dp = CarButtons.side) {
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    val mode = CarPlayMode.of(shuffle, repeat)
    BigGlyphButton(
        icon = when (mode) {
            // 顺序播放有自己的图标，和随机一眼就能分开
            CarPlayMode.Plain -> Icons.AutoMirrored.Rounded.PlaylistPlay
            CarPlayMode.Shuffle -> Icons.Rounded.Shuffle
            CarPlayMode.RepeatAll -> Icons.Rounded.Repeat
            CarPlayMode.RepeatOne -> Icons.Rounded.RepeatOne
        },
        label = stringResource(mode.label),
        on = mode != CarPlayMode.Plain,
        onClick = { stepPlayMode(shuffle, repeat, PlayerManager::setShuffle, PlayerManager::cycleRepeatMode) },
        size = size
    )
}

private val CarPlayMode.label: Int
    get() = when (this) {
        CarPlayMode.Plain -> bigRepeatLabel(Player.REPEAT_MODE_OFF)
        CarPlayMode.Shuffle -> CoreCommonR.string.player_shuffle
        CarPlayMode.RepeatAll -> bigRepeatLabel(Player.REPEAT_MODE_ALL)
        CarPlayMode.RepeatOne -> bigRepeatLabel(Player.REPEAT_MODE_ONE)
    }

/** 循环方式只能一档一档换：关闭、全部、单曲 */
internal fun stepPlayMode(shuffle: Boolean, repeat: Int, setShuffle: (Boolean) -> Unit, cycleRepeat: () -> Unit) {
    val mode = CarPlayMode.of(shuffle, repeat)
    if (mode == CarPlayMode.Plain) return setShuffle(true)
    if (shuffle) setShuffle(false)
    if (mode != CarPlayMode.Shuffle || repeat == Player.REPEAT_MODE_OFF) cycleRepeat()
}
