package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.policy.DownloadClearProviderCleanupCoordinator

/**
 * 清空下载任务与全库删除的进程内调度状态
 *
 * 各个 schedule 标记都只允许一轮在跑：try 方法用 CAS 抢占，finish 方法在该轮结束时释放
 */
internal class DownloadClearState<Settlement : Any>(scope: CoroutineScope) {
    val visibility = DownloadClearVisibility()
    val providerCleanupCoordinator = DownloadClearProviderCleanupCoordinator<Long, Settlement>(scope)

    private val deferredTaskClearRecoveryScheduled = AtomicBoolean(false)
    private val taskClearHardDeadlineScheduled = AtomicBoolean(false)
    private val lastEscalatedTaskClearEpoch = AtomicLong(-1L)
    private val deferredFullDeleteRecoveryScheduled = AtomicBoolean(false)
    private val fullDeleteProviderCleanupRecoveryPending = AtomicBoolean(false)

    private val fullDeleteProviderCleanupLock = Any()
    private var observedFullDeleteProviderCleanup: Deferred<Settlement>? = null

    fun tryScheduleDeferredTaskClearRecovery(): Boolean =
        deferredTaskClearRecoveryScheduled.compareAndSet(false, true)

    fun finishDeferredTaskClearRecovery() {
        deferredTaskClearRecoveryScheduled.set(false)
    }

    fun tryScheduleTaskClearHardDeadline(): Boolean =
        taskClearHardDeadlineScheduled.compareAndSet(false, true)

    fun finishTaskClearHardDeadline() {
        taskClearHardDeadlineScheduled.set(false)
    }

    /** 记录本次升级的清空代次，返回之前记录的代次 */
    fun swapLastEscalatedTaskClearEpoch(epoch: Long): Long =
        lastEscalatedTaskClearEpoch.getAndSet(epoch)

    /** 仅当记录仍是 [epoch] 时回滚为 [previousEpoch]，避免覆盖更新的升级 */
    fun rollbackLastEscalatedTaskClearEpoch(epoch: Long, previousEpoch: Long): Boolean =
        lastEscalatedTaskClearEpoch.compareAndSet(epoch, previousEpoch)

    fun lastEscalatedTaskClearEpoch(): Long = lastEscalatedTaskClearEpoch.get()

    fun tryScheduleDeferredFullDeleteRecovery(): Boolean =
        deferredFullDeleteRecoveryScheduled.compareAndSet(false, true)

    fun finishDeferredFullDeleteRecovery() {
        deferredFullDeleteRecoveryScheduled.set(false)
    }

    fun isDeferredFullDeleteRecoveryScheduled(): Boolean = deferredFullDeleteRecoveryScheduled.get()

    fun markFullDeleteProviderCleanupRecoveryPending() {
        fullDeleteProviderCleanupRecoveryPending.set(true)
    }

    fun clearFullDeleteProviderCleanupRecoveryPending() {
        fullDeleteProviderCleanupRecoveryPending.set(false)
    }

    fun consumeFullDeleteProviderCleanupRecoveryPending(): Boolean =
        fullDeleteProviderCleanupRecoveryPending.compareAndSet(true, false)

    /** 同一个 Provider 清理只登记一次完成回调，返回 false 表示已在观察 */
    fun observeFullDeleteProviderCleanup(operation: Deferred<Settlement>): Boolean =
        synchronized(fullDeleteProviderCleanupLock) {
            if (observedFullDeleteProviderCleanup === operation) {
                false
            } else {
                observedFullDeleteProviderCleanup = operation
                true
            }
        }

    /** 只有仍在观察 [operation] 时才释放并返回 true，被更新的清理替换后返回 false */
    fun releaseFullDeleteProviderCleanup(operation: Deferred<Settlement>): Boolean =
        synchronized(fullDeleteProviderCleanupLock) {
            if (observedFullDeleteProviderCleanup === operation) {
                observedFullDeleteProviderCleanup = null
                true
            } else {
                false
            }
        }

    @VisibleForTesting
    fun restoreLastEscalatedTaskClearEpochForTest(epoch: Long) {
        lastEscalatedTaskClearEpoch.set(epoch)
    }
}
