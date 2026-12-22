package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.catalog.downloadedSongCatalogEntryKey
import moe.ouom.neriplayer.data.model.download.DownloadedSong

/**
 * catalog 落盘、延迟对账与 fast index 写入的调度状态
 *
 * [lock] 保护防抖落盘的增量与对账意图，[fastIndexLock] 保护 fast index 队列；
 * 调用方在原有 synchronized 块内调用这里的方法，方法本身不加锁。
 * [mutex] 串行化真正的 catalog 文件写入
 */
internal class DownloadCatalogPersistenceState<FastIndexRequest : Any> {
    val lock = Any()
    val mutex = Mutex()
    val fastIndexLock = Any()

    var persistJob: Job? = null
        private set

    private val persistGeneration = AtomicLong(0L)
    private val pendingDeltaByKey = linkedMapOf<String, DownloadedSong>()
    private val pendingRemovedStableKeys = linkedSetOf<String>()
    private var pendingRequiresFull = false
    private var pendingSinceMs: Long? = null

    /** 补写完整备份的任务槽位，只在持有 [mutex] 时读写 */
    var backupJob: Job? = null
        private set

    var reconcileJob: Job? = null
        private set

    private var pendingReconcileForceRefresh = false

    var pendingFastIndexRequest: FastIndexRequest? = null
        private set

    var fastIndexJob: Job? = null
        private set

    /** 防抖窗口内合并增量；超出上限或收到全量请求后只保留一次全量落盘 */
    fun accumulateDelta(delta: DownloadedSongCatalogDelta?, maxEntries: Int) {
        if (delta == null || delta.requiresFullPersistence) {
            requireFullPersist()
            return
        }
        if (pendingRequiresFull) {
            return
        }
        delta.upserts.forEach(::mergePendingUpsert)
        delta.removedStableKeys.forEach { stableKey ->
            pendingDeltaByKey.remove("stable:$stableKey")
            pendingRemovedStableKeys += stableKey
        }
        if (pendingDeltaByKey.size + pendingRemovedStableKeys.size > maxEntries) {
            requireFullPersist()
        }
    }

    private fun mergePendingUpsert(song: DownloadedSong) {
        pendingDeltaByKey[downloadedSongCatalogEntryKey(song)] = song
        song.stableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(pendingRemovedStableKeys::remove)
    }

    private fun requireFullPersist() {
        pendingRequiresFull = true
        pendingDeltaByKey.clear()
        pendingRemovedStableKeys.clear()
    }

    /** 防抖从这批里最早的变化算起有个上限，歌一首接一首下完时也能按时落盘 */
    fun persistDelayMs(nowMs: Long, debounceMs: Long, maxWaitMs: Long): Long {
        val since = pendingSinceMs ?: nowMs.also { pendingSinceMs = it }
        return minOf(debounceMs, since + maxWaitMs - nowMs).coerceAtLeast(0L)
    }

    /** 取走已合并的增量并清空，返回值的 full 表示必须整份重写 */
    fun drainPendingDelta(): DrainedCatalogDelta {
        val drained = DrainedCatalogDelta(
            delta = DownloadedSongCatalogDelta(
                upserts = pendingDeltaByKey.values.toList(),
                removedStableKeys = pendingRemovedStableKeys.toSet()
            ),
            full = pendingRequiresFull
        )
        discardPendingDelta()
        return drained
    }

    fun discardPendingDelta() {
        pendingRequiresFull = false
        pendingSinceMs = null
        pendingDeltaByKey.clear()
        pendingRemovedStableKeys.clear()
    }

    fun nextPersistGeneration(): Long = persistGeneration.incrementAndGet()

    fun persistGeneration(): Long = persistGeneration.get()

    fun cancelPersistJob() {
        persistJob?.cancel()
    }

    fun attachPersistJob(job: Job) {
        persistJob = job
    }

    fun clearPersistJob() {
        persistJob = null
    }

    fun attachBackupJob(job: Job) {
        backupJob = job
    }

    fun clearBackupJob() {
        backupJob = null
    }

    fun requestReconcile(forceRefresh: Boolean) {
        pendingReconcileForceRefresh = pendingReconcileForceRefresh || forceRefresh
    }

    fun takeReconcileForceRefresh(): Boolean {
        val requested = pendingReconcileForceRefresh
        pendingReconcileForceRefresh = false
        return requested
    }

    fun attachReconcileJob(job: Job) {
        reconcileJob = job
    }

    fun clearReconcileJob() {
        reconcileJob = null
    }

    fun offerFastIndexRequest(request: FastIndexRequest) {
        pendingFastIndexRequest = request
    }

    /** 队列取空时同时释放任务槽位，让下一次请求重新启动写入协程 */
    fun takeFastIndexRequest(): FastIndexRequest? {
        val request = pendingFastIndexRequest
        pendingFastIndexRequest = null
        if (request == null) {
            fastIndexJob = null
        }
        return request
    }

    fun attachFastIndexJob(job: Job) {
        fastIndexJob = job
    }

    fun releaseFastIndexJob(job: Job) {
        if (fastIndexJob === job) {
            fastIndexJob = null
        }
    }

    @VisibleForTesting
    fun captureScheduledWorkForTest(): () -> Unit {
        val previousPersistJob = persistJob
        val previousReconcileJob = reconcileJob
        val previousFastIndexJob = fastIndexJob
        val previousForceRefresh = pendingReconcileForceRefresh
        val previousFastIndexRequest = pendingFastIndexRequest
        return {
            persistJob = previousPersistJob
            reconcileJob = previousReconcileJob
            fastIndexJob = previousFastIndexJob
            pendingReconcileForceRefresh = previousForceRefresh
            pendingFastIndexRequest = previousFastIndexRequest
        }
    }

    @VisibleForTesting
    fun restorePersistGenerationForTest(value: Long) {
        persistGeneration.set(value)
    }

    data class DrainedCatalogDelta(
        val delta: DownloadedSongCatalogDelta,
        val full: Boolean
    )
}
