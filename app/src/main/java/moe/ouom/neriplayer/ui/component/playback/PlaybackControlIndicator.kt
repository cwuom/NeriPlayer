package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private const val PLAYBACK_WAITING_VISUAL_DELAY_MS = 1_000L

internal enum class PlaybackControlVisualState {
    PLAY,
    PAUSE,
    RESTORE_VOLUME,
    WAITING
}

@Composable
internal fun PlaybackControlIndicator(
    isPlaying: Boolean,
    isPlaybackWaiting: Boolean,
    playContentDescription: String,
    pauseContentDescription: String,
    waitingContentDescription: String,
    modifier: Modifier = Modifier,
    isAudioRouteMuted: Boolean = false,
    restoreVolumeContentDescription: String = playContentDescription,
    color: Color = LocalContentColor.current,
    progressIndicatorSize: Dp = 24.dp,
    progressStrokeWidth: Dp = 2.5.dp,
    iconSize: Dp = 24.dp,
    immediateWaiting: Boolean = false
) {
    // Clean 用实心圆角字形, 与无底座的主键更协调; Material 保持描边字形
    val clean = NeriDesign.isClean
    val delayedPlaybackWaiting = rememberDelayedPlaybackWaiting(isPlaybackWaiting,
        if (immediateWaiting) 0 else PLAYBACK_WAITING_VISUAL_DELAY_MS)
    val visualState = resolvePlaybackControlVisualState(
        isPlaying = isPlaying,
        isPlaybackWaiting = delayedPlaybackWaiting,
        isAudioRouteMuted = isAudioRouteMuted
    )
    val resolvedContentDescription = resolvePlaybackControlContentDescription(
        isPlaying = isPlaying,
        isPlaybackWaiting = delayedPlaybackWaiting,
        playContentDescription = playContentDescription,
        pauseContentDescription = pauseContentDescription,
        waitingContentDescription = waitingContentDescription,
        isAudioRouteMuted = isAudioRouteMuted,
        restoreVolumeContentDescription = restoreVolumeContentDescription
    )

    if (immediateWaiting && visualState == PlaybackControlVisualState.WAITING) {
        // 本地请求需要立即确认，等待圈不经过内容切换动画
        Box(modifier, contentAlignment = Alignment.Center) {
            PlaybackWaitingIndicator(resolvedContentDescription, waitingContentDescription, color,
                progressIndicatorSize, progressStrokeWidth)
        }
        return
    }

    AnimatedContent(
        targetState = visualState,
        modifier = modifier,
        contentAlignment = Alignment.Center,
        label = "playback_control_indicator",
        transitionSpec = {
            (scaleIn() + fadeIn()) togetherWith (scaleOut() + fadeOut())
        }
    ) { state ->
        when (state) {
            PlaybackControlVisualState.PLAY -> Icon(
                imageVector = if (clean) Icons.Rounded.PlayArrow else Icons.Outlined.PlayArrow,
                contentDescription = resolvedContentDescription,
                tint = color,
                modifier = Modifier.size(iconSize)
            )

            PlaybackControlVisualState.PAUSE -> Icon(
                imageVector = if (clean) Icons.Rounded.Pause else Icons.Outlined.Pause,
                contentDescription = resolvedContentDescription,
                tint = color,
                modifier = Modifier.size(iconSize)
            )

            PlaybackControlVisualState.RESTORE_VOLUME -> Icon(
                imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                contentDescription = resolvedContentDescription,
                tint = color,
                modifier = Modifier.size(iconSize)
            )

            PlaybackControlVisualState.WAITING -> PlaybackWaitingIndicator(
                resolvedContentDescription, waitingContentDescription, color, progressIndicatorSize, progressStrokeWidth)
        }
    }
}

@Composable
private fun PlaybackWaitingIndicator(description: String, waitingDescription: String, color: Color, size: Dp, stroke: Dp) {
    // AnimatedContent 把调用方的固定尺寸原样传给子项, 不放宽约束的话细线等待圈会被撑成字形大小
    CircularProgressIndicator(modifier = Modifier.wrapContentSize().size(size).semantics {
        contentDescription = description
        stateDescription = waitingDescription
    }, color = color, strokeWidth = stroke)
}

internal fun resolvePlaybackControlVisualState(
    isPlaying: Boolean,
    isPlaybackWaiting: Boolean,
    isAudioRouteMuted: Boolean
): PlaybackControlVisualState {
    return when {
        isAudioRouteMuted -> PlaybackControlVisualState.RESTORE_VOLUME
        isPlaybackWaiting -> PlaybackControlVisualState.WAITING
        isPlaying -> PlaybackControlVisualState.PAUSE
        else -> PlaybackControlVisualState.PLAY
    }
}

@Composable
internal fun rememberDelayedPlaybackWaiting(
    isPlaybackWaiting: Boolean,
    delayMillis: Long = PLAYBACK_WAITING_VISUAL_DELAY_MS
): Boolean {
    if (delayMillis <= 0) return isPlaybackWaiting
    var showWaiting by remember { mutableStateOf(false) }

    LaunchedEffect(isPlaybackWaiting, delayMillis) {
        if (!isPlaybackWaiting) {
            showWaiting = false
            return@LaunchedEffect
        }

        // 短缓冲先别闪等待圈，超过 1 秒再显示会更稳
        showWaiting = false
        delay(delayMillis.milliseconds)
        showWaiting = true
    }

    return showWaiting
}

internal fun resolvePlaybackControlContentDescription(
    isPlaying: Boolean,
    isPlaybackWaiting: Boolean,
    playContentDescription: String,
    pauseContentDescription: String,
    waitingContentDescription: String,
    isAudioRouteMuted: Boolean = false,
    restoreVolumeContentDescription: String = playContentDescription
): String {
    return when {
        isAudioRouteMuted -> restoreVolumeContentDescription
        isPlaybackWaiting -> waitingContentDescription
        isPlaying -> pauseContentDescription
        else -> playContentDescription
    }
}

internal fun resolvePlaybackWaiting(
    playbackRequested: Boolean,
    isPlaying: Boolean,
    usbPlaybackPreparing: Boolean,
    lanPreparing: Boolean = false
): Boolean {
    return lanPreparing || (playbackRequested && (!isPlaying || usbPlaybackPreparing))
}
