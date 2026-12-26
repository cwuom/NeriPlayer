package moe.ouom.neriplayer.ui.bigscreen.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigKeySounds
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.util.format.formatDuration

private const val SeekStepMillis = 5_000L
private const val SeekFastStepMillis = 15_000L
private const val SeekFasterStepMillis = 30_000L
private const val SeekCommitDelayMillis = 450L
private const val TimeAlpha = 0.72f
private const val NoteAlpha = 0.5f
private const val QuietTrackFade = 0.55f

/** 按住不放时一步比一步大，长歌也能很快拖到后面 */
internal fun bigSeekStep(repeatCount: Int): Long = when {
    repeatCount < 6 -> SeekStepMillis
    repeatCount < 20 -> SeekFastStepMillis
    else -> SeekFasterStepMillis
}

/** 拖动中的位置只在这里预览，停手片刻后才真的跳过去，免得按一下就重新缓冲一次 */
@Stable
internal class BigSeekState {
    var preview by mutableStateOf<Long?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set

    fun move(deltaMs: Long, position: Long, duration: Long) {
        if (duration <= 0L) return
        preview = ((preview ?: position) + deltaMs).coerceIn(0L, duration)
        revision++
    }

    fun moveTo(target: Long, duration: Long) {
        if (duration <= 0L) return
        preview = target.coerceIn(0L, duration)
        revision++
    }

    fun take(): Long? = preview.also { preview = null }
}

/** 停手片刻后跳过去。没等到就离开了播放页也要跳，除非已经在放别的歌：[state] 换了就是换了歌 */
@Composable
internal fun BigSeekCommit(state: BigSeekState, stillPlaying: () -> Boolean, seek: (Long) -> Unit) {
    val commit by rememberUpdatedState(seek)
    LaunchedEffect(state, state.revision) {
        if (state.preview == null) return@LaunchedEffect
        delay(SeekCommitDelayMillis)
        state.take()?.let(commit)
    }
    DisposableEffect(state) {
        onDispose { state.take()?.let { if (stillPlaying()) commit(it) } }
    }
}

/**
 * 进度条：停在上面按左右键快退快进，触摸屏上也能点和拖
 *
 * [stacked] 时时间放在下面，[note] 是两个时间中间的小字，[quiet] 从 0 到 1 时只留下一条淡淡的线
 */
@Composable
internal fun BigSeekBar(
    song: SongItem?, modifier: Modifier = Modifier, stacked: Boolean = false, note: String = "", quiet: () -> Float = { 0f }
) {
    val position by PlayerManager.playbackPositionFlow.collectAsStateWithLifecycle()
    val known by PlayerManager.playbackDurationFlow.collectAsStateWithLifecycle()
    val duration = known.takeIf { it > 0L } ?: song?.durationMs ?: 0L
    val songKey = song?.stableKey()
    val state = remember(songKey) { BigSeekState() }
    BigSeekCommit(state, stillPlaying = { PlayerManager.currentSongFlow.value?.stableKey() == songKey }, seek = PlayerManager::seekTo)
    val shown = state.preview ?: position
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        // 地方窄时时间放到进度条下面，进度条才够长
        if (stacked) Column(modifier) {
            BigSeekTrack(shown, duration, state, Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - quiet() * QuietTrackFade })
            Row(Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - quiet() }, verticalAlignment = Alignment.CenterVertically) {
                BigLine(formatDuration(shown), BigText.label, alpha = if (state.preview != null) 1f else TimeAlpha)
                BigLine(note, BigText.label.copy(fontSize = 12.sp), Modifier.weight(1f).padding(horizontal = 8.dp), alpha = NoteAlpha, textAlign = TextAlign.Center)
                BigLine(formatDuration(duration), BigText.label, alpha = TimeAlpha)
            }
        } else Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BigLine(formatDuration(shown), BigText.label, alpha = TimeAlpha)
            BigSeekTrack(shown, duration, state, Modifier.weight(1f))
            BigLine(formatDuration(duration), BigText.label, alpha = TimeAlpha)
        }
    }
}

@Composable
private fun BigSeekTrack(position: Long, duration: Long, state: BigSeekState, modifier: Modifier) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val latest = rememberUpdatedState(position)
    val sounds = LocalBigKeySounds.current
    val scheme = MaterialTheme.colorScheme
    val touch = LocalBigSpace.current.touch
    val swell = animateFloatAsState(if (focused || state.preview != null) 1f else 0f, NeriMotion.snappy(), label = "big_seek_swell")
    val fraction = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val label = stringResource(CoreCommonR.string.mini_player_progress)
    Canvas(
        modifier
            .height(if (touch) 40.dp else 28.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { target ->
                    state.moveTo((target * duration).toLong(), duration)
                    duration > 0L
                }
            }
            .onKeyEvent { event ->
                val direction = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) state.move(direction * bigSeekStep(event.nativeKeyEvent.repeatCount), latest.value, duration)
                true
            }
            .onFocusChanged { if (it.isFocused) sounds?.onFocusMoved() }
            .focusable(interactionSource = interactions)
            .pointerInput(state, duration) {
                detectTapGestures { state.moveTo((it.x / size.width * duration).toLong(), duration) }
            }
            .pointerInput(state, duration) {
                detectHorizontalDragGestures { change, _ -> state.moveTo((change.position.x / size.width * duration).toLong(), duration) }
            }
    ) {
        drawSeekTrack(fraction, swell.value, scheme.onSurface, touch)
    }
}

/** 平时是细细一条；停在上面时变粗，圆点跟着长出来 */
private fun DrawScope.drawSeekTrack(fraction: Float, swell: Float, color: Color, touch: Boolean) {
    val stroke = lerp(if (touch) 6.dp else 4.dp, if (touch) 10.dp else 8.dp, swell).toPx()
    val start = Offset(stroke / 2, center.y)
    val end = Offset(size.width - stroke / 2, center.y)
    val reached = lerp(start, end, fraction)
    drawLine(color.copy(alpha = 0.22f), start, end, stroke, StrokeCap.Round)
    if (fraction > 0f) drawLine(color, start, reached, stroke, StrokeCap.Round)
    // 触摸屏上圆点一直在，让人看得出能拖
    val thumb = lerp(if (touch) 7.dp else 0.dp, if (touch) 11.dp else 9.dp, swell).toPx()
    if (thumb > 0f) drawCircle(color, thumb, reached)
    if (swell > 0f) drawCircle(color.copy(alpha = 0.2f * swell.coerceAtMost(1f)), thumb + 7.dp.toPx() * swell, reached)
}
