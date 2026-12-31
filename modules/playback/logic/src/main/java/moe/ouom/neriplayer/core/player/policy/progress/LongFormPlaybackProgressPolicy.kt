package moe.ouom.neriplayer.core.player.policy.progress

const val LONG_FORM_PLAYBACK_MIN_DURATION_MS = 15L * 60L * 1000L
private const val LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS = 5L * 1000L
private const val LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS = 30L * 1000L

/** 离结尾这么近就当听完了。几分钟的一期按比例算，不然刚过半就不再接着放 */
private fun completionToleranceMs(durationMs: Long): Long =
    minOf(LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS, durationMs / 5L)

fun resolveLongFormPlaybackResumePosition(
    enabled: Boolean,
    durationMs: Long,
    requestedPositionMs: Long,
    rememberedPositionMs: Long,
    allowRememberedPosition: Boolean = true,
    minDurationMs: Long = LONG_FORM_PLAYBACK_MIN_DURATION_MS
): Long {
    val normalizedRequestedPositionMs = requestedPositionMs.coerceAtLeast(0L)
    if (normalizedRequestedPositionMs > 0L) {
        return normalizedRequestedPositionMs
    }
    if (!allowRememberedPosition || !enabled || durationMs < minDurationMs) {
        return 0L
    }

    val normalizedRememberedPositionMs = rememberedPositionMs.coerceAtLeast(0L)
    val latestResumePositionMs = durationMs - completionToleranceMs(durationMs)
    return normalizedRememberedPositionMs.takeIf {
        it >= LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS &&
            it < latestResumePositionMs
    } ?: 0L
}

fun resolveLongFormPlaybackPositionForPersistence(
    enabled: Boolean,
    durationMs: Long,
    positionMs: Long,
    minDurationMs: Long = LONG_FORM_PLAYBACK_MIN_DURATION_MS,
    /** 是用户自己跳过去的。跳回开头就是想从头听，记下的位置要清掉；自己放到的头几秒说明不了什么 */
    chosenByListener: Boolean = false
): Long? {
    if (!enabled || durationMs < minDurationMs) {
        return null
    }

    val normalizedPositionMs = positionMs.coerceAtLeast(0L)
    if (chosenByListener && normalizedPositionMs < LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS) {
        return 0L
    }
    // 时长还不知道时说不准是不是听完了，已经记下的位置不能动
    if (durationMs <= 0L) {
        return null
    }

    val latestResumePositionMs = durationMs - completionToleranceMs(durationMs)
    if (normalizedPositionMs >= latestResumePositionMs) {
        return 0L
    }
    return normalizedPositionMs.takeIf {
        it >= LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS
    }
}
