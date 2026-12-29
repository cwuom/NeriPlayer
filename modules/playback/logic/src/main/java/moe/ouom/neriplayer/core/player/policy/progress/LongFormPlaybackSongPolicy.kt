package moe.ouom.neriplayer.core.player.policy.progress

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode

/** 多长的才记住听到哪。播客很多只有几分钟，不限时长 */
fun SongItem.longFormMinDurationMs(): Long = if (isPodcastEpisode()) 0L else LONG_FORM_PLAYBACK_MIN_DURATION_MS

/** 再放这首时会从哪里接上，从头放时是 0。列表上标的和真正接上的用同一个算法 */
fun SongItem.resumablePositionMs(rememberedPositionMs: Long): Long = resolveLongFormPlaybackResumePosition(
    enabled = true,
    durationMs = durationMs,
    requestedPositionMs = 0L,
    rememberedPositionMs = rememberedPositionMs,
    minDurationMs = longFormMinDurationMs()
)
