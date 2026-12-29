package moe.ouom.neriplayer.core.player.policy.progress

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode

/**
 * 多长的才记住听到哪。播客很多只有几分钟，不限时长。
 *
 * 下载下来的文件不留专辑和歌手的编号，歌手的同名专辑看着和播客一样，为了不让普通的歌从中间放起，仍然要够长
 */
fun SongItem.longFormMinDurationMs(): Long =
    if (isPodcastEpisode() && mediaUri.isNullOrBlank() && localFilePath.isNullOrBlank()) 0L else LONG_FORM_PLAYBACK_MIN_DURATION_MS

/** 再放这首时会从哪里接上，从头放时是 0。列表上标的和真正接上的用同一个算法 */
fun SongItem.resumablePositionMs(rememberedPositionMs: Long): Long = longFormMinDurationMs().let { minDurationMs ->
    resolveLongFormPlaybackResumePosition(
        enabled = true,
        // 播客偶尔不带时长。听完的早就清成 0 了，还记着的就是没听完，先接上，不等时长
        durationMs = if (minDurationMs == 0L && durationMs <= 0L) Long.MAX_VALUE else durationMs,
        requestedPositionMs = 0L,
        rememberedPositionMs = rememberedPositionMs,
        minDurationMs = minDurationMs
    )
}
