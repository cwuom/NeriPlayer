package moe.ouom.neriplayer.core.download.manager.batch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class BatchDownloadStartupGate {
    // 只串行批次建队和首窗准备，传输宿主与取消路径不获取这把锁
    private val batchDownloadStartupMutex = Mutex()

    fun <T : Any> launchBatchDownloadStartup(
        scope: CoroutineScope,
        beforeStartup: suspend CoroutineScope.() -> T?,
        block: suspend CoroutineScope.(T) -> Unit
    ): Job = scope.launch {
        val input = beforeStartup() ?: return@launch
        batchDownloadStartupMutex.withLock {
            block(input)
        }
    }
}
