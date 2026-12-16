package moe.ouom.neriplayer.core.player.playback.attempt

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 切换候选地址时需要的播放器状态与动作；每次调用都现读 */
internal interface PlaybackCandidateFailoverPort {
    fun mainScope(): CoroutineScope
    fun player(): Player
    fun displayedPositionMs(): Long
    fun resumePlaybackRequested(): Boolean
    fun isListenTogetherActive(): Boolean
    fun isUrlRefreshInFlight(): Boolean
    fun pendingSeekPositionOrNull(): Long?
    fun currentPlaybackCacheKeyForRecovery(): String?

    /** 网易云自动换源的备选视频都失败后，刷新地址重新搜索其余 B 站视频 */
    fun refreshForDeferredBiliAlternates(
        resumePositionMs: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        cacheKeyToInvalidateBeforeResolve: String?,
        failedNeteaseAutoBiliCandidateId: String
    )

    suspend fun applyCandidate(
        candidate: PlaybackUrlCandidate,
        resumePositionMs: Long,
        requestToken: Long,
        staleCacheKey: String?,
        invalidateCurrentCache: Boolean,
        recoveryReason: String
    )
}

/**
 * 当前曲目候选播放地址的配置、清空与故障切换；看门狗和播放错误处理都从这里换到下一个地址。
 * 配置或清空候选时同时重置起播重试次数、运行期看门狗和起播进度基线
 */
internal class PlaybackCandidateFailover(
    private val attempt: PlaybackAttemptOwner,
    private val startupWatchdog: PlaybackStartupWatchdog,
    private val runtimeWatchdog: PlaybackRuntimeWatchdog,
    private val port: PlaybackCandidateFailoverPort
) {
    fun configure(
        result: SongUrlResult.Success,
        resumePositionMs: Long,
        commandSource: PlaybackCommandSource,
        resetRecoveryAttempts: Boolean = true
    ) {
        attempt.installCandidates(result.playbackCandidates(), resumePositionMs, commandSource)
        if (resetRecoveryAttempts) {
            startupWatchdog.resetRecoveryAttempts()
            runtimeWatchdog.reset(reason = "playback_candidates_configured")
        }
        attempt.resetProgressBaseline(attempt.resumePositionMs)
    }

    fun clear() {
        attempt.clearCandidates()
        startupWatchdog.resetRecoveryAttempts()
        runtimeWatchdog.reset(reason = "playback_candidates_cleared")
        attempt.resetProgressBaseline(0L)
    }

    fun trySwitchToNext(
        reason: String,
        invalidateCurrentCache: Boolean,
        expectedRequestToken: Long = attempt.requestToken
    ): Boolean {
        if (expectedRequestToken != attempt.requestToken) return false
        val nextIndex = attempt.activeUrlIndex + 1
        val candidate = attempt.candidates.getOrNull(nextIndex)
            ?: return tryRefreshDeferredBiliAlternates(reason, invalidateCurrentCache)

        val staleCacheKey = port.currentPlaybackCacheKeyForRecovery()
        val resumePositionMs = port.player().currentPosition.coerceAtLeast(0L)
        attempt.selectCandidate(nextIndex, resumePositionMs)
        NPLogger.w(
            "NERI-PlayerManager",
            "switch playback candidate: reason=$reason, index=$nextIndex/${attempt.candidates.size}, " +
                "token=$expectedRequestToken, resumePositionMs=$resumePositionMs, url=${playbackLogReference(candidate.url)}"
        )
        port.mainScope().launch {
            port.applyCandidate(
                candidate = candidate,
                resumePositionMs = resumePositionMs,
                requestToken = expectedRequestToken,
                staleCacheKey = staleCacheKey,
                invalidateCurrentCache = invalidateCurrentCache,
                recoveryReason = reason
            )
        }
        return true
    }

    private fun tryRefreshDeferredBiliAlternates(
        reason: String,
        invalidateCurrentCache: Boolean
    ): Boolean {
        val failedMatch = attempt.currentCandidate()?.deferredNeteaseAutoBiliCandidateId ?: return false
        if (!port.resumePlaybackRequested() || port.isListenTogetherActive()) return false
        if (port.isUrlRefreshInFlight()) return true
        val position = port.pendingSeekPositionOrNull()
            ?: maxOf(port.player().currentPosition, port.displayedPositionMs()).coerceAtLeast(0L)
        port.refreshForDeferredBiliAlternates(
            resumePositionMs = position,
            reason = "${reason}_bili_alternates",
            commandSource = attempt.commandSource,
            cacheKeyToInvalidateBeforeResolve = if (invalidateCurrentCache) {
                port.currentPlaybackCacheKeyForRecovery()
            } else null,
            failedNeteaseAutoBiliCandidateId = failedMatch
        )
        return true
    }
}
