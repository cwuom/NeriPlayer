@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.STARTUP_STALL_BUFFERING_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_BUFFERING_GRACE_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_LOCAL_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_MAX_RECOVERY_ATTEMPTS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_POSITION_TOLERANCE_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_READY_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_REMOTE_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_USB_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_YOUTUBE_DEEP_SEEK_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_YOUTUBE_TIMEOUT_MS
import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_POLL_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.hasPlaybackProgressAdvancedSinceBaseline
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.refresh.YOUTUBE_STABLE_RECOVERY_QUALITY
import moe.ouom.neriplayer.core.player.url.cache.offlineCacheKeyFromUrl
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import kotlin.time.Duration.Companion.milliseconds

internal fun shouldInvalidateOfflineCacheForStartupStall(
    recoveryAttempt: Int,
    currentUrl: String?
): Boolean {
    return recoveryAttempt == 1 &&
        offlineCacheKeyFromUrl(currentUrl) != null
}

internal fun shouldRecoverFromEarlyStartupStall(
    playbackState: Int,
    playWhenReady: Boolean,
    advancedMs: Long,
    bufferedDurationMs: Long
): Boolean {
    if (!playWhenReady || advancedMs > STARTUP_STALL_POSITION_TOLERANCE_MS) {
        return false
    }
    return when (playbackState) {
        Player.STATE_READY -> true
        Player.STATE_BUFFERING ->
            bufferedDurationMs < STARTUP_STALL_BUFFERING_GRACE_MS
        else -> false
    }
}

internal fun shouldTryAudioOffloadStallFallback(
    offloadEnabled: Boolean,
    playbackState: Int,
    positionMs: Long,
    alreadyTried: Boolean,
    confirmed: Boolean = false
): Boolean {
    if (!offloadEnabled || alreadyTried) return false
    if (confirmed && playbackState == Player.STATE_READY) return true
    return playbackState == Player.STATE_BUFFERING &&
        positionMs <= STARTUP_STALL_POSITION_TOLERANCE_MS
}

internal fun shouldInvalidateStalePlaybackCache(
    invalidateCurrentCache: Boolean,
    staleCacheKey: String?,
    nextCacheKey: String
): Boolean {
    return invalidateCurrentCache &&
        !staleCacheKey.isNullOrBlank() &&
        staleCacheKey != nextCacheKey
}

/** 测试保存和恢复全局单例时使用的完整快照 */
internal data class PlaybackStartupWatchdogSnapshot(
    val job: Job?,
    val token: Long,
    val recoveryAttempts: Int,
    val confirmedOffloadRetry: Long?
)

/**
 * 起播看门狗：从装载媒体到播放位置第一次前进之间，缓冲停止增长且位置不动就按顺序恢复，
 * 确认卸载故障时先换回 PCM，再依次尝试修复离线缓存、恢复输出、换候选地址和刷新地址
 */
internal class PlaybackStartupWatchdog(
    private val port: PlaybackStartupWatchdogPort,
    private val attempt: PlaybackAttemptOwner,
    private val runtimeWatchdog: PlaybackRuntimeWatchdog,
    private val nowElapsedMs: () -> Long
) {
    private var job: Job? = null

    @Volatile
    private var token = 0L
    private var confirmedOffloadRetry: Long? = null

    var recoveryAttempts = 0
        private set

    private val player: Player
        get() = port.player()

    fun isRunning(): Boolean = job?.isActive == true

    fun resetRecoveryAttempts() {
        recoveryAttempts = 0
    }

    fun schedule(reason: String) {
        if (!shouldWatch()) return
        val timeoutMs = timeoutMs()
        val requestToken = attempt.requestToken
        val watchdogToken = token + 1L
        token = watchdogToken
        job?.cancel()
        val startPositionMs = player.currentPositionMsOr(
            port.displayedPositionMs().coerceAtLeast(0L)
        )
        val startedAtMs = nowElapsedMs()
        val earlyTimeoutMs = earlyTimeoutMs(timeoutMs)
        val refill = PlaybackBufferingProgress(nowElapsedMs)
        refill.observe(player.playbackState, port.bufferedDurationMs(), attempt.positionGeneration)
        val stillWatching = {
            token == watchdogToken && attempt.requestToken == requestToken &&
                shouldWatch()
        }

        job = port.mainScope().launch {
            var quietMs = 0L
            if (earlyTimeoutMs in 1 until timeoutMs) {
                quietMs = awaitBufferQuiet(earlyTimeoutMs, quietMs, refill, stillWatching) ?: return@launch
                if (isEarlyPlaybackStalled(startPositionMs)) {
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "playback startup early stall: reason=$reason, elapsedMs=${nowElapsedMs() - startedAtMs}, " +
                            "state=${playbackStateName(player.playbackState)}, positionMs=${player.currentPosition.coerceAtLeast(0L)}, " +
                            "usb=${port.isUsbExclusivePlaybackEnabled()}, native=${port.usbNativeState().source}/" +
                            "${port.usbNativeState().streaming}, attempts=$recoveryAttempts"
                    )
                    recoverStall(requestToken)
                    return@launch
                }
            }
            awaitBufferQuiet(timeoutMs, quietMs, refill, stillWatching) ?: return@launch
            if (!isPlaybackStalled(startPositionMs)) return@launch

            NPLogger.w(
                "NERI-PlayerManager",
                "playback startup stalled: reason=$reason, elapsedMs=${nowElapsedMs() - startedAtMs}, " +
                    "state=${playbackStateName(player.playbackState)}, positionMs=${player.currentPosition.coerceAtLeast(0L)}, " +
                    "urlIndex=${attempt.activeUrlIndex}/${attempt.candidates.size}, " +
                    "expeditedYoutubeSeek=${port.isExpeditedYouTubeSeekRecoveryPending()}, " +
                    "attempts=$recoveryAttempts"
            )
            recoverStall(requestToken)
        }
    }

    private suspend fun awaitBufferQuiet(
        thresholdMs: Long,
        initialQuietMs: Long,
        refill: PlaybackBufferingProgress,
        stillWatching: () -> Boolean
    ): Long? {
        var quietMs = initialQuietMs
        while (quietMs < thresholdMs) {
            val pollMs = minOf(PLAYBACK_RUNTIME_STALL_POLL_INTERVAL_MS, thresholdMs - quietMs)
            val beforePollMs = nowElapsedMs()
            delay(pollMs.milliseconds)
            if (!stillWatching()) return null
            val growing = refill.observe(player.playbackState, port.bufferedDurationMs(), attempt.positionGeneration)
            // USB 输出和 YouTube 深度跳转有自己的限时恢复路径
            quietMs = if (growing && !port.isUsbExclusivePlaybackEnabled() && !port.isExpeditedYouTubeSeekRecoveryPending()) {
                0L
            } else {
                quietMs + maxOf(pollMs, nowElapsedMs() - beforePollMs)
            }
        }
        return quietMs
    }

    fun cancel(reason: String) {
        if (job?.isActive == true) {
            NPLogger.d("NERI-PlayerManager", "cancel playback startup watchdog: reason=$reason")
        }
        token += 1L
        job?.cancel()
        job = null
    }

    private fun shouldWatch(): Boolean {
        if (attempt.progressAdvanceReported) return false
        if (!port.isInitialized() || !port.resumePlaybackRequested() || attempt.isPendingMediaLoadActive()) return false
        if (!port.isPlayerInitialized()) return false
        return isStartingCurrentSong()
    }

    private fun isStartingCurrentSong(): Boolean {
        if (player.currentMediaItem == null || !player.playWhenReady) return false
        if (port.currentSong() == null || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
        return player.playbackState == Player.STATE_BUFFERING ||
            player.playbackState == Player.STATE_READY
    }

    private fun timeoutMs(): Long {
        val song = port.currentSong() ?: return STARTUP_STALL_REMOTE_TIMEOUT_MS
        if (port.isLocalSong(song)) return STARTUP_STALL_LOCAL_TIMEOUT_MS
        if (port.isYouTubeMusicTrack(song)) {
            return if (
                port.isExpeditedYouTubeSeekRecoveryPending() && port.pendingSeekPositionOrNull() != null
            ) {
                STARTUP_STALL_YOUTUBE_DEEP_SEEK_TIMEOUT_MS
            } else {
                STARTUP_STALL_YOUTUBE_TIMEOUT_MS
            }
        }
        return STARTUP_STALL_REMOTE_TIMEOUT_MS
    }

    private fun earlyTimeoutMs(timeoutMs: Long): Long {
        val earlyTimeoutMs = when {
            port.isUsbExclusivePlaybackEnabled() -> STARTUP_STALL_USB_EARLY_TIMEOUT_MS
            player.playbackState == Player.STATE_BUFFERING ->
                STARTUP_STALL_BUFFERING_EARLY_TIMEOUT_MS
            else -> STARTUP_STALL_READY_EARLY_TIMEOUT_MS
        }
        return earlyTimeoutMs.coerceAtMost(timeoutMs)
    }

    private fun isEarlyPlaybackStalled(startPositionMs: Long): Boolean {
        if (!shouldWatch()) return false
        val currentPositionMs = player.currentPosition.coerceAtLeast(0L)
        val advancedMs = currentPositionMs - startPositionMs.coerceAtLeast(0L)
        if (advancedMs > STARTUP_STALL_POSITION_TOLERANCE_MS) return false
        if (port.isUsbExclusivePlaybackEnabled() && isUsbOutputPathActive()) return true
        return shouldRecoverFromEarlyStartupStall(
            playbackState = player.playbackState,
            playWhenReady = player.playWhenReady,
            advancedMs = advancedMs,
            bufferedDurationMs = port.bufferedDurationMs()
        )
    }

    private fun isUsbOutputPathActive(): Boolean {
        if (!port.isUsbExclusivePlaybackEnabled()) return false
        val nativeState = port.usbNativeState()
        val pathState = port.usbAudioPathState()
        val nativePathSelected = isNativeUsbPathSelected(nativeState, pathState)
        val hasNativeWork = hasPendingNativeUsbWork(nativeState)
        return nativePathSelected && hasNativeWork
    }

    private fun isNativeUsbPathSelected(
        nativeState: UsbExclusiveNativeState,
        pathState: UsbExclusiveAudioPathState
    ): Boolean {
        val requestedNative = pathState.requestedPath == UsbExclusiveAudioPathState.REQUESTED_NATIVE_USB
        val effectiveNative = pathState.effectivePath == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB
        val playerNativeSession = nativeState.source == "player_pcm" && nativeState.opened
        return requestedNative || effectiveNative || playerNativeSession
    }

    private fun hasPendingNativeUsbWork(nativeState: UsbExclusiveNativeState): Boolean =
        nativeState.streaming ||
            nativeState.queuedAudioFrames > 0L ||
            nativeState.pcmLevelBytes > 0L

    private fun isPlaybackStalled(startPositionMs: Long): Boolean {
        if (!shouldWatch()) return false
        val currentPositionMs = player.currentPosition.coerceAtLeast(0L)
        val advancedMs = currentPositionMs - startPositionMs.coerceAtLeast(0L)
        return advancedMs <= STARTUP_STALL_POSITION_TOLERANCE_MS
    }

    private fun recoverStall(requestToken: Long) {
        if (requestToken != attempt.requestToken) return
        if (tryRecoverInPlace(requestToken)) return

        if (recoveryAttempts > STARTUP_STALL_MAX_RECOVERY_ATTEMPTS) {
            attempt.recordPlayFailure()
            port.advanceAfterPlaybackFailure(source = "startup_stall")
            return
        }

        if (
            port.switchToNextPlaybackCandidate(
                reason = "startup_stall",
                invalidateCurrentCache = false,
                expectedRequestToken = requestToken
            )
        ) {
            return
        }

        if (tryRefreshRemoteUrl()) return

        attempt.recordPlayFailure()
        port.advanceAfterPlaybackFailure(source = "startup_stall")
    }

    private fun tryRecoverInPlace(requestToken: Long): Boolean {
        // 已确认的卸载音轨先退回 PCM，尚无音轨时保留原有的起播兜底
        val offloaded = port.offloadedPlayback()
        if (offloaded == true && tryDisableAudioOffload(requestToken, confirmed = true)) return true
        // 已确认的输出故障独立重试一次，不能占用离线缓存的首次修复机会
        recoveryAttempts += 1
        return tryInvalidateOfflineCache() ||
            tryRecoverUsbExclusive(requestToken) ||
            tryRestartSystemFallbackSink(requestToken) ||
            (offloaded == null && tryDisableAudioOffload(requestToken, confirmed = false))
    }

    private fun tryInvalidateOfflineCache(): Boolean {
        val offlineCacheKey = offlineCacheKeyFromUrl(port.currentMediaUrl())
        if (
            offlineCacheKey == null ||
            !shouldInvalidateOfflineCacheForStartupStall(
                recoveryAttempt = recoveryAttempts,
                currentUrl = port.currentMediaUrl()
            )
        ) {
            return false
        }
        val song = port.currentSong()
        if (song == null || port.isLocalSong(song)) return false
        val resumePositionMs = player.currentPosition.coerceAtLeast(0L)
        port.refreshUrlForStallRecovery(
            resumePositionMs = resumePositionMs,
            reason = "startup_stall_offline_cache",
            commandSource = attempt.commandSource,
            cacheKeyToInvalidateBeforeResolve = offlineCacheKey
        )
        return true
    }

    private fun tryRefreshRemoteUrl(): Boolean {
        val song = port.currentSong()
        if (song == null || port.isLocalSong(song)) return false
        val resumePositionMs = player.currentPosition.coerceAtLeast(0L)
        // 普通刷新救不回来还卡住，多半是这条直链取不动，
        // 机房和被风控的出口上深偏移 range 会被限速，再要直链只会重复超时
        val stallRecoveryStrategy = if (
            recoveryAttempts > 0 && port.isYouTubeMusicTrack(song)
        ) {
            YouTubePlaybackRecoveryStrategy(
                preferredQualityOverride = YOUTUBE_STABLE_RECOVERY_QUALITY,
                requireDirect = false,
                preferM4a = true
            )
        } else {
            null
        }
        port.refreshUrlForStallRecovery(
            resumePositionMs = resumePositionMs,
            reason = "startup_stall_${playbackStateName(player.playbackState)}",
            commandSource = attempt.commandSource,
            youtubeRecoveryStrategy = stallRecoveryStrategy,
            cacheKeyToInvalidateBeforeResolve = null
        )
        return true
    }

    private fun tryRecoverUsbExclusive(requestToken: Long): Boolean {
        if (!port.isUsbExclusivePlaybackEnabled() || port.isMixedPlaybackAllowed()) return false
        if (!port.isPlayerInitialized() || requestToken != attempt.requestToken) return false
        if (recoveryAttempts > STARTUP_STALL_MAX_RECOVERY_ATTEMPTS) return false
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        runtimeWatchdog.reset(reason = "usb_startup_recovery")
        attempt.resetProgressBaseline(positionMs)
        val scheduledRecovery = port.recoverUsbExclusivePlaybackIfUnhealthy(
            reason = "startup_zero_progress",
            forceRecovery = true
        )
        if (!scheduledRecovery) return false
        schedule(reason = "usb_exclusive_startup_recovery")
        return true
    }

    private fun tryRestartSystemFallbackSink(requestToken: Long): Boolean {
        if (port.isUsbExclusivePlaybackEnabled()) return false
        if (!port.isPlayerInitialized()) return false
        if (player.playbackState != Player.STATE_READY || !player.playWhenReady) return false
        if (player.currentMediaItem == null) return false
        if (recoveryAttempts > 1) return false
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        NPLogger.w(
            "NERI-PlayerManager",
            "restart system fallback sink after startup stall: positionMs=$positionMs " +
                "state=${playbackStateName(player.playbackState)}"
        )
        port.mainScope().launch {
            if (requestToken != attempt.requestToken || !shouldWatch()) return@launch
            runCatching {
                player.pause()
                player.playWhenReady = true
                player.play()
            }.onSuccess {
                schedule(reason = "system_fallback_restart")
            }.onFailure { error ->
                NPLogger.w(
                    "NERI-PlayerManager",
                    "restart system fallback sink failed after startup stall",
                    error
                )
            }
        }
        return true
    }

    private fun canRetrySystemOutput(requestToken: Long): Boolean =
        port.isPlayerInitialized() && requestToken == attempt.requestToken &&
            !port.isUsbExclusivePlaybackEnabled() && confirmedOffloadRetry != requestToken

    private fun tryDisableAudioOffload(requestToken: Long, confirmed: Boolean): Boolean {
        if (!canRetrySystemOutput(requestToken)) return false
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val shouldFallback = shouldTryAudioOffloadStallFallback(
            offloadEnabled = port.requiresPcmAudioProcessing() == false,
            playbackState = player.playbackState,
            positionMs = positionMs,
            alreadyTried = port.isAudioOffloadStallFallbackActive(),
            confirmed = confirmed
        )
        if (!shouldFallback) return false
        if (confirmed) confirmedOffloadRetry = requestToken
        port.activateAudioOffloadStallFallback(confirmed)
        NPLogger.w(
            "NERI-PlayerManager",
            "disable audio offload after startup stall: positionMs=$positionMs " +
                "attempts=$recoveryAttempts"
        )
        port.updateAudioOffloadPreferences("startup_stall_offload_fallback")
        val reprepared = runCatching {
            player.stop()
            player.seekTo(player.currentMediaItemIndex, positionMs)
            player.prepare()
            player.playWhenReady = true
        }.onFailure { error ->
            NPLogger.w("NERI-PlayerManager", "re-prepare after audio offload fallback failed", error)
        }.isSuccess
        if (!reprepared) return false
        attempt.resetProgressBaseline(positionMs)
        schedule(reason = "audio_offload_fallback")
        return true
    }

    fun isReadyAtStartUnhealthy(): Boolean {
        if (!port.isPlayerInitialized()) return false
        if (player.playbackState != Player.STATE_READY) return false
        if (!player.playWhenReady || player.isPlaying) return false
        return player.currentPosition.coerceAtLeast(0L) <= STARTUP_STALL_POSITION_TOLERANCE_MS
    }

    fun isPlaybackActuallyAdvancing(currentPositionMs: Long): Boolean {
        if (!port.isPlayerInitialized()) return false
        if (!player.isPlaying) return false
        return hasPlaybackProgressAdvancedSinceBaseline(
            currentPositionMs = currentPositionMs,
            baselinePositionMs = attempt.progressBaselinePositionMs,
            toleranceMs = STARTUP_STALL_POSITION_TOLERANCE_MS
        )
    }

    fun snapshotForTest(): PlaybackStartupWatchdogSnapshot = PlaybackStartupWatchdogSnapshot(
        job = job,
        token = token,
        recoveryAttempts = recoveryAttempts,
        confirmedOffloadRetry = confirmedOffloadRetry
    )

    /** 只写与当前值不同的字段，测试改一个字段时不会顺带覆盖轮询协程刚写入的其他字段 */
    fun restoreForTest(snapshot: PlaybackStartupWatchdogSnapshot) {
        val current = snapshotForTest()
        if (snapshot.job !== current.job) job = snapshot.job
        if (snapshot.token != current.token) token = snapshot.token
        if (snapshot.confirmedOffloadRetry != current.confirmedOffloadRetry) confirmedOffloadRetry = snapshot.confirmedOffloadRetry
        if (snapshot.recoveryAttempts != current.recoveryAttempts) recoveryAttempts = snapshot.recoveryAttempts
    }

    fun overrideForTest(transform: PlaybackStartupWatchdogSnapshot.() -> PlaybackStartupWatchdogSnapshot) {
        restoreForTest(snapshotForTest().transform())
    }
}
