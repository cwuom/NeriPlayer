package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome

/**
 * 下载目录扫描的合并状态：当前扫描任务、排队的强刷请求、等待结果的调用方
 *
 * 这些字段由 GlobalDownloadManager 的对象锁保护，调用方沿用原来的 synchronized 块，
 * 这里不另加锁
 */
internal class DownloadCatalogRefreshState {
    var refreshJob: Job? = null
        private set

    var activeForceRefresh = false
        private set

    @Volatile
    var pendingRefresh = false
        private set

    @Volatile
    var pendingForceRefresh = false
        private set

    private val waiters = mutableSetOf<CompletableDeferred<ManagedLibraryRefreshOutcome>>()
    private val directoryRefreshOperations = mutableSetOf<String>()
    private val emptyScanSequence = AtomicLong(0L)

    private val isRefreshingState = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = isRefreshingState.asStateFlow()

    fun attachRefreshJob(job: Job) {
        refreshJob = job
    }

    fun clearRefreshJob() {
        refreshJob = null
    }

    fun updateActiveForceRefresh(forceRefresh: Boolean) {
        activeForceRefresh = forceRefresh
    }

    fun markPendingForceRefresh() {
        pendingRefresh = true
        pendingForceRefresh = true
    }

    fun clearPendingRefresh() {
        pendingRefresh = false
        pendingForceRefresh = false
    }

    fun addWaiter(waiter: CompletableDeferred<ManagedLibraryRefreshOutcome>) {
        waiters += waiter
    }

    fun removeWaiter(waiter: CompletableDeferred<ManagedLibraryRefreshOutcome>) {
        waiters.remove(waiter)
    }

    fun hasWaiter(waiter: CompletableDeferred<ManagedLibraryRefreshOutcome>): Boolean =
        waiter in waiters

    fun waitersSnapshot(): List<CompletableDeferred<ManagedLibraryRefreshOutcome>> =
        waiters.toList()

    fun addDirectoryRefreshOperation(operationId: String) {
        directoryRefreshOperations += operationId
    }

    fun removeDirectoryRefreshOperation(operationId: String) {
        directoryRefreshOperations.remove(operationId)
    }

    fun isDirectoryRefreshOperation(operationId: String): Boolean =
        operationId in directoryRefreshOperations

    fun nextScanId(): Long = emptyScanSequence.incrementAndGet()

    fun scanSequence(): Long = emptyScanSequence.get()

    fun updateRefreshing(refreshing: Boolean) {
        isRefreshingState.value = refreshing
    }

    @VisibleForTesting
    fun overrideForTest(
        refreshJob: Job?,
        activeForceRefresh: Boolean,
        pendingRefresh: Boolean,
        pendingForceRefresh: Boolean
    ) {
        this.refreshJob = refreshJob
        this.activeForceRefresh = activeForceRefresh
        this.pendingRefresh = pendingRefresh
        this.pendingForceRefresh = pendingForceRefresh
    }

    @VisibleForTesting
    fun restoreScanSequenceForTest(value: Long) {
        emptyScanSequence.set(value)
    }
}
