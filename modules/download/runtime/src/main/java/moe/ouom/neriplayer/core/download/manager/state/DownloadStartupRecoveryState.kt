package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.FinalizationRecoverySnapshotCache

/**
 * 启动与恢复的串行化状态：初始化一次性门、启动进度恢复就绪信号、首发看门狗、
 * 各类恢复互斥锁与单飞标记，以及 core 收尾共享的目录快照缓存
 */
internal class DownloadStartupRecoveryState {
    private val initializationStarted = AtomicBoolean(false)
    private val progressRestoreReady = CompletableDeferred<Unit>()

    private val startupWatchdogLock = Any()
    private var startupWatchdogJob: Job? = null

    val startupRecoveryMutex = Mutex()
    val pendingDownloadRecoveryMutex = Mutex()
    /** 启动和网络回调可能同时触发恢复，挂起槽位会排队后续请求而不是丢弃 */
    val pendingDownloadRecoverySlot = Mutex()
    val finalizationRecoverySnapshotMutex = Mutex()

    @Volatile
    var finalizationRecoverySnapshotCache: FinalizationRecoverySnapshotCache? = null
        private set

    val startupArtifactRecovery = SingleFlightFlag()
    val postponedArtifactRecovery = PostponedArtifactRecoverySlot()
    val finalizedCoverRepair = SingleFlightFlag()
    val legacyPreviewClipCheck = SingleFlightFlag()
    /** 磁盘确实耗尽时只启动一轮全局取消，避免多个并发 operation 重复建清空栅栏 */
    val storageExhaustionCancellation = SingleFlightFlag()
    val immediatePump = SingleFlightFlag()

    /** Application 可能从多个入口同时初始化，只有第一个调用返回 true */
    fun tryStartInitialization(): Boolean = initializationStarted.compareAndSet(false, true)

    val isStartupProgressRestoreReady: Boolean
        get() = progressRestoreReady.isCompleted

    fun markStartupProgressRestoreReady() {
        if (!progressRestoreReady.isCompleted) {
            progressRestoreReady.complete(Unit)
        }
    }

    suspend fun awaitStartupProgressRestore() {
        progressRestoreReady.await()
    }

    /** 取消旧看门狗并在同一把锁内登记新任务，[launchWatchdog] 可以同步执行到首个挂起点 */
    fun replaceStartupWatchdog(launchWatchdog: () -> Job) {
        synchronized(startupWatchdogLock) {
            startupWatchdogJob?.cancel()
            startupWatchdogJob = launchWatchdog()
        }
    }

    fun storeFinalizationRecoverySnapshot(cache: FinalizationRecoverySnapshotCache) {
        finalizationRecoverySnapshotCache = cache
    }

    /** 串行处理所有持久恢复触发请求，调用方会挂起直到当前恢复释放槽位 */
    internal suspend inline fun <T> withPendingDownloadRecoverySlot(
        reason: String,
        crossinline block: suspend () -> T
    ): T {
        return pendingDownloadRecoverySlot.withLock {
            NPLogger.d(DOWNLOAD_MANAGER_TAG, "下载恢复进入串行槽位: reason=$reason")
            block()
        }
    }
}
