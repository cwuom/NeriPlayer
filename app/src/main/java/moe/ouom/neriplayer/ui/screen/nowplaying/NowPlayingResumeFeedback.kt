package moe.ouom.neriplayer.ui.screen.nowplaying

import android.os.SystemClock
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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

/** 定下从哪接以后，这么久还没放起来就不说了。网慢时要等一会儿；停着放了很久再打开播放页也走这里 */
internal const val RESUME_NOTICE_LIFETIME_MS = 30_000L

/**
 * 没从头放、而是接着上次的位置放时说一声，想从头听点一下就行。
 *
 * 真的放起来了才说，每次接上只提示一回。换了歌提示马上收走，免得按钮把另一首跳回开头
 */
@Composable
internal fun NowPlayingResumeFeedback(
    snackbarHostState: SnackbarHostState,
    resumedPlayback: StateFlow<ResumedPlayback?> = PlayerManager.resumedPlaybackFlow,
    nowMs: () -> Long = SystemClock::elapsedRealtime
) {
    val source = LocalNowPlayingPlaybackSource.current
    val resources = LocalResources.current
    LaunchedEffect(source, resumedPlayback, snackbarHostState, resources) {
        if (!source.secondaryActionsEnabled) return@LaunchedEffect
        resumedPlayback.combine(source.currentSongFlow) { resumed, song ->
            resumed?.takeIf { song?.sameIdentityAs(it.song) == true }
        }.distinctUntilChanged().collectLatest { resumed ->
            if (resumed == null || !source.playsOnFrom(resumed, nowMs()) || !resumed.announceOnce()) return@collectLatest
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

/** 进度条在加载时就先跳到了那里，再往前走才是真的放起来了 */
private suspend fun NowPlayingPlaybackSource.playsOnFrom(resumed: ResumedPlayback, nowMs: Long): Boolean =
    withTimeoutOrNull(resumed.decidedAtMs + RESUME_NOTICE_LIFETIME_MS - nowMs) {
        playbackPositionFlow.first { it - resumed.positionMs in 1L..RESUME_NOTICE_WINDOW_MS }
    } != null
