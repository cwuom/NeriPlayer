package moe.ouom.neriplayer.core.player.url.resolve

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.data.model.bilibili.playback.ResolvedBiliSong
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliStoredPlaybackIds

/**
 * 歌曲已存 bvid 和 cid 时，playurl 与 view 同时发出，省掉起播时一次串行往返。
 * 以 view 的结果为准：解析到别的视频或分 P 时丢弃预取的流，按解析结果重新请求；
 * view 解析失败或没有 cid 时返回 null。
 * 预取挂在 [speculationScope] 上而不是当前协程下：B 站请求是阻塞调用，取消后仍要等它自己返回，
 * 丢弃的预取不能拖住解析结果
 */
internal suspend fun <T : Any> resolveBiliStreamsWithSpeculativePlayUrl(
    storedIds: BiliStoredPlaybackIds?,
    speculationScope: CoroutineScope,
    resolveSong: suspend () -> ResolvedBiliSong?,
    onResolved: (ResolvedBiliSong) -> Unit,
    fetchStreams: suspend (bvid: String, cid: Long) -> T
): T? {
    val speculative = storedIds?.let { ids ->
        // 预取失败不能取消 view，只有确认要用这份结果时才抛出
        speculationScope.async { runCatchingNonCancellation { fetchStreams(ids.bvid, ids.cid) } }
    }
    try {
        val resolved = resolveSong()?.takeIf { it.cid != 0L } ?: return null
        onResolved(resolved)
        val bvid = resolved.videoInfo.bvid
        if (speculative != null && storedIds == BiliStoredPlaybackIds(bvid = bvid, cid = resolved.cid)) {
            return speculative.await().getOrThrow()
        }
        speculative?.cancel()
        return fetchStreams(bvid, resolved.cid)
    } finally {
        // view 失败或调用方被取消时，没用上的预取同样作废
        speculative?.cancel()
    }
}
