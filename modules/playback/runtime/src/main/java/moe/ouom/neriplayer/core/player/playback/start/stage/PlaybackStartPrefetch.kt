package moe.ouom.neriplayer.core.player.playback.start.stage

import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.YouTubePrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.resolve.isDirectStreamUrl
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem

/** 往后看这么多首就够挑出要预取的了，队列可能有上万首 */
private const val PREFETCH_LOOKAHEAD = 32

/** 起播时后台预取要跟着让路：先顾正在等的这首，不再需要的停掉，这首找到地址以后才轮到下一首 */
internal class PlaybackStartPrefetch(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playbackDemand: PlaybackDemandTracker,
    private val playbackMediaItems: PlaybackMediaItems,
    private val youtubePrefetch: YouTubePrefetchOwner,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
) {
    fun onRequested(song: SongItem) {
        playbackDemand.replace(
            cacheKey = song.takeIf(::usesMediaCache)?.let { playbackMediaItems.computeCacheKey(it) },
            reason = "play_at_index_request"
        )
        youtubePrefetch.kickoffPlaybackIntentWarmup(song, source = "play_at_index")
    }

    fun cancelUnrelated(song: SongItem) {
        youtubePrefetch.cancelForPlaybackDemand(song, reason = "play_at_index")
        genericUrlPrefetch.cancelUnlessReusableFor(song, reason = "play_at_index")
    }

    fun onResolved(song: SongItem, cacheKey: String) {
        playbackDemand.replace(cacheKey = cacheKey.takeIf { usesMediaCache(song) }, reason = "play_at_index_resolved")
    }

    fun warmNextYouTubeMusic() {
        val currentSong = nowPlaying.currentSong.value ?: return
        if (!PlaybackMediaItemFactory.isYouTubeSource(currentSong) || currentMedia.resolvedAtMs <= 0) return
        val queue = queueStore.snapshot()
        val skips = queueSkipsIn(queue.playlist)
        // 只交真正会放的歌，不然窗口里会有要跳过的
        val upcoming = (queue.currentIndex + 1..queue.playlist.lastIndex).asSequence()
            .filterNot(skips).take(PREFETCH_LOOKAHEAD).map(queue.playlist::get).toList()
        if (upcoming.isEmpty()) return
        youtubePrefetch.prefetchQueueWindow(
            playlist = upcoming,
            startIndex = 0,
            source = "after_current_resolved"
        )
    }

    private fun usesMediaCache(song: SongItem): Boolean =
        !LocalSongSupport.isLocalSong(song, engine.application) && !isDirectStreamUrl(song.streamUrl)
}
