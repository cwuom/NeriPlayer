package moe.ouom.neriplayer.core.player.dlna.session

import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState

/**
 * Pure DLNA transport state & track-end decision helper.
 * Distinguishes natural track completion from user-initiated pause/stop,
 * buffering transitions, and out-of-order generation events.
 */
object DlnaCastStateMachine {

    private const val MAX_SLEEP_POLL_PROJECTION_MS = 4L * 60L * 60L * 1000L
    private const val STARTUP_STOPPED_GRACE_POLLS = 8
    private const val STARTUP_STOPPED_GRACE_MS = 12_000L
    internal const val TRACK_END_REWIND_CEILING_MS = 2_000L

    // 部分渲染器（小米/小爱等）整首播完仍报 PLAYING，并把 RelTime 从曲尾直接拉回 00:00 重播同一 URI。
    private const val PLAYING_REWIND_CEILING_MS = 2_000L
    private const val PLAYING_REWIND_TAIL_LONG_MS = 6_000L
    private const val PLAYING_REWIND_TAIL_SHORT_MS = 2_500L
    private const val UNKNOWN_DURATION_REWIND_SOURCE_MS = 12_000L
    // 至少连续两次有效回绕采样才判定曲末：gapless 渲染器切到 NextURI 时可能先归零 RelTime、下一轮才更新 TrackURI
    private const val PLAYING_REWIND_CONFIRM_POLLS = 2
    // 第二次确认采样允许相对候选位置正常前进的最大跨度（轮询 1s + 串行 SOAP 往返后可能已到 2~3s）
    private const val PLAYING_REWIND_CONFIRM_MAX_ADVANCE_MS = 10_000L

    data class PollObservation(
        val previousState: DlnaTransportState,
        val currentState: DlnaTransportState,
        val positionMs: Long,
        val durationMs: Long,
        val userPausedOrStopped: Boolean,
        val generationId: Long,
        val activeGenerationId: Long,
        val hasStartedPlayingInGeneration: Boolean,
        val consecutiveStoppedPolls: Int,
        val lastPlayingPositionMs: Long = 0L,
        val consecutiveEndPausedPolls: Int = 0,
        val elapsedSinceLastPlayingPollMs: Long = 0L,
        val playCommandSentInGeneration: Boolean = false,
        val playCommandStartPositionMs: Long = 0L,
        val elapsedSincePlayCommandMs: Long = 0L,
        val trackUri: String? = null,
        val lastPlayingTrackUri: String? = null,
        val consecutivePlayingRewindPolls: Int = 0,
        // 首次回绕采样（片头窗口内）的位置；-1 表示尚无候选，后续确认采样允许相对它正常前进
        val playingRewindCandidatePositionMs: Long = -1L,
        // RelTime 是否来自渲染器的真实上报；NOT_IMPLEMENTED/NONE/缺字段被解析成 0 时为 false
        val positionSampleValid: Boolean = true,
        // 该渲染器此前已被确认会在曲尾重播同一首，一次有效回绕即可判定曲末
        val rendererReplaysAtEof: Boolean = false
    )

    sealed class PollDecision {
        data object KeepPolling : PollDecision()
        data class SyncPlayback(
            val isPlaying: Boolean,
            val positionMs: Long,
            val durationMs: Long,
            val markStartedPlaying: Boolean
        ) : PollDecision()

        data class TrackEnded(val generationId: Long) : PollDecision()
    }

    fun evaluatePoll(obs: PollObservation): PollDecision {
        if (obs.generationId != obs.activeGenerationId || obs.activeGenerationId <= 0L) {
            return PollDecision.KeepPolling
        }

        if (obs.currentState == DlnaTransportState.PLAYING) return evaluatePlayingPoll(obs)

        if (obs.currentState == DlnaTransportState.TRANSITIONING) {
            return PollDecision.KeepPolling
        }

        val projectedPlayingPositionMs = projectPlayingPositionMs(
            lastPlayingPositionMs = obs.lastPlayingPositionMs,
            elapsedSinceLastPlayingPollMs = obs.elapsedSinceLastPlayingPollMs,
            playCommandSentInGeneration = obs.playCommandSentInGeneration,
            playCommandStartPositionMs = obs.playCommandStartPositionMs,
            elapsedSincePlayCommandMs = obs.elapsedSincePlayCommandMs
        )

        if (obs.currentState == DlnaTransportState.PAUSED_PLAYBACK) {
            if (!obs.userPausedOrStopped &&
                (obs.hasStartedPlayingInGeneration || obs.playCommandSentInGeneration) &&
                isPausedAtTrackEnd(
                    positionMs = obs.positionMs,
                    durationMs = obs.durationMs,
                    lastPlayingPositionMs = obs.lastPlayingPositionMs,
                    elapsedSinceLastPlayingPollMs = obs.elapsedSinceLastPlayingPollMs,
                    playCommandSentInGeneration = obs.playCommandSentInGeneration,
                    playCommandStartPositionMs = obs.playCommandStartPositionMs,
                    elapsedSincePlayCommandMs = obs.elapsedSincePlayCommandMs
                )
            ) {
                return if (obs.consecutiveEndPausedPolls >= 2) {
                    PollDecision.TrackEnded(obs.generationId)
                } else {
                    PollDecision.KeepPolling
                }
            }
            if (!obs.userPausedOrStopped && isStartupPauseGraceActive(
                    hasStartedPlayingInGeneration = obs.hasStartedPlayingInGeneration,
                    playCommandSentInGeneration = obs.playCommandSentInGeneration,
                    elapsedSincePlayCommandMs = obs.elapsedSincePlayCommandMs
                )
            ) {
                // 切歌装入 URI 后、渲染器尚未从上一首的 PAUSED_PLAYBACK 切入 PLAYING 时，不能反向覆盖播放意图
                return PollDecision.KeepPolling
            }
            return PollDecision.SyncPlayback(
                isPlaying = false,
                positionMs = obs.positionMs.coerceAtLeast(0L),
                durationMs = obs.durationMs.coerceAtLeast(0L),
                markStartedPlaying = false
            )
        }

        val stoppedLike = obs.currentState == DlnaTransportState.STOPPED ||
            obs.currentState == DlnaTransportState.NO_MEDIA_PRESENT

        if (stoppedLike && !obs.userPausedOrStopped && obs.hasStartedPlayingInGeneration) {
            val tailToleranceMs = if (obs.durationMs > 15_000L) 6_500L else 3_000L
            val endThresholdMs = (obs.durationMs - tailToleranceMs).coerceAtLeast(1_000L)
            val rewoundNearStart = obs.positionMs in 0L..TRACK_END_REWIND_CEILING_MS
            val nearEnd = obs.durationMs > 0L && (
                obs.positionMs >= (obs.durationMs - 4_000L).coerceAtLeast(0L) ||
                    (!rewoundNearStart && obs.lastPlayingPositionMs >= (obs.durationMs - 5_000L).coerceAtLeast(0L)) ||
                    (rewoundNearStart && projectedPlayingPositionMs >= endThresholdMs)
                )
            val midTrackBeforeStop = obs.durationMs > 10_000L &&
                obs.lastPlayingPositionMs > 0L &&
                projectedPlayingPositionMs < endThresholdMs
            // Renderers often reset RelTime to 00:00 or 00:01 upon STOPPED after EOF; boot-clock projection
            // across screen-off Doze/sleep distinguishes natural full-track EOF from mid-track hardware Stop.
            val resetToZeroAfterPlay = !midTrackBeforeStop &&
                rewoundNearStart &&
                (obs.previousState == DlnaTransportState.PLAYING ||
                    projectedPlayingPositionMs >= endThresholdMs ||
                    (obs.durationMs <= 0L && obs.consecutiveStoppedPolls >= 2))
            if (nearEnd || resetToZeroAfterPlay) {
                return PollDecision.TrackEnded(obs.generationId)
            }
        }

        if (stoppedLike && !obs.userPausedOrStopped && !obs.hasStartedPlayingInGeneration) {
            if (!obs.playCommandSentInGeneration) {
                // SetAVTransportURI loaded, Play still in flight — never clobber playback intent to PAUSED
                return PollDecision.KeepPolling
            }
            val endThresholdMs = (obs.durationMs - 5_000L).coerceAtLeast(1_000L)
            if (obs.durationMs > 0L && projectedPlayingPositionMs >= endThresholdMs) {
                // Screen locked immediately after Play and polling stayed frozen across the entire track
                return PollDecision.TrackEnded(obs.generationId)
            }
            if (obs.durationMs <= 0L &&
                obs.elapsedSincePlayCommandMs >= 30_000L &&
                obs.consecutiveStoppedPolls >= 2
            ) {
                return PollDecision.TrackEnded(obs.generationId)
            }
            if (obs.consecutiveStoppedPolls <= STARTUP_STOPPED_GRACE_POLLS &&
                (obs.elapsedSincePlayCommandMs <= 0L || obs.elapsedSincePlayCommandMs < STARTUP_STOPPED_GRACE_MS)
            ) {
                // Renderer is still opening HTTP stream and transitioning STOPPED -> PLAYING
                return PollDecision.KeepPolling
            }
        }

        return PollDecision.SyncPlayback(
            isPlaying = false,
            positionMs = obs.positionMs.coerceAtLeast(0L),
            durationMs = obs.durationMs.coerceAtLeast(0L),
            markStartedPlaying = false
        )
    }

    /**
     * 小爱等渲染器整首播完仍报 PLAYING，把 RelTime 拉回 0 重播同一 URI。
     * 只有“真实上报的时间戳 + 播到过曲尾 + 同一 URI + 连续回绕到片头”才判定曲末，避免误伤用户拖动进度或把无效时间戳当曲末。
     */
    private fun evaluatePlayingPoll(obs: PollObservation): PollDecision {
        if (!obs.userPausedOrStopped &&
            obs.positionSampleValid &&
            (obs.hasStartedPlayingInGeneration || obs.playCommandSentInGeneration) &&
            obs.consecutivePlayingRewindPolls > 0 &&
            (isPlayingPositionRewind(
                positionMs = obs.positionMs,
                lastPlayingPositionMs = obs.lastPlayingPositionMs,
                durationMs = obs.durationMs,
                trackUri = obs.trackUri,
                lastPlayingTrackUri = obs.lastPlayingTrackUri
            ) || isPlayingPositionRewindConfirmation(
                positionMs = obs.positionMs,
                candidatePositionMs = obs.playingRewindCandidatePositionMs,
                durationMs = obs.durationMs,
                trackUri = obs.trackUri,
                candidateTrackUri = obs.lastPlayingTrackUri
            ))
        ) {
            val requiredRewindPolls = if (obs.rendererReplaysAtEof) 1 else PLAYING_REWIND_CONFIRM_POLLS
            return if (obs.consecutivePlayingRewindPolls >= requiredRewindPolls) {
                PollDecision.TrackEnded(obs.generationId)
            } else {
                // 还没确认就发布归零的位置，界面会闪回片头，播放统计也会把这次曲末多算一遍
                PollDecision.KeepPolling
            }
        }
        return PollDecision.SyncPlayback(
            isPlaying = true,
            positionMs = obs.positionMs.coerceAtLeast(0L),
            durationMs = obs.durationMs.coerceAtLeast(0L),
            markStartedPlaying = true
        )
    }

    private fun projectPlayingPositionMs(
        lastPlayingPositionMs: Long,
        elapsedSinceLastPlayingPollMs: Long,
        playCommandSentInGeneration: Boolean = false,
        playCommandStartPositionMs: Long = 0L,
        elapsedSincePlayCommandMs: Long = 0L
    ): Long = when {
        lastPlayingPositionMs > 0L && elapsedSinceLastPlayingPollMs > 0L ->
            lastPlayingPositionMs + elapsedSinceLastPlayingPollMs.coerceIn(0L, MAX_SLEEP_POLL_PROJECTION_MS)
        lastPlayingPositionMs > 0L ->
            lastPlayingPositionMs
        playCommandSentInGeneration && elapsedSincePlayCommandMs > 0L ->
            playCommandStartPositionMs.coerceAtLeast(0L) +
                elapsedSincePlayCommandMs.coerceIn(0L, MAX_SLEEP_POLL_PROJECTION_MS)
        else -> 0L
    }

    /**
     * PLAYING 状态下从曲尾回绕到片头且 TrackURI 未变 → 说明渲染器把同一首重新循环播放了。
     * URI 缺失时只按“播到过足够靠后 + 位置回到片头”判断，避免把普通的曲首暂停误判成曲末。
     */
    fun isPlayingPositionRewind(
        positionMs: Long,
        lastPlayingPositionMs: Long,
        durationMs: Long,
        trackUri: String?,
        lastPlayingTrackUri: String?
    ): Boolean {
        if (positionMs !in 0L..PLAYING_REWIND_CEILING_MS) return false
        if (lastPlayingPositionMs <= positionMs) return false
        val sourceFloorMs = if (durationMs > 0L) {
            val tail = if (durationMs > 15_000L) PLAYING_REWIND_TAIL_LONG_MS else PLAYING_REWIND_TAIL_SHORT_MS
            // 几秒长的短曲目没有完整的曲尾窗口，至少要求播过一半
            (durationMs - tail).coerceAtLeast(durationMs / 2)
        } else {
            UNKNOWN_DURATION_REWIND_SOURCE_MS
        }
        if (lastPlayingPositionMs < sourceFloorMs) return false
        // 两边都有 URI 且不一致时说明已经换歌，不是循环重播
        if (!trackUri.isNullOrBlank() &&
            !lastPlayingTrackUri.isNullOrBlank() &&
            trackUri != lastPlayingTrackUri
        ) {
            return false
        }
        return true
    }

    /**
     * 回绕后的第二次确认采样：允许在候选位置基础上正常前进（正常轮询间隔下第二次采样可能已到 2~3s），
     * 不再要求两次都落在固定片头窗口内；前进过远、位置回退、换歌或越过曲目一半（短曲目偶发归零后恢复原位置）仍拒绝。
     */
    fun isPlayingPositionRewindConfirmation(
        positionMs: Long,
        candidatePositionMs: Long,
        durationMs: Long,
        trackUri: String?,
        candidateTrackUri: String?
    ): Boolean {
        if (candidatePositionMs !in 0L..PLAYING_REWIND_CEILING_MS) return false
        if (positionMs < candidatePositionMs) return false
        if (positionMs - candidatePositionMs > PLAYING_REWIND_CONFIRM_MAX_ADVANCE_MS) return false
        if (durationMs > 0L && positionMs > durationMs / 2) return false
        if (!trackUri.isNullOrBlank() &&
            !candidateTrackUri.isNullOrBlank() &&
            trackUri != candidateTrackUri
        ) {
            return false
        }
        return true
    }

    fun isPausedAtTrackEnd(
        positionMs: Long,
        durationMs: Long,
        lastPlayingPositionMs: Long,
        elapsedSinceLastPlayingPollMs: Long = 0L,
        playCommandSentInGeneration: Boolean = false,
        playCommandStartPositionMs: Long = 0L,
        elapsedSincePlayCommandMs: Long = 0L
    ): Boolean {
        // 未知时长（TrackDuration=0）时无法区分“渲染器端暂停在曲首”和“播完回到曲首”，
        // 不能仅凭位置归零判曲末，否则用户在音响上暂停会被误判成播完而自动切歌。
        if (durationMs <= 0L) return false
        val projectedPlayingMs = projectPlayingPositionMs(
            lastPlayingPositionMs = lastPlayingPositionMs,
            elapsedSinceLastPlayingPollMs = elapsedSinceLastPlayingPollMs,
            playCommandSentInGeneration = playCommandSentInGeneration,
            playCommandStartPositionMs = playCommandStartPositionMs,
            elapsedSincePlayCommandMs = elapsedSincePlayCommandMs
        )
        val tailToleranceMs = if (durationMs > 15_000L) 6_500L else 2_500L
        val endThresholdMs = (durationMs - tailToleranceMs).coerceAtLeast(1_000L)
        val rewoundNearStart = positionMs in 0L..TRACK_END_REWIND_CEILING_MS
        val nearEnd = positionMs >= (durationMs - 3_000L).coerceAtLeast(0L) ||
            (!rewoundNearStart && lastPlayingPositionMs >= (durationMs - 5_000L).coerceAtLeast(0L))
        // 山灵 EM7 等渲染器自然播完上报 PAUSED_PLAYBACK 时会将 RelTime 拉回 00:00 或 00:01 (1000ms)
        val rewoundToStartAtEnd = rewoundNearStart &&
            projectedPlayingMs >= endThresholdMs &&
            (lastPlayingPositionMs > TRACK_END_REWIND_CEILING_MS ||
                projectedPlayingMs >= (durationMs - 3_000L).coerceAtLeast(1_000L))
        return nearEnd || rewoundToStartAtEnd
    }

    fun matchesNextTrackUri(
        reportedTrackUri: String,
        expectedNextUrl: String?,
        expectedNextPath: String?
    ): Boolean {
        if (reportedTrackUri.isBlank()) return false
        if (!expectedNextUrl.isNullOrBlank() && reportedTrackUri == expectedNextUrl) return true
        if (!expectedNextPath.isNullOrBlank() && reportedTrackUri.endsWith(expectedNextPath)) return true
        return false
    }

    fun clampRemoteVolume(requestedVolume: Int): Int = requestedVolume.coerceIn(0, 100)
}
