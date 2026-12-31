package moe.ouom.neriplayer.ui.tv.player

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigSwap
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.opensItemMenu
import moe.ouom.neriplayer.ui.bigscreen.player.BigLyrics
import moe.ouom.neriplayer.ui.bigscreen.player.BigPlayerLyrics
import moe.ouom.neriplayer.ui.bigscreen.player.BigSeekBar
import moe.ouom.neriplayer.ui.bigscreen.player.rememberBigLyrics
import moe.ouom.neriplayer.ui.component.common.CoverSwap
import moe.ouom.neriplayer.ui.component.focus.OnKeysReturn
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.playback.visual.mod.ModPlayerLayers
import moe.ouom.neriplayer.ui.playback.visual.mod.modCoverEffect
import moe.ouom.neriplayer.ui.playback.visual.mod.modShaderBackdrop
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val ControlsIdleMillis = 8_000L
private const val PointerRecordMillis = 500L
private const val NoLyricsWaitMillis = 1_200L

/** 收起按钮以后，左边这一块往下挪这么多，刚好停在屏幕正中 */
private val IdleShift = 42.dp
private val BottomSpace = 28.dp
private val PortraitTransport = 316.dp
private val SideFade = 118.dp

/** 右下角三个按钮的中心和它们周围要让出的地方 */
private val SideShadeCenter = 79.dp
private val SideShadeBottom = 58.dp
private val SideShadeHeight = 82.dp
private const val SideShadeStretch = 2.3f

/**
 * 全屏播放页：左边是封面、歌名、进度和按钮，右边整个高度都是歌词
 *
 * 一段时间不操作就收起按钮，只留封面和歌词；按任意方向键或碰一下屏幕再出来
 */
@Composable
internal fun TvPlayerPage(song: SongItem?, coverUrl: String?, open: Boolean, onClose: () -> Unit) = TvPlayerTheme {
    val panels = remember { BigPanelState() }
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    val controls = remember { TvControlsVisibility() }
    val used = controls.lastUsedAt
    LaunchedEffect(open, used, playing, panels.content) {
        // 正在收起来的时候保持现在的样子
        if (!open) return@LaunchedEffect
        controls.shown = true
        if (!playing || panels.content != null) return@LaunchedEffect
        delay(ControlsIdleMillis)
        controls.shown = false
    }
    // 焦点还空着，这一下不会送到页面里，按钮要在这里叫出来
    OnKeysReturn { controls.onPointer() }
    BigBackHandler(enabled = open, onBack = onClose)
    val moreTitle = stringResource(CoreCommonR.string.nowplaying_more_options)
    val showMenu = { panels.show(moreTitle) { TvPlayerMenu(panels) } }
    BigPanelHost(
        state = panels,
        modifier = Modifier.fillMaxSize().wakesOnTouch(controls).onPreviewKeyEvent { event -> controls.onKey(event) || event.opensItemMenu(showMenu) }
    ) {
        // 模组可以换掉整块背景，也可以在歌词和封面的上面、下面加动效
        if (!modShaderBackdrop()) TvPlayerBackdrop(coverUrl, playing)
        ModPlayerLayers(ModEffect.SLOT_BACKDROP)
        TvPlayerStage(TvPlayerNow(song, coverUrl, playing, open), controls.shown, panels, showMenu)
        ModPlayerLayers(ModEffect.SLOT_OVERLAY)
    }
}

@Immutable
internal class TvPlayerNow(val song: SongItem?, val coverUrl: String?, val playing: Boolean, val open: Boolean)

@Composable
private fun TvPlayerStage(
    now: TvPlayerNow, shown: Boolean, panels: BigPanelState, showMenu: () -> Unit, focus: TvPlayerFocus = remember { TvPlayerFocus() }
) = BoxWithConstraints(Modifier.fillMaxSize().onFocusChanged { focus.inside = it.hasFocus }) {
    val edge = BigMetrics.edge
    val frame = remember(maxWidth, maxHeight, edge) { tvPlayerFrame(maxWidth, maxHeight, edge) }
    val lyrics = rememberBigLyrics(now.song)
    val quiet = animateFloatAsState(if (shown) 0f else 1f, NeriMotion.smooth(), label = "tv_player_quiet")
    // 收起动画没放完就又打开时，页面还是原来那一个，也要重新接住焦点；屏幕转了方向，按钮是新的一排，同样要接
    LaunchedEffect(now.open, frame.wide) { if (now.open && panels.content == null) focus.play.requestWhenLaidOut(frames = 8) }
    // 拖过进度条以后焦点还在它上面，接着按左右键要能继续快进
    OnKeysReturn { if (now.open && panels.content == null && !focus.inside) focus.play.requestWhenLaidOut() }
    val side: @Composable (Modifier) -> Unit = { modifier ->
        TvSideButtons(now.song, panels, showMenu, focus, modifier.graphicsLayer { alpha = 1f - quiet.value })
    }
    if (frame.wide) {
        val alone = animateFloatAsState(if (rememberNoLyrics(lyrics, now.song)) 1f else 0f, NeriMotion.smooth(), label = "tv_player_alone")
        val toMiddle = maxWidth / 2 - frame.center
        BigPlayerLyrics(
            lyrics, frame.lyricSize,
            Modifier.fillMaxSize().padding(start = frame.lyricsStart, end = edge).graphicsLayer { alpha = 1f - alone.value }.fadesUnderSideButtons { 1f - quiet.value },
            bottomFade = SideFade, emptyHint = false
        )
        TvPlayerBlock(
            now, frame, focus, quiet,
            Modifier.align(Alignment.CenterStart).offset(x = frame.center - frame.block / 2).width(frame.block)
                .offset { IntOffset((toMiddle.toPx() * alone.value).roundToInt(), 0) }
                .graphicsLayer { translationY = IdleShift.toPx() * quiet.value }
        )
        side(Modifier.align(Alignment.BottomEnd).padding(end = edge, bottom = BottomSpace + 6.dp))
    } else {
        TvPortraitPlayer(now, frame, lyrics, focus, quiet, side)
    }
}

/** 长歌词会走到右下角的按钮下面，到那里就淡掉，字和按钮不叠在一起。[shown] 是按钮现在露出多少 */
private fun Modifier.fadesUnderSideButtons(shown: () -> Float): Modifier = graphicsLayer {
    compositingStrategy = if (shown() > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
}.drawWithContent {
    drawContent()
    val strength = shown().coerceIn(0f, 1f)
    if (strength <= 0f) return@drawWithContent
    val radius = SideShadeHeight.toPx()
    val center = Offset(size.width - SideShadeCenter.toPx(), size.height - SideShadeBottom.toPx())
    val solid = Color.Black.copy(alpha = strength)
    scale(scaleX = SideShadeStretch, scaleY = 1f, pivot = center) {
        drawCircle(Brush.radialGradient(0f to solid, 0.5f to solid, 1f to Color.Transparent, center = center, radius = radius), radius, center, blendMode = BlendMode.DstOut)
    }
}

/** 竖着放的屏幕：封面、歌名、歌词、按钮从上往下排 */
@Composable
private fun TvPortraitPlayer(
    now: TvPlayerNow, frame: TvPlayerFrame, lyrics: BigLyrics, focus: TvPlayerFocus, quiet: State<Float>, side: @Composable (Modifier) -> Unit
) = Column(Modifier.fillMaxSize().padding(vertical = BigMetrics.edge), horizontalAlignment = Alignment.CenterHorizontally) {
    TvPlayerCover(now, frame.cover)
    TvPlayerTitle(now, Modifier.width(frame.block).padding(top = 22.dp), portrait = true)
    BigPlayerLyrics(lyrics, frame.lyricSize, Modifier.weight(1f).fillMaxWidth().padding(horizontal = frame.lyricsStart), bottomFade = 70.dp)
    TvPlayerProgress(now.song, quiet, Modifier.width(frame.block))
    Row(Modifier.width(frame.block).padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TvTransportButtons(now.playing, focus, Modifier.width(PortraitTransport).graphicsLayer { alpha = 1f - quiet.value })
        side(Modifier)
    }
}

/** 封面、歌名、进度、按钮同宽，看起来是完整的一块 */
@Composable
private fun TvPlayerBlock(now: TvPlayerNow, frame: TvPlayerFrame, focus: TvPlayerFocus, quiet: State<Float>, modifier: Modifier) =
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        TvPlayerCover(now, frame.cover)
        TvPlayerTitle(now, Modifier.fillMaxWidth().padding(top = 16.dp))
        TvPlayerProgress(now.song, quiet, Modifier.fillMaxWidth().padding(top = 4.dp))
        TvTransportButtons(now.playing, focus, Modifier.fillMaxWidth().padding(top = 14.dp).graphicsLayer { alpha = 1f - quiet.value }, frame.buttonScale)
    }

@Composable
private fun TvPlayerCover(now: TvPlayerNow, size: Dp) {
    // 暂停时封面退后一点，隔着客厅也看得出停了
    val scale = animateFloatAsState(if (now.playing) 1f else 0.9f, NeriMotion.smooth(), label = "tv_player_cover")
    val shape = RoundedCornerShape(16.dp)
    val effect = modCoverEffect()
    CoverSwap(now.coverUrl, Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }) { url -> BigCover(url, size, Modifier.size(size).shadow(26.dp, shape).then(effect), shape = shape) }
}

@Composable
private fun TvPlayerTitle(now: TvPlayerNow, modifier: Modifier, portrait: Boolean = false) =
    BigSwap(now.song, key = { it?.stableKey() }, modifier) { shown ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start) {
            BigLine(
                shown?.displayName().orEmpty(),
                if (portrait) BigText.page else BigText.section.copy(fontSize = 23.sp, lineHeight = 30.sp),
                scrolling = now.playing, songSubtitle = shown?.subtitle
            )
            BigLine(shown?.displayArtist().orEmpty(), if (portrait) BigText.section.copy(fontWeight = FontWeight.Normal) else BigText.body.copy(fontSize = 17.sp, lineHeight = 23.sp), scrolling = now.playing, alpha = 0.66f)
        }
    }

/** 两个时间中间写音质和来源，读不到时空着 */
@Composable
private fun TvPlayerProgress(song: SongItem?, quiet: State<Float>, modifier: Modifier) {
    val info by PlayerManager.currentPlaybackAudioInfoFlow.collectAsStateWithLifecycle()
    val specs = remember(info) { info?.let { listOfNotNull(it.qualityLabel, it.codecLabel) + it.specParts }.orEmpty().distinct().joinToString(" · ") }
    BigSeekBar(song, modifier, stacked = true, note = specs, quiet = { quiet.value.coerceIn(0f, 1f) })
}

/** 歌词还没读完时也是空的，过一会儿还没有才算没有。换歌时先保持原样，封面不会来回跑 */
@Composable
private fun rememberNoLyrics(lyrics: BigLyrics, song: SongItem?): Boolean {
    val empty = lyrics.isEmpty
    var none by remember { mutableStateOf(false) }
    LaunchedEffect(empty, song?.stableKey()) {
        if (empty) delay(NoLyricsWaitMillis)
        none = empty
    }
    return none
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
