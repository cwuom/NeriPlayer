package moe.ouom.neriplayer.core.player.prefetch

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.runtime.prefetch.PlaybackDemandArbiter

/** 当前起播占用的缓存键；预取遇到同键时让路，避免和起播争抢同一份缓存 */
internal class PlaybackDemandTracker(
    private val arbiter: PlaybackDemandArbiter = PlaybackDemandArbiter()
) {
    var currentCacheKey: String? = null
        private set

    fun shouldYieldPrefetch(cacheKey: String): Boolean = arbiter.shouldYieldPrefetch(cacheKey)

    fun replace(cacheKey: String?, reason: String) {
        val previousKey = currentCacheKey
        if (previousKey == cacheKey) {
            return
        }
        previousKey?.let(arbiter::clearPlaybackDemand)
        currentCacheKey = cacheKey
        cacheKey?.takeIf { it.isNotBlank() }?.let(arbiter::markPlaybackDemand)
        NPLogger.d(
            "NERI-PlayerManager",
            "replace playback demand cache key: reason=$reason, previousKey=$previousKey, currentKey=$cacheKey"
        )
    }

    fun clear(reason: String) {
        val previousKey = currentCacheKey ?: return
        arbiter.clearPlaybackDemand(previousKey)
        currentCacheKey = null
        NPLogger.d(
            "NERI-PlayerManager",
            "clear playback demand cache key: reason=$reason, previousKey=$previousKey"
        )
    }
}
