package moe.ouom.neriplayer.core.player.policy.progress

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode

/** 播客单集普遍几分钟，不限时长，听了一点就能记住位置 */
fun SongItem.resumeMinDurationMs(): Long =
    if (isPodcastEpisode()) 0L else LONG_FORM_PLAYBACK_MIN_DURATION_MS

fun SongItem.resumeMinPositionMs(): Long =
    if (isPodcastEpisode()) 1L else LONG_FORM_PLAYBACK_MIN_RESUME_POSITION_MS

fun SongItem.resumeCompletionToleranceMs(): Long =
    if (isPodcastEpisode()) {
        minOf(LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS, durationMs.coerceAtLeast(0L) / 5L)
    } else {
        LONG_FORM_PLAYBACK_COMPLETION_TOLERANCE_MS
    }
