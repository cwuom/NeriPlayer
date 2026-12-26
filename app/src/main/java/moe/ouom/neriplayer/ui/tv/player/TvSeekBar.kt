package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.ui.graphics.StrokeCap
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
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.tv.component.LocalTvKeySounds
import moe.ouom.neriplayer.ui.tv.component.LocalTvSpace
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.util.format.formatDuration

private const val SeekStepMillis = 5_000L
private const val SeekFastStepMillis = 15_000L
private const val SeekFasterStepMillis = 30_000L
private const val SeekCommitDelayMillis = 450L

/** 按住不放时一步比一步大，长歌也能很快拖到后面 */
internal fun tvSeekStep(repeatCount: Int): Long = when {
    repeatCount < 6 -> SeekStepMillis
    repeatCount < 20 -> SeekFastStepMillis
    else -> SeekFasterStepMillis
}

/** 拖动中的位置只在这里预览，停手片刻后才真的跳过去，免得按一下就重新缓冲一次 */
@Stable
internal class TvSeekState {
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
internal fun TvSeekCommit(state: TvSeekState, stillPlaying: () -> Boolean, seek: (Long) -> Unit) {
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

/** 进度条：停在上面按左右键快退快进，触摸屏上也能点和拖 */
@Composable
internal fun TvSeekBar(song: SongItem?, modifier: Modifier = Modifier, stacked: Boolean = false) {
    val position by PlayerManager.playbackPositionFlow.collectAsStateWithLifecycle()
    val known by PlayerManager.playbackDurationFlow.collectAsStateWithLifecycle()
    val duration = known.takeIf { it > 0L } ?: song?.durationMs ?: 0L
    val songKey = song?.stableKey()
    val state = remember(songKey) { TvSeekState() }
    TvSeekCommit(state, stillPlaying = { PlayerManager.currentSongFlow.value?.stableKey() == songKey }, seek = PlayerManager::seekTo)
    val shown = state.preview ?: position
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        // 地方窄时时间放到进度条下面，进度条才够长
        if (stacked) Column(modifier) {
            TvSeekTrack(shown, duration, state, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TvLine(formatDuration(shown), TvText.label, alpha = 0.8f)
                TvLine(formatDuration(duration), TvText.label, alpha = 0.8f)
            }
        } else Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TvLine(formatDuration(shown), TvText.label, alpha = 0.8f)
            TvSeekTrack(shown, duration, state, Modifier.weight(1f))
            TvLine(formatDuration(duration), TvText.label, alpha = 0.8f)
        }
    }
}

@Composable
private fun TvSeekTrack(position: Long, duration: Long, state: TvSeekState, modifier: Modifier) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val latest = rememberUpdatedState(position)
    val sounds = LocalTvKeySounds.current
    val scheme = MaterialTheme.colorScheme
    val touch = LocalTvSpace.current.touch
    val height by animateDpAsState(if (focused) 14.dp else if (touch) 8.dp else 5.dp, label = "tv_seek_height")
    val fraction = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val label = stringResource(CoreCommonR.string.mini_player_progress)
    Canvas(
        modifier
            .height(if (touch) 40.dp else 34.dp)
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
                if (event.type == KeyEventType.KeyDown) state.move(direction * tvSeekStep(event.nativeKeyEvent.repeatCount), latest.value, duration)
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
        val stroke = height.toPx()
        val y = center.y
        val inset = stroke / 2
        val width = size.width - stroke
        drawLine(scheme.onSurface.copy(alpha = 0.22f), Offset(inset, y), Offset(inset + width, y), stroke, StrokeCap.Round)
        if (fraction > 0f) drawLine(scheme.onSurface, Offset(inset, y), Offset(inset + width * fraction, y), stroke, StrokeCap.Round)
        val thumb = Offset(inset + width * fraction, y)
        // 触摸屏上圆点一直在，拿到焦点时要再大一圈才看得出来
        if (focused) drawCircle(scheme.onSurface.copy(alpha = 0.24f), radius = 20.dp.toPx(), center = thumb)
        if (focused || touch) drawCircle(scheme.onSurface, radius = (if (focused && touch) 13.dp else 11.dp).toPx(), center = thumb)
    }
}
