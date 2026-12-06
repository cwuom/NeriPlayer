package moe.ouom.neriplayer.core.player.url.resolve

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.data.model.bilibili.playback.ResolvedBiliSong
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliStoredPlaybackIds

/**
 * 歌曲已存 bvid 和 cid 时，playurl 与 view 同时发出，省掉起播时一次串行往返。
 * 以 view 的结果为准：解析到别的视频或分 P 时丢弃预取的流，按解析结果重新请求；
 * view 解析失败或没有 cid 时返回 null
 */
internal suspend fun <T : Any> resolveBiliStreamsWithSpeculativePlayUrl(
    storedIds: BiliStoredPlaybackIds?,
    resolveSong: suspend () -> ResolvedBiliSong?,
    onResolved: (ResolvedBiliSong) -> Unit,
    fetchStreams: suspend (bvid: String, cid: Long) -> T
): T? = coroutineScope {
    val speculative = storedIds?.let { ids ->
        // 预取失败不能取消 view，只有确认要用这份结果时才抛出
        async { runCatchingNonCancellation { fetchStreams(ids.bvid, ids.cid) } }
    }
    val resolved = resolveSong()?.takeIf { it.cid != 0L }
    if (resolved == null) {
        speculative?.cancel()
        return@coroutineScope null
    }
    onResolved(resolved)
    val bvid = resolved.videoInfo.bvid
    if (speculative != null && storedIds == BiliStoredPlaybackIds(bvid = bvid, cid = resolved.cid)) {
        return@coroutineScope speculative.await().getOrThrow()
    }
    speculative?.cancel()
    fetchStreams(bvid, resolved.cid)
}
