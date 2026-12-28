package moe.ouom.neriplayer.core.player.playback.start.stage

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner

/** 后台那一段：找地址，再按结果播放或收尾。真的放起来以后才由播放进度来放开唤醒锁 */
internal class PlaybackStartRun(
    private val runtimeSession: PlayerRuntimeSession,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val resolution: PlaybackSourceResolution,
    private val unplayable: UnplayableSongHandling,
    private val resolvedStart: ResolvedMediaStart,
) {
    /** 投送时先问完再去取地址，不让放就跳到下一首 */
    suspend fun mayCast(request: PlaybackStartRequest): Boolean =
        resolution.mayCast(request).also { allowed -> if (!allowed) unplayable.skipRefused(request) }

    fun launch(request: PlaybackStartRequest) {
        playbackAttempt.attachPlayJob(runtimeSession.ioScope.launch {
            var started = false
            try {
                resolveAndStart(request, this) { started = true }
            } finally {
                settleWakeLock(request.requestToken, started)
            }
        })
    }

    private suspend fun resolveAndStart(request: PlaybackStartRequest, scope: CoroutineScope, onPlaybackStarted: () -> Unit) {
        when (val outcome = resolution.resolve(request, scope)) {
            is PlaybackSourceOutcome.Playable -> resolvedStart.start(request, outcome.media, scope, onPlaybackStarted)
            is PlaybackSourceOutcome.Unplayable -> unplayable.handle(request, outcome)
            is PlaybackSourceOutcome.Refused -> unplayable.skipRefused(request, outcome.limit)
            is PlaybackSourceOutcome.Stopped -> unplayable.stopAt(request, outcome.media)
            PlaybackSourceOutcome.Outdated -> Unit
        }
    }

    private fun settleWakeLock(requestToken: Long, started: Boolean) {
        if (started && requestToken == playbackAttempt.requestToken && playbackResume.resumeRequested) {
            NPLogger.d("NERI-PlaybackWakeLock", "keep transition wake lock until position advances: token=$requestToken")
        } else {
            PlaybackTransitionWakeLock.release(requestToken, "play_request_finished")
        }
    }
}
