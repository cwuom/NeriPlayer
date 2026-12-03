@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_MAX_RECOVERY_ATTEMPTS
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_POLL_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.policy.progress.PlaybackRuntimeStallPolicy
import moe.ouom.neriplayer.core.player.policy.progress.RuntimePlaybackStallAction
import kotlin.time.Duration.Companion.milliseconds

/** 测试保存和恢复全局单例时使用的完整快照 */
internal data class PlaybackRuntimeWatchdogSnapshot(
    val job: Job?,
    val token: Long,
    val recoveryAttempts: Int,
    val lastProgressPositionMs: Long,
    val lastProgressAtElapsedRealtimeMs: Long
)

/**
 * 起播成功后的运行期卡顿看门狗：按固定间隔轮询播放位置，位置停住超时后依次软重启、切换候选地址、刷新地址，
 * 重试用尽则提示并安全暂停。[token] 让已被取消或替换的轮询协程在下一次醒来时自行退出
 */
internal class PlaybackRuntimeWatchdog(
    private val port: PlaybackRuntimeWatchdogPort,
    private val attempt: PlaybackAttemptOwner,
    private val nowElapsedMs: () -> Long
) {
    private var job: Job? = null

    @Volatile
    private var token = 0L
    private var recoveryAttempts = 0
    private var lastProgressPositionMs = 0L
    private var lastProgressAtElapsedRealtimeMs = 0L

    private val player: Player
        get() = port.player()

    fun isRunning(): Boolean = job?.isActive == true

    fun reset(reason: String) {
        if (job?.isActive == true) {
            NPLogger.d(
                "NERI-PlaybackWatchdog",
                "cancel runtime playback watchdog: reason=$reason"
            )
        }
        token += 1L
        job?.cancel()
        job = null
        recoveryAttempts = 0
        lastProgressPositionMs = 0L
        lastProgressAtElapsedRealtimeMs = 0L
    }

    fun recordProgress(positionMs: Long) {
        val normalizedPositionMs = positionMs.coerceAtLeast(0L)
        if (
            lastProgressAtElapsedRealtimeMs == 0L ||
            PlaybackRuntimeStallPolicy.hasPositionAdvanced(
                currentPositionMs = normalizedPositionMs,
                lastPositionMs = lastProgressPositionMs
            )
        ) {
            lastProgressPositionMs = normalizedPositionMs
            lastProgressAtElapsedRealtimeMs = nowElapsedMs()
            recoveryAttempts = 0
        }
    }

    /**
     * 为一次恢复动作留出观察窗口，但不把未确认恢复的尝试次数归零
     */
    private fun markRecoveryAttempt(positionMs: Long) {
        lastProgressPositionMs = positionMs.coerceAtLeast(0L)
        lastProgressAtElapsedRealtimeMs = nowElapsedMs()
    }

    fun schedule(reason: String) {
        if (!shouldWatch()) return
        if (job?.isActive == true) return
        if (lastProgressAtElapsedRealtimeMs == 0L) {
            recordProgress(player.currentPosition)
        }

        val requestToken = attempt.requestToken
        val watchdogToken = token + 1L
        token = watchdogToken
        val refill = PlaybackBufferingProgress(nowElapsedMs)
        refill.observe(player.playbackState, port.bufferedDurationMs(), attempt.positionGeneration)
        job = port.mainScope().launch {
            try {
                while (isActive) {
                    delay(PLAYBACK_RUNTIME_STALL_POLL_INTERVAL_MS.milliseconds)
                    if (watchdogToken != token) return@launch
                    if (requestToken != attempt.requestToken) return@launch
                    if (!shouldWatch()) return@launch
                    if (!pollOnce(requestToken, reason, refill)) return@launch
                }
            } finally {
                if (watchdogToken == token) {
                    job = null
                }
            }
        }
        NPLogger.d(
            "NERI-PlaybackWatchdog",
            "schedule runtime playback watchdog: reason=$reason, token=$requestToken, " +
                "positionMs=$lastProgressPositionMs"
        )
    }

    /** 返回 false 表示重试已经用尽，轮询结束 */
    private fun pollOnce(
        requestToken: Long,
        reason: String,
        refill: PlaybackBufferingProgress
    ): Boolean {
        val bufferedMs = port.bufferedDurationMs()
        refill.observe(player.playbackState, bufferedMs, attempt.positionGeneration)
        val positionMs = player.currentPositionMsOr(lastProgressPositionMs)
        if (
            PlaybackRuntimeStallPolicy.hasPositionAdvanced(
                currentPositionMs = positionMs,
                lastPositionMs = lastProgressPositionMs
            )
        ) {
            recordProgress(positionMs)
            return true
        }

        // 上游回填可以延后恢复，只有播放位置前进才能清零重试次数
        val elapsedSinceProgressMs = nowElapsedMs() -
            maxOf(lastProgressAtElapsedRealtimeMs, refill.lastGrowthAtMs)
        when (decideStallAction(bufferedMs, elapsedSinceProgressMs)) {
            RuntimePlaybackStallAction.WAIT,
            RuntimePlaybackStallAction.IGNORE -> Unit
            RuntimePlaybackStallAction.RECOVER -> {
                recoverStall(
                    requestToken = requestToken,
                    reason = reason,
                    positionMs = positionMs,
                    elapsedSinceProgressMs = elapsedSinceProgressMs
                )
            }
            RuntimePlaybackStallAction.EXHAUSTED -> {
                reportExhausted(
                    requestToken = requestToken,
                    positionMs = positionMs,
                    elapsedSinceProgressMs = elapsedSinceProgressMs
                )
                return false
            }
        }
        return true
    }

    private fun decideStallAction(
        bufferedMs: Long,
        elapsedSinceProgressMs: Long
    ): RuntimePlaybackStallAction = PlaybackRuntimeStallPolicy.decide(
        initialized = port.isInitialized(),
        pendingMediaLoad = attempt.isPendingMediaLoadActive(),
        hasMediaItem = player.currentMediaItem != null,
        resumePlaybackRequested = port.resumePlaybackRequested(),
        playWhenReady = player.playWhenReady,
        isPlaying = player.isPlaying,
        playbackState = player.playbackState,
        bufferedDurationMs = bufferedMs,
        playbackSuppressionReason = player.playbackSuppressionReason,
        audioRouteMuteSuppressed = port.isAudioRouteMuteSuppressed(),
        pendingPause = port.isPendingPauseActive(),
        progressAdvanceReported = attempt.progressAdvanceReported,
        elapsedSinceProgressMs = elapsedSinceProgressMs,
        recoveryAttempts = recoveryAttempts,
        maxRecoveryAttempts = PLAYBACK_RUNTIME_STALL_MAX_RECOVERY_ATTEMPTS,
        timeoutMs = PLAYBACK_RUNTIME_STALL_TIMEOUT_MS
    )

    private fun shouldWatch(): Boolean {
        if (!hasWatchablePlaybackSession()) return false
        if (port.isUrlRefreshInFlight()) return false
        return isPlaybackExpectedToAdvance()
    }

    private fun hasWatchablePlaybackSession(): Boolean {
        if (!port.isInitialized() || !port.isPlayerInitialized() || attempt.isPendingMediaLoadActive()) return false
        if (port.isCastingActive()) return false
        return port.currentSong() != null && player.currentMediaItem != null
    }

    private fun isPlaybackExpectedToAdvance(): Boolean {
        if (!port.resumePlaybackRequested() || !player.playWhenReady) return false
        if (!attempt.progressAdvanceReported) return false
        return player.playbackState == Player.STATE_READY ||
            player.playbackState == Player.STATE_BUFFERING
    }

    private fun recoverStall(
        requestToken: Long,
        reason: String,
        positionMs: Long,
        elapsedSinceProgressMs: Long
    ) {
        if (requestToken != attempt.requestToken || !shouldWatch()) return
        recoveryAttempts += 1
        val attemptNumber = recoveryAttempts
        markRecoveryAttempt(positionMs)
        logStall(reason, attemptNumber, elapsedSinceProgressMs, positionMs, requestToken)

        if (attemptNumber == 1) {
            softRestart()
            return
        }

        if (
            port.switchToNextPlaybackCandidate(
                reason = "runtime_stall",
                invalidateCurrentCache = false,
                expectedRequestToken = requestToken
            )
        ) {
            return
        }

        refreshUrlOrKeepQueue(positionMs)
    }

    private fun logStall(
        reason: String,
        attemptNumber: Int,
        elapsedSinceProgressMs: Long,
        positionMs: Long,
        requestToken: Long
    ) {
        NPLogger.w(
            "NERI-PlaybackWatchdog",
            "runtime playback stall: source=$reason, attempt=$attemptNumber, " +
                "elapsedMs=$elapsedSinceProgressMs, state=${playbackStateName(player.playbackState)}, " +
                "isPlaying=${player.isPlaying}, playWhenReady=${player.playWhenReady}, " +
                "suppression=${player.playbackSuppressionReason}, positionMs=$positionMs, " +
                "bufferedMs=${runCatching { player.totalBufferedDuration }.getOrDefault(0L)}, " +
                "requestToken=$requestToken"
        )
    }

    private fun softRestart() {
        runCatching {
            port.applyAudioFocusPolicyOnMainThread()
            player.playWhenReady = true
            player.play()
        }.onFailure { error ->
            NPLogger.w(
                "NERI-PlaybackWatchdog",
                "runtime playback soft restart failed",
                error
            )
        }
    }

    private fun refreshUrlOrKeepQueue(positionMs: Long) {
        val song = port.currentSong()
        if (song != null && !port.isLocalSong(song)) {
            port.refreshUrlForStallRecovery(
                resumePositionMs = positionMs,
                reason = "runtime_stall_${playbackStateName(player.playbackState)}",
                commandSource = attempt.commandSource
            )
            return
        }

        NPLogger.w(
            "NERI-PlaybackWatchdog",
            "runtime playback stall has no alternate source: keep queue and expose retry"
        )
    }

    private fun reportExhausted(
        requestToken: Long,
        positionMs: Long,
        elapsedSinceProgressMs: Long
    ) {
        if (requestToken != attempt.requestToken) return
        NPLogger.e(
            "NERI-PlaybackWatchdog",
            "runtime playback recovery exhausted: attempts=$recoveryAttempts, " +
                "elapsedMs=$elapsedSinceProgressMs, state=${playbackStateName(player.playbackState)}, " +
                "positionMs=$positionMs, mediaId=${player.currentMediaItem?.mediaId}"
        )
        reset(reason = "recovery_exhausted")
        port.releaseTransitionWakeLock(requestToken, "runtime_stall_exhausted")
        if (port.holdPlaybackForNetworkIfOffline("runtime_stall_exhausted")) return
        port.postPlaybackFailedError("RUNTIME_STALL")
        port.pauseForSafety(debugReason = "runtime_stall_exhausted")
    }

    fun snapshotForTest(): PlaybackRuntimeWatchdogSnapshot = PlaybackRuntimeWatchdogSnapshot(
        job = job,
        token = token,
        recoveryAttempts = recoveryAttempts,
        lastProgressPositionMs = lastProgressPositionMs,
        lastProgressAtElapsedRealtimeMs = lastProgressAtElapsedRealtimeMs
    )

    /** 只写与当前值不同的字段，测试改一个字段时不会顺带覆盖轮询协程刚写入的其他字段 */
    fun restoreForTest(snapshot: PlaybackRuntimeWatchdogSnapshot) {
        val current = snapshotForTest()
        if (snapshot.job !== current.job) job = snapshot.job
        if (snapshot.token != current.token) token = snapshot.token
        if (snapshot.recoveryAttempts != current.recoveryAttempts) recoveryAttempts = snapshot.recoveryAttempts
        if (snapshot.lastProgressPositionMs != current.lastProgressPositionMs) {
            lastProgressPositionMs = snapshot.lastProgressPositionMs
        }
        if (snapshot.lastProgressAtElapsedRealtimeMs != current.lastProgressAtElapsedRealtimeMs) {
            lastProgressAtElapsedRealtimeMs = snapshot.lastProgressAtElapsedRealtimeMs
        }
    }

    fun overrideForTest(transform: PlaybackRuntimeWatchdogSnapshot.() -> PlaybackRuntimeWatchdogSnapshot) {
        restoreForTest(snapshotForTest().transform())
    }
}
