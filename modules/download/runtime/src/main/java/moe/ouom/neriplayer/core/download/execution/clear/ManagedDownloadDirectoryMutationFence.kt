package moe.ouom.neriplayer.core.download.execution.clear

import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import android.content.Context
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.common.logging.NPLogger

internal const val DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR =
    "DIRECTORY_CHANGE_IN_PROGRESS"

internal class DownloadStorageMutationDeferredException(
    operationId: String
) : CancellationException(
    "download operation must wait for directory change: $operationId"
)

internal fun shouldFenceDownloadForDirectoryMutation(
    state: ManagedLibraryProcessingState,
    inMemoryGateClosed: Boolean
): Boolean {
    return inMemoryGateClosed ||
        (
            state.reason == ManagedLibraryProcessingReason.DIRECTORY_CHANGE &&
                state != ManagedLibraryProcessingState.Idle
            )
}

/**
 * 让下载根目录提交和迁移源收集按顺序执行
 */
internal class ManagedDownloadDirectoryMutationGate {
    internal inner class DownloadLease internal constructor() : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                releaseDownloadLease()
            }
        }
    }

    internal inner class MutationLease internal constructor() : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                releaseMutationLease()
            }
        }
    }

    private val mutationMutex = Mutex()
    private val stateLock = Any()
    private var mutationClosed = false
    private var activeDownloadLeases = 0
    private var drainWaiter: CompletableDeferred<Unit>? = null
    private var openWaiter: CompletableDeferred<Unit>? = null

    fun isClosed(): Boolean = synchronized(stateLock) { mutationClosed }

    fun tryAcquireDownloadLease(): DownloadLease? = synchronized(stateLock) {
        if (mutationClosed) {
            return@synchronized null
        }
        activeDownloadLeases += 1
        DownloadLease()
    }

    suspend fun closeAndDrain(): MutationLease {
        mutationMutex.lock()
        try {
            val waiter = synchronized(stateLock) {
                check(!mutationClosed) { "directory mutation gate already closed" }
                mutationClosed = true
                openWaiter = CompletableDeferred()
                if (activeDownloadLeases == 0) {
                    null
                } else {
                    CompletableDeferred<Unit>().also { drainWaiter = it }
                }
            }
            if (waiter != null) {
                val startedAtMs = System.currentTimeMillis()
                NPLogger.i("DirectoryMutationFence", "下载目录变更等待进行中的提交结束: active=${synchronized(stateLock) { activeDownloadLeases }}")
                waiter.await()
                NPLogger.i("DirectoryMutationFence", "进行中的提交已结束，开始目录变更: waitedMs=${System.currentTimeMillis() - startedAtMs}")
            }
            return MutationLease()
        } catch (error: Throwable) {
            reopenAfterFailedClose()
            mutationMutex.unlock()
            throw error
        }
    }

    suspend fun awaitOpen() {
        while (true) {
            val waiter = synchronized(stateLock) {
                if (!mutationClosed) {
                    return
                }
                openWaiter
            }
            waiter?.await()
        }
    }

    private fun releaseDownloadLease() {
        val waiter = synchronized(stateLock) {
            check(activeDownloadLeases > 0) { "download lease count underflow" }
            activeDownloadLeases -= 1
            if (activeDownloadLeases == 0) {
                drainWaiter.also { drainWaiter = null }
            } else {
                null
            }
        }
        waiter?.complete(Unit)
    }

    private fun releaseMutationLease() {
        val waiter = synchronized(stateLock) {
            check(mutationClosed) { "directory mutation gate is not closed" }
            mutationClosed = false
            drainWaiter = null
            openWaiter.also { openWaiter = null }
        }
        waiter?.complete(Unit)
        mutationMutex.unlock()
    }

    private fun reopenAfterFailedClose() {
        val waiter = synchronized(stateLock) {
            if (!mutationClosed) {
                return@synchronized null
            }
            mutationClosed = false
            drainWaiter = null
            openWaiter.also { openWaiter = null }
        }
        waiter?.complete(Unit)
    }
}

internal object ManagedDownloadDirectoryMutationFence {
    private const val TAG = "DirectoryMutationFence"
    private val gate = ManagedDownloadDirectoryMutationGate()

    /** 同步解析播放 URI 时快速检查内存闸门和已恢复的持久闸门 */
    fun isActiveFast(context: Context): Boolean {
        if (gate.isClosed()) {
            return true
        }
        return runCatching {
            shouldFenceDownloadForDirectoryMutation(
                state = ManagedLibraryProcessingCoordinator.restoreImmediately(
                    context.applicationContext
                ),
                inMemoryGateClosed = false
            )
        }.getOrElse { error ->
            NPLogger.w(
                TAG,
                "同步读取目录迁移状态失败，保守阻止旧播放引用: ${error.message}",
                error
            )
            true
        }
    }

    suspend fun isActive(context: Context): Boolean {
        if (gate.isClosed()) {
            return true
        }
        return try {
            val state = ManagedLibraryProcessingCoordinator.restore(context.applicationContext)
            shouldFenceDownloadForDirectoryMutation(
                state = state,
                inMemoryGateClosed = false
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "读取目录迁移状态失败，保守延后下载提交: ${error.message}",
                error
            )
            true
        }
    }

    suspend fun deferOperationIfActive(
        context: Context,
        operationId: String
    ): Boolean {
        if (!isActive(context)) {
            return false
        }
        try {
            DownloadExecutionRoomStore.markWaitingForStorageMutation(
                context = context.applicationContext,
                operationId = operationId,
                errorCode = DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "持久化目录迁移等待状态失败，保留现有 operation 供恢复: " +
                    "operationId=$operationId, error=${error.message}",
                error
            )
        }
        return true
    }

    suspend fun acquireCommitLeaseOrNull(
        context: Context,
        operationId: String
    ): AutoCloseable? {
        if (deferOperationIfActive(context, operationId)) {
            return null
        }
        val lease = gate.tryAcquireDownloadLease() ?: run {
            deferOperationIfActive(context, operationId)
            return null
        }
        return try {
            if (deferOperationIfActive(context, operationId)) {
                lease.close()
                null
            } else {
                lease
            }
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    /**
     * 启动恢复没有可持久化的 operation，仍要用同一目录租约保护根目录写入
     */
    suspend fun acquireRecoveryLeaseOrNull(context: Context): AutoCloseable? {
        val appContext = context.applicationContext
        if (isActive(appContext)) {
            NPLogger.d(TAG, "目录迁移进行中，跳过根目录恢复并保留凭据")
            return null
        }
        val lease = gate.tryAcquireDownloadLease() ?: run {
            NPLogger.d(TAG, "目录变更已关闭恢复入口，保留根目录恢复凭据")
            return null
        }
        return try {
            if (isActive(appContext)) {
                lease.close()
                NPLogger.d(TAG, "目录迁移在恢复取租约后启动，放弃本次根目录恢复")
                null
            } else {
                lease
            }
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    suspend fun closeAndDrain(): AutoCloseable = gate.closeAndDrain()

    /** 有人正等着换目录，可做可不做的长任务应当尽早让开 */
    fun isChangeRequested(): Boolean = gate.isClosed()

    /**
     * 让破坏性库删除和目录迁移互斥执行
     */
    suspend fun acquireDeleteLeaseOrNull(context: Context): AutoCloseable? {
        if (isActive(context)) {
            return null
        }
        val lease = gate.tryAcquireDownloadLease() ?: return null
        return try {
            if (isActive(context)) {
                lease.close()
                null
            } else {
                lease
            }
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    suspend fun awaitOpen() = gate.awaitOpen()
}
