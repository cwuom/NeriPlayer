package moe.ouom.neriplayer.core.player.runtime.progress

import moe.ouom.neriplayer.core.player.policy.progress.LONG_FORM_PLAYBACK_MIN_DURATION_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolveLongFormPlaybackResumePosition
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

/** 多长的才记住听到哪。播客很多只有几分钟，不限时长 */
fun SongItem.longFormMinDurationMs(): Long = if (isOnlineEpisode()) 0L else LONG_FORM_PLAYBACK_MIN_DURATION_MS

/** 下载下来的文件不留专辑和歌手的编号，歌手的同名专辑看着和播客一样。为了不让普通的歌从中间放起，都按普通的歌算 */
private fun SongItem.isOnlineEpisode(): Boolean = isPodcastEpisode() && mediaUri.isNullOrBlank() && localFilePath.isNullOrBlank()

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

/**
 * 切到下一首时要不要接着上次的位置。换到另一期播客时要接着听，不然没听完的那期会从头放，记下的位置也被盖掉。
 * 长视频、歌和下载下来的文件按下一首一直从头放，列表里只有这一期、绕回自己时也是；跟着别人放时听对方的
 */
fun resumesNext(allowed: Boolean, source: PlaybackCommandSource, from: SongItem?, to: SongItem?): Boolean =
    allowed || source == PlaybackCommandSource.LOCAL && isAnotherEpisode(from, to)

private fun isAnotherEpisode(from: SongItem?, to: SongItem?): Boolean =
    to != null && to.isOnlineEpisode() && !isSameEpisode(from, to)

/** 编号只在同一个平台里才有意义，别的平台和本地的歌编号碰巧一样也不是同一期 */
private fun isSameEpisode(from: SongItem?, to: SongItem): Boolean = from != null && from.isPodcastEpisode() && from.id == to.id
