package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal enum class PlaybackResolutionFailure(val reason: String, val told: ModFailure) {
    LOGIN_REQUIRED("resolve_song_url_requires_login", ModFailure.Login),
    URL_UNAVAILABLE("resolve_song_url_failure", ModFailure.Unavailable)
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

    /**
     * 断网或者存储卡被拔掉时停在当前曲目等它回来，不让每一首都解析失败后把整个队列跳光。
     * [canSkip] 表示这首歌还没开始放，队列里有别的能放的歌时可以换过去
     */
    fun holdForLostSource(reason: String, canSkip: Boolean): Boolean = false

    /** 当前这首歌放不了，告诉模组 */
    fun tellMods(failure: ModFailure, limit: PlaybackLimit?) = Unit

    /** 有模组要管时返回 true，它答好以后调用 [decide] */
    fun askMods(failure: ModFailure, decide: (ModRecovery) -> Unit): Boolean = false

    /** 从刚才的位置再放一次当前这首歌 */
    fun retryCurrent(commandSource: PlaybackCommandSource) = Unit
}

internal class PlaybackFailureRecoveryOwner(private val port: PlaybackFailureRecoveryPort) {
    /** [limit] 是来源说的原因。[stops] 为 true 时模组说过到这里为止，提示以后不换下一首 */
    fun onResolutionFailure(
        requestToken: Long,
        failure: PlaybackResolutionFailure,
        commandSource: PlaybackCommandSource,
        limit: PlaybackLimit? = null,
        stops: Boolean = false
    ) {
        if (requestToken != port.requestToken) return
        port.reportResolutionFailure(failure)
        val told = ModFailure.entries.firstOrNull { it.id == limit?.reason } ?: failure.told
        if (stops) port.tellMods(told, limit)
        if (stops || !port.resumePlaybackRequested) {
            port.stopPreservingQueue()
            return
        }
        if (failure == PlaybackResolutionFailure.URL_UNAVAILABLE && port.holdForLostSource(failure.reason, canSkip = true)) return
        port.recordFailure()
        carryOn(requestToken, told, failure.reason, commandSource, limit)
    }

    /** 没有模组要管时立刻换下一首。等模组回答的工夫用户换了歌或者停了，就不再动 */
    private fun carryOn(
        requestToken: Long, failure: ModFailure, reason: String, commandSource: PlaybackCommandSource, limit: PlaybackLimit? = null
    ) {
        port.tellMods(failure, limit)
        val asked = port.askMods(failure) { answer ->
            if (!canRecover(requestToken)) return@askMods
            when (answer) {
                ModRecovery.Retry -> port.retryCurrent(commandSource)
                ModRecovery.Skip -> port.advanceAfterFailure(reason, commandSource)
                ModRecovery.Stop -> port.stopPreservingQueue()
            }
        }
        if (!asked) port.advanceAfterFailure(reason, commandSource)
    }

    /** 模组不让放这首歌，换下一首。这不算播放失败，也不提示 */
    fun onRefused(requestToken: Long, commandSource: PlaybackCommandSource, wholeQueue: Boolean, limit: PlaybackLimit? = null) {
        if (requestToken != port.requestToken) return
        limit?.let { port.tellMods(ModFailure.Unavailable, it) }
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
        if (port.holdForLostSource(reason, canSkip = false)) return
        carryOn(requestToken, ModFailure.Playback, reason, commandSource)
    }

    private fun canRecover(requestToken: Long): Boolean =
        requestToken == port.requestToken && port.resumePlaybackRequested

    private companion object {
        const val REFUSED_BY_MOD = "refused_by_mod"
    }
}
