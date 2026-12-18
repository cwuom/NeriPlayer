package moe.ouom.neriplayer.core.player.watchdog

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 进度任务等待期间收到多个状态变化时，只需要按最新状态刷新一次 */
internal class PlaybackProgressTicker {
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    private var job: Job? = null

    fun isRunning(): Boolean = job?.isActive == true

    fun start(scope: CoroutineScope, tick: suspend CoroutineScope.() -> Unit) {
        refresh.tryReceive()
        job = scope.launch(block = tick)
    }

    fun requestRefresh() {
        if (isRunning()) refresh.trySend(Unit)
    }

    suspend fun awaitNext(intervalMs: Long) {
        withTimeoutOrNull(intervalMs) { refresh.receive() }
        // 第一个信号可能直接交给等待者，恢复执行前后续信号仍能进入缓冲
        refresh.tryReceive()
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun jobForTest(): Job? = job

    fun restoreForTest(job: Job?) {
        this.job = job
    }
}
