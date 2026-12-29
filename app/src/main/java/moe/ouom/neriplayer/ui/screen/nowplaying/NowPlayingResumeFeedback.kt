package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.progress.ResumedPlayback
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.util.format.formatDuration

/** 接上以后又放了这么久才打开播放页，用户早就听出来了，不用再说 */
internal const val RESUME_NOTICE_WINDOW_MS = 10_000L
private const val RESUME_POSITION_WAIT_MS = 1_000L

/**
 * 没从头放、而是接着上次的位置放时说一声，想从头听点一下就行。
 *
 * 每次接上只提示一回。换了歌提示马上收走，免得按钮把另一首跳回开头
 */
@Composable
internal fun NowPlayingResumeFeedback(
    snackbarHostState: SnackbarHostState,
    resumedPlayback: StateFlow<ResumedPlayback?> = PlayerManager.resumedPlaybackFlow
) {
    val source = LocalNowPlayingPlaybackSource.current
    val resources = LocalResources.current
    LaunchedEffect(source, resumedPlayback, snackbarHostState, resources) {
        if (!source.secondaryActionsEnabled) return@LaunchedEffect
        resumedPlayback.collectLatest { resumed ->
            if (resumed == null || !source.justStarted(resumed) || !resumed.announceOnce()) return@collectLatest
            val answer = snackbarHostState.showNeriSnackbar(
                message = resources.getString(CoreCommonR.string.player_resumed_at, formatDuration(resumed.positionMs)),
                actionLabel = resources.getString(CoreCommonR.string.player_restart),
                duration = SnackbarDuration.Short,
                allowRepeat = true
            )
            if (answer == SnackbarResult.ActionPerformed) source.seekTo(0L)
        }
    }
}

/** 从哪里接是先定下的，进度条稍后才跳过去，等它一下 */
private suspend fun NowPlayingPlaybackSource.justStarted(resumed: ResumedPlayback): Boolean =
    withTimeoutOrNull(RESUME_POSITION_WAIT_MS) {
        combine(currentSongFlow, playbackPositionFlow) { song, positionMs ->
            song?.sameIdentityAs(resumed.song) == true && positionMs - resumed.positionMs in 0L..RESUME_NOTICE_WINDOW_MS
        }.first { it }
    } == true
