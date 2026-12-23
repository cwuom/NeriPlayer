package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal enum class PlaybackResolutionFailure(val reason: String) {
    LOGIN_REQUIRED("resolve_song_url_requires_login"),
    URL_UNAVAILABLE("resolve_song_url_failure")
}

internal interface PlaybackFailureRecoveryPort {
    val requestToken: Long
    val resumePlaybackRequested: Boolean
    fun reportResolutionFailure(failure: PlaybackResolutionFailure)
    fun recordFailure()
    fun stopPreservingQueue()
    fun advanceAfterFailure(reason: String, commandSource: PlaybackCommandSource)
    suspend fun invalidateCache(key: String, reason: String, shouldApplyMutation: () -> Boolean)

    /** 模组连着拒绝了队列里的每一首歌，要告诉用户为什么停下来 */
    fun reportQueueRefused() = Unit

    /** 断网时停在当前曲目等网络，不让每一首都解析失败后把整个队列跳光 */
    fun holdForNetwork(reason: String): Boolean = false
}

internal class PlaybackFailureRecoveryOwner(private val port: PlaybackFailureRecoveryPort) {
    fun onResolutionFailure(
        requestToken: Long,
        failure: PlaybackResolutionFailure,
        commandSource: PlaybackCommandSource
    ) {
        if (requestToken != port.requestToken) return
        port.reportResolutionFailure(failure)
        if (!port.resumePlaybackRequested) {
            port.stopPreservingQueue()
            return
        }
        if (failure == PlaybackResolutionFailure.URL_UNAVAILABLE && port.holdForNetwork(failure.reason)) return
        port.recordFailure()
        port.advanceAfterFailure(failure.reason, commandSource)
    }

    /** 模组不让放这首歌，换下一首。这不算播放失败，也不提示 */
    fun onRefused(requestToken: Long, commandSource: PlaybackCommandSource, wholeQueue: Boolean) {
        if (requestToken != port.requestToken) return
        if (wholeQueue) port.reportQueueRefused()
        if (wholeQueue || !port.resumePlaybackRequested) port.stopPreservingQueue()
        else port.advanceAfterFailure(REFUSED_BY_MOD, commandSource)
    }

    suspend fun onPlayerFailure(
        requestToken: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        cacheKeyToInvalidate: String?
    ) {
        val recoveryContext = currentCoroutineContext()
        recoveryContext.ensureActive()
        if (!canRecover(requestToken)) return
        cacheKeyToInvalidate?.let { key ->
            port.invalidateCache(key, reason) {
                recoveryContext.isActive && canRecover(requestToken)
            }
        }
        recoveryContext.ensureActive()
        if (!canRecover(requestToken)) return
        if (port.holdForNetwork(reason)) return
        port.advanceAfterFailure(reason, commandSource)
    }

    private fun canRecover(requestToken: Long): Boolean =
        requestToken == port.requestToken && port.resumePlaybackRequested

    private companion object {
        const val REFUSED_BY_MOD = "refused_by_mod"
    }
}
