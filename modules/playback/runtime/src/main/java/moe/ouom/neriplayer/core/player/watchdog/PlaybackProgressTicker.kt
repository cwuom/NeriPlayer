package moe.ouom.neriplayer.core.player.watchdog

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 进度轮询协程的句柄；轮询内容和是否启动都由播放器决定，这里只持有和取消任务 */
internal class PlaybackProgressTicker {
    private var job: Job? = null

    fun isRunning(): Boolean = job?.isActive == true

    fun start(scope: CoroutineScope, tick: suspend CoroutineScope.() -> Unit) {
        job = scope.launch(block = tick)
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
