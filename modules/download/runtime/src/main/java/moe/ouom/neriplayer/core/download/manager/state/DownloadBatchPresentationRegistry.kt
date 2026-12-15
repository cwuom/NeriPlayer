package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState

/**
 * 批量下载的展示状态：UI 临时 id、它对应的 Room 批次身份、展示快照与正在运行的批量任务
 * UI 临时 id 只用于渲染，用户批次身份始终以 Room 的 id 和 generation 为准
 */
internal class DownloadBatchPresentationRegistry {
    private val presentationIds = AtomicLong(0L)
    private val durableIdentities = ConcurrentHashMap<Long, DownloadBatchIdentity>()
    private val presentationsState =
        MutableStateFlow<Map<Long, BatchDownloadPresentationState>>(emptyMap())
    val presentations: StateFlow<Map<Long, BatchDownloadPresentationState>> =
        presentationsState.asStateFlow()
    private val activeJobs = Collections.newSetFromMap(ConcurrentHashMap<Job, Boolean>())

    internal fun clearBatchDownloadPresentation(batchId: Long? = null) {
        if (batchId == null) {
            forgetAllDurableIdentities()
        } else {
            forgetDurableIdentity(batchId)
        }
        update { presentations ->
            if (batchId == null) {
                emptyMap()
            } else {
                presentations - batchId
            }
        }
    }

    fun nextPresentationId(): Long = presentationIds.incrementAndGet()

    fun durableIdentity(presentationId: Long): DownloadBatchIdentity? =
        durableIdentities[presentationId]

    fun bindDurableIdentity(presentationId: Long, identity: DownloadBatchIdentity) {
        durableIdentities[presentationId] = identity
    }

    /** 返回已登记的身份；首次登记时返回 null，与 putIfAbsent 一致 */
    fun bindDurableIdentityIfAbsent(
        presentationId: Long,
        identity: DownloadBatchIdentity
    ): DownloadBatchIdentity? = durableIdentities.putIfAbsent(presentationId, identity)

    fun forgetDurableIdentity(presentationId: Long) {
        durableIdentities.remove(presentationId)
    }

    fun forgetAllDurableIdentities() {
        durableIdentities.clear()
    }

    /** 与 MutableStateFlow.update 相同的 CAS 重试语义，[transform] 可能被调用多次 */
    fun update(
        transform: (Map<Long, BatchDownloadPresentationState>) -> Map<Long, BatchDownloadPresentationState>
    ) {
        presentationsState.update(transform)
    }

    /** 登记后返回当前活跃批量任务数 */
    fun registerActiveJob(job: Job): Int {
        activeJobs += job
        return activeJobs.size
    }

    /** 注销后返回当前活跃批量任务数 */
    fun unregisterActiveJob(job: Job): Int {
        activeJobs.remove(job)
        return activeJobs.size
    }

    fun activeJobsSnapshot(): List<Job> = activeJobs.toList()

    val activeJobCount: Int
        get() = activeJobs.size

    val hasActiveJobs: Boolean
        get() = activeJobs.isNotEmpty()

    @VisibleForTesting
    fun lastPresentationIdForTest(): Long = presentationIds.get()
}
