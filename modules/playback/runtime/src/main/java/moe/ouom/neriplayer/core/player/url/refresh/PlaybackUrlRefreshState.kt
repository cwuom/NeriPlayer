package moe.ouom.neriplayer.core.player.url.refresh

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshDeferredCompletion
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshInFlightController
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshInFlightStart
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestHandle
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestSemantics
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal data class UrlRefreshOperation(
    val deferred: CompletableDeferred<SongUrlResult>,
    val job: Job
)

/**
 * 当前曲目的地址刷新状态：在途刷新、同键冷却、HTTP 错误的单次刷新令牌和服务端曲目的重试位置。
 * 字段沿用原先的线程约定，不额外加锁；在途刷新由 [RefreshInFlightController] 自身同步
 */
internal class PlaybackUrlRefreshState(
    private val cooldownMs: Long,
    private val ioScope: () -> CoroutineScope
) {
    private val inFlight = RefreshInFlightController<UrlRefreshOperation>()

    var lastRefreshKey: String? = null
        private set
    var lastRefreshAtMs: Long = 0L
        private set
    var httpErrorRefreshRequestToken: Long? = null
        private set

    // 服务端曲目的一次性重试位置，与续播偏好无关
    var serverRecoveryPosition: Pair<String, Long>? = null
        private set

    fun hasInFlightRefresh(): Boolean = inFlight.currentSemantics() != null

    fun inFlightSemantics(): RefreshRequestSemantics? = inFlight.currentSemantics()

    fun isCurrent(request: RefreshRequestHandle): Boolean = inFlight.isCurrent(request)

    fun cancelInFlight() {
        inFlight.cancelCurrent()
    }

    fun cancelIfNotReusable(semantics: RefreshRequestSemantics): Boolean =
        inFlight.cancelIfNotReusable(semantics)

    fun cancelIfPlaybackIntentChanged(shouldResumePlayback: Boolean): Boolean =
        inFlight.cancelIfPlaybackIntentChanged(shouldResumePlayback)

    fun startOrReuse(
        semantics: RefreshRequestSemantics,
        start: (RefreshRequestHandle) -> UrlRefreshOperation
    ): RefreshInFlightStart<UrlRefreshOperation> = inFlight.startOrReuse(semantics, start, ::cancelOperation)

    /**
     * 参数相同的在途刷新直接复用；新刷新以 LAZY 创建，登记为当前请求后才启动，
     * 避免任务在登记前就结束而清掉别的请求
     */
    fun startOrJoin(
        semantics: RefreshRequestSemantics,
        refresh: suspend (RefreshRequestHandle, CompletableDeferred<SongUrlResult>) -> Unit
    ) {
        val start = startOrReuse(semantics) { request ->
            val deferred = CompletableDeferred<SongUrlResult>()
            val job = ioScope().launch(start = CoroutineStart.LAZY) {
                refresh(request, deferred)
            }
            UrlRefreshOperation(
                deferred = deferred,
                job = job
            )
        }
        if (!start.startedNew) {
            ioScope().launch {
                runCatchingNonCancellation { start.operation.deferred.await() }
            }
            return
        }
        val operation = start.operation
        operation.job.invokeOnCompletion { cause ->
            inFlight.clear(start.request)
            // lazy 任务可能在进入协程体之前取消，此时也要结束等待结果的请求
            if (!operation.deferred.isCompleted) {
                when (cause) {
                    null, is CancellationException -> RefreshDeferredCompletion(operation.deferred)
                        .cancel(cause)
                    else -> RefreshDeferredCompletion(operation.deferred).completeExceptionally(cause)
                }
            }
        }
        if (!inFlight.isCurrent(start.request)) {
            operation.job.cancel()
            RefreshDeferredCompletion(operation.deferred).cancel()
            return
        }
        operation.job.start()
    }

    /** 没有在途刷新时，同一地址键在冷却期内不重复解析 */
    fun isCoolingDown(cacheKey: String, nowMs: Long, bypassCooldown: Boolean): Boolean =
        inFlight.currentSemantics() == null &&
            !bypassCooldown &&
            lastRefreshKey == cacheKey &&
            nowMs - lastRefreshAtMs < cooldownMs

    fun markRefreshStarted(cacheKey: String, nowMs: Long) {
        lastRefreshKey = cacheKey
        lastRefreshAtMs = nowMs
    }

    /** 同一播放请求只放行一次 HTTP 错误刷新，真的放出声音以后重新算 */
    fun tryClaimHttpErrorRefresh(requestToken: Long): Boolean {
        if (httpErrorRefreshRequestToken == requestToken) return false
        httpErrorRefreshRequestToken = requestToken
        return true
    }

    fun resetHttpErrorRefresh() {
        httpErrorRefreshRequestToken = null
    }

    fun rememberServerRecoveryPosition(songKey: String, positionMs: Long) {
        serverRecoveryPosition = songKey to positionMs
    }

    /** 用户在重试之前拖了进度，就从新的位置重试；没有等着重试的这首歌时什么也不做 */
    fun moveServerRecoveryPosition(songKey: String, positionMs: Long) {
        if (serverRecoveryPositionFor(songKey) != null) rememberServerRecoveryPosition(songKey, positionMs)
    }

    fun serverRecoveryPositionFor(songKey: String): Long? =
        serverRecoveryPosition?.takeIf { it.first == songKey }?.second

    fun clearServerRecoveryPosition() {
        serverRecoveryPosition = null
    }

    @VisibleForTesting
    fun restoreCooldownForTest(lastRefreshKey: String?, lastRefreshAtMs: Long) {
        this.lastRefreshKey = lastRefreshKey
        this.lastRefreshAtMs = lastRefreshAtMs
    }

    private fun cancelOperation(operation: UrlRefreshOperation) {
        operation.job.cancel()
        RefreshDeferredCompletion(operation.deferred).cancel()
    }
}
