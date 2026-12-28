package moe.ouom.neriplayer.core.player.policy.progress

import moe.ouom.neriplayer.data.model.SongItem

const val LONG_FORM_PLAYBACK_MIN_DURATION_MS = 15L * 60L * 1000L
private const val LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS = 5L * 1000L
private const val LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS = 30L * 1000L

/** 播客单集普遍几分钟，不限时长，听了一点就能记住位置 */
fun SongItem.resumeMinDurationMs(): Long =
    if (isPodcastEpisode) 0L else LONG_FORM_PLAYBACK_MIN_DURATION_MS

fun SongItem.resumeMinPositionMs(): Long =
    if (isPodcastEpisode) 1L else LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS

fun SongItem.resumeCompletionToleranceMs(): Long =
    if (isPodcastEpisode) {
        minOf(LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS, durationMs.coerceAtLeast(0L) / 5L)
    } else {
        LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS
    }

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
