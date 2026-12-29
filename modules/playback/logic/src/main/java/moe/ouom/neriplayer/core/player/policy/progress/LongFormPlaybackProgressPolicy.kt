package moe.ouom.neriplayer.core.player.policy.progress

const val LONG_FORM_PLAYBACK_MIN_DURATION_MS = 15L * 60L * 1000L
const val LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS = 5L * 1000L
const val LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS = 30L * 1000L

fun resolveLongFormPlaybackResumePosition(
    enabled: Boolean,
    durationMs: Long,
    requestedPositionMs: Long,
    rememberedPositionMs: Long,
    allowRememberedPosition: Boolean = true,
    minDurationMs: Long = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
    minResumePositionMs: Long = LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS,
    completionToleranceMs: Long = LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS
): Long {
    val normalizedRequestedPositionMs = requestedPositionMs.coerceAtLeast(0L)
    if (normalizedRequestedPositionMs > 0L) {
        return normalizedRequestedPositionMs
    }
    if (!allowRememberedPosition || !enabled || durationMs < minDurationMs) {
        return 0L
    }

    val normalizedRememberedPositionMs = rememberedPositionMs.coerceAtLeast(0L)
    val latestResumePositionMs = (durationMs - completionToleranceMs).coerceAtLeast(0L)
    return normalizedRememberedPositionMs.takeIf {
        it >= minResumePositionMs && it < latestResumePositionMs
    } ?: 0L
}

fun resolveLongFormPlaybackPositionForPersistence(
    enabled: Boolean,
    durationMs: Long,
    positionMs: Long,
    minDurationMs: Long = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
    minResumePositionMs: Long = LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS,
    completionToleranceMs: Long = LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS
): Long? {
    if (!enabled || durationMs < minDurationMs) {
        return null
    }

    val normalizedPositionMs = positionMs.coerceAtLeast(0L)
    val latestResumePositionMs = (durationMs - completionToleranceMs).coerceAtLeast(0L)
    if (normalizedPositionMs >= latestResumePositionMs) {
        return 0L
    }
    return normalizedPositionMs.takeIf { it >= minResumePositionMs }
}
