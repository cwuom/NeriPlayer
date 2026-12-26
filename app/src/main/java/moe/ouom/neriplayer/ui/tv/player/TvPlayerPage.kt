package moe.ouom.neriplayer.ui.tv.player

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.playback.visual.nowPlayingBlurImageRequest
import moe.ouom.neriplayer.ui.screen.nowplaying.neteaseFavoriteFailureText
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingFavorite
import moe.ouom.neriplayer.ui.tv.component.TvCover
import moe.ouom.neriplayer.ui.tv.component.TvIconButton
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvPanelHost
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.component.TvSurface
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.opensTvMenu
import moe.ouom.neriplayer.ui.tv.shell.LocalTv

private const val ControlsIdleMillis = 8_000L
private const val PointerRecordMillis = 500L
private const val ControlsFadeMillis = 350
private val CoverSize = 264.dp
private val PlayButton = 74.dp
private val SkipButton = 62.dp
private val SmallButton = 54.dp
private val ButtonRowGap = 14.dp

/**
 * 全屏播放页：左边封面和歌名，右边歌词，下面进度和按钮
 *
 * 一段时间不操作就收起按钮，只留封面和歌词；按任意方向键或碰一下屏幕再出来
 */
@Composable
internal fun TvPlayerPage(song: SongItem?, coverUrl: String?, open: Boolean, onClose: () -> Unit) {
    val panels = remember { TvPanelState() }
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    val controls = remember { TvControlsVisibility() }
    val used = controls.lastUsedAt
    LaunchedEffect(used, playing, panels.content) {
        controls.shown = true
        if (!playing || panels.content != null) return@LaunchedEffect
        delay(ControlsIdleMillis)
        controls.shown = false
    }
    BackHandler(enabled = open, onBack = onClose)
    val moreTitle = stringResource(CoreCommonR.string.nowplaying_more_options)
    val showMenu = { panels.show(moreTitle) { TvPlayerMenu(panels) } }
    TvPanelHost(
        state = panels,
        modifier = Modifier.fillMaxSize().wakesOnTouch(controls).onPreviewKeyEvent { event -> controls.onKey(event) || event.opensTvMenu(showMenu) }
    ) {
        TvPlayerBackdrop(coverUrl)
        Column(Modifier.fillMaxSize().padding(horizontal = TvMetrics.edge)) {
            Row(Modifier.weight(1f).fillMaxWidth().padding(top = TvMetrics.top), verticalAlignment = Alignment.CenterVertically) {
                TvPlayerCover(song, coverUrl)
                TvPlayerLyrics(song, Modifier.weight(1f).fillMaxHeight().padding(start = 44.dp))
            }
            TvPlayerControls(song, playing, open, controls.shown, panels, showMenu)
        }
    }
}

/** 记录最近一次操作；按钮收起时的第一下只用来把它们叫出来 */
@Stable
internal class TvControlsVisibility(private val now: () -> Long = SystemClock::uptimeMillis) {
    var shown by mutableStateOf(true)
    var lastUsedAt by mutableLongStateOf(0L)
        private set

    fun onKey(event: KeyEvent): Boolean {
        if (event.key == Key.Back || event.key == Key.Escape || event.nativeKeyEvent.keyCode in SoundKeys) return false
        val waking = !shown
        if (event.type == KeyEventType.KeyDown) lastUsedAt = now()
        // 按下时叫醒按钮，抬起时 shown 已经变回来，不会再吃掉一次
        return waking && event.type == KeyEventType.KeyDown
    }

    /** 手指或鼠标动了一下。返回 true 时按钮刚才是收起的；拖动时一秒有几十次，不用每次都记 */
    fun onPointer(): Boolean {
        val waking = !shown
        if (waking || now() - lastUsedAt >= PointerRecordMillis) lastUsedAt = now()
        return waking
    }
}

/**
 * 触摸屏和空中鼠标的操作
 *
 * 按钮收起时第一下只把它们叫出来，不会点到看不见的按钮。整页都接着触摸，也不会点到播放页下面的列表
 */
internal fun Modifier.wakesOnTouch(controls: TvControlsVisibility): Modifier = pointerInput(controls) {
    awaitPointerEventScope {
        var waking = false
        var last = Offset.Unspecified
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val at = event.changes.first().position
            // 鼠标停着不动时，歌词一滚动系统也会按原来的位置补发一次悬停，不能算在操作
            val used = event.type == PointerEventType.Press || event.type == PointerEventType.Scroll || last.isSpecified && at != last
            last = at
            val hidden = used && controls.onPointer()
            if (event.type == PointerEventType.Press && hidden) waking = true
            if (waking) event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) waking = false
        }
    }
}

/** 播放和音量键不叫醒按钮。系统自带的判断要安卓 12 才能用，更老的电视上调用会闪退 */
internal val SoundKeys = setOf(
    AndroidKeyEvent.KEYCODE_MEDIA_PLAY,
    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE,
    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    AndroidKeyEvent.KEYCODE_HEADSETHOOK,
    AndroidKeyEvent.KEYCODE_MEDIA_STOP,
    AndroidKeyEvent.KEYCODE_MEDIA_NEXT,
    AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS,
    AndroidKeyEvent.KEYCODE_MEDIA_REWIND,
    AndroidKeyEvent.KEYCODE_MEDIA_RECORD,
    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    AndroidKeyEvent.KEYCODE_VOLUME_UP,
    AndroidKeyEvent.KEYCODE_VOLUME_DOWN,
    AndroidKeyEvent.KEYCODE_VOLUME_MUTE
)

/** 封面先缩小再模糊，铺满屏幕也不用实时算 */
@Composable
private fun TvPlayerBackdrop(coverUrl: String?) {
    val context = LocalContext.current
    val offline = LocalTv.current.offlineMode
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(background)) {
        if (coverUrl != null) {
            AsyncImage(
                model = remember(coverUrl, offline) {
                    nowPlayingBlurImageRequest(context, coverUrl, BackdropBlur, BackdropSizePx, assetVersion = "tv", offlineMode = offline)
                        .crossfade(BackdropFadeMillis).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.55f,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(background.copy(alpha = 0.35f), background.copy(alpha = 0.82f)))))
    }
}

private const val BackdropBlur = 24f
private const val BackdropSizePx = 256
private const val BackdropFadeMillis = 400

@Composable
private fun TvPlayerCover(song: SongItem?, coverUrl: String?) = Column(Modifier.width(CoverSize)) {
    TvCover(coverUrl, CoverSize, Modifier.size(CoverSize), shape = RoundedCornerShape(18.dp))
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        TvLine(song?.displayName().orEmpty(), TvText.page.copy(fontSize = 23.sp, lineHeight = 30.sp), Modifier.padding(top = 14.dp), scrolling = true)
        TvLine(song?.displayArtist().orEmpty(), TvText.body, alpha = 0.76f)
        TvAudioSpecs()
    }
}

/** 音质和来源，读不到时不占位置 */
@Composable
private fun TvAudioSpecs() {
    val info by PlayerManager.currentPlaybackAudioInfoFlow.collectAsStateWithLifecycle()
    val text = remember(info) { info?.let { listOfNotNull(it.qualityLabel, it.codecLabel) + it.specParts }.orEmpty().distinct().joinToString(" · ") }
    if (text.isNotEmpty()) TvLine(text, TvText.label, Modifier.padding(top = 2.dp), alpha = 0.56f)
}

@Composable
private fun TvPlayerControls(
    song: SongItem?, playing: Boolean, open: Boolean, shown: Boolean, panels: TvPanelState, showMenu: () -> Unit
) {
    val play = remember { FocusRequester() }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(ControlsFadeMillis), label = "tv_controls")
    // 收起动画没放完就又打开时，页面还是原来那一个，也要重新接住焦点
    LaunchedEffect(open) { if (open) play.requestWhenLaidOut(frames = 8) }
    Column(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        TvSeekBar(song, Modifier.fillMaxWidth())
        TvButtonRow(Modifier.fillMaxWidth().padding(top = 6.dp).graphicsLayer { this.alpha = alpha }) {
            TvTransportButtons(playing, play)
            TvSideButtons(song, panels, showMenu)
        }
    }
}

/** 播放按钮居中、其余靠右；4:3 的屏幕放不下时播放按钮往左让，不会叠在一起 */
@Composable
private fun TvButtonRow(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    val (main, side) = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
    val width = constraints.maxWidth
    val height = maxOf(main.height, side.height)
    layout(width, height) {
        val room = width - side.width - ButtonRowGap.roundToPx() - main.width
        main.placeRelative(((width - main.width) / 2).coerceAtMost(room).coerceAtLeast(0), (height - main.height) / 2)
        side.placeRelative(width - side.width, (height - side.height) / 2)
    }
}

@Composable
private fun TvTransportButtons(playing: Boolean, play: FocusRequester) {
    val shuffle by PlayerManager.shuffleModeFlow.collectAsStateWithLifecycle()
    val repeat by PlayerManager.repeatModeFlow.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        TvIconButton(
            Icons.Rounded.Shuffle, stringResource(CoreCommonR.string.player_shuffle), active = shuffle, size = SmallButton,
            onClick = { PlayerManager.setShuffle(!shuffle) }
        )
        TvIconButton(Icons.Rounded.SkipPrevious, stringResource(CoreCommonR.string.player_previous), size = SkipButton, onClick = { PlayerManager.previous() })
        TvSurface(
            onClick = { PlayerManager.togglePlayPause() },
            shape = CircleShape,
            focusedScale = 1.08f,
            modifier = Modifier.size(PlayButton).focusRequester(play)
        ) {
            Icon(
                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play),
                modifier = Modifier.size(42.dp)
            )
        }
        TvIconButton(Icons.Rounded.SkipNext, stringResource(CoreCommonR.string.player_next), size = SkipButton, onClick = { PlayerManager.next() })
        TvIconButton(
            icon = if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            label = stringResource(tvRepeatLabel(repeat)),
            active = repeat != Player.REPEAT_MODE_OFF,
            size = SmallButton,
            onClick = { PlayerManager.cycleRepeatMode() }
        )
    }
}

@StringRes
internal fun tvRepeatLabel(mode: Int): Int = when (mode) {
    Player.REPEAT_MODE_ONE -> CoreCommonR.string.playlist_mode_repeat_one
    Player.REPEAT_MODE_ALL -> CoreCommonR.string.playlist_mode_repeat_all
    else -> CoreCommonR.string.playlist_mode_repeat_off
}

@Composable
private fun TvSideButtons(song: SongItem?, panels: TvPanelState, showMenu: () -> Unit) {
    val tv = LocalTv.current
    val playlists by PlayerManager.playlistsFlow.collectAsStateWithLifecycle()
    val ready by PlayerManager.localPlaylistsReadyFlow.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val favorite = rememberNowPlayingFavorite(song, playlists, ready, remoteActionsEnabled = !tv.offlineMode) { reason ->
        tv.tell(resources.neteaseFavoriteFailureText(reason))
    }
    val queueTitle = stringResource(CoreCommonR.string.playlist_queue)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        TvIconButton(
            icon = if (favorite.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(if (favorite.liked) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add),
            active = favorite.liked,
            size = SmallButton,
            enabled = favorite.enabled && song != null,
            onClick = { favorite.onRemoteClick?.invoke() ?: PlayerManager.toggleCurrentFavorite() }
        )
        TvIconButton(Icons.AutoMirrored.Rounded.QueueMusic, queueTitle, size = SmallButton, onClick = {
            panels.show(queueTitle) { TvQueuePanel(onPlay = { index -> PlayerManager.playFromQueue(index) }) }
        })
        TvIconButton(Icons.Rounded.MoreVert, stringResource(CoreCommonR.string.nowplaying_more_options), size = SmallButton, onClick = showMenu)
    }
}
