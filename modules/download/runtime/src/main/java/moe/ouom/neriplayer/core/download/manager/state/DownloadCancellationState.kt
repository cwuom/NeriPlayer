package moe.ouom.neriplayer.core.download.manager.state

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job

/**
 * 用户取消下载后的跟踪状态：被取消的歌曲、取消时固定的旧 operation 身份及其快照边界、
 * 需要强制换用新 operation 的歌曲，以及每首歌的取消收敛任务
 */
internal class DownloadCancellationState {
    private val cancelledSongKeys = Collections.synchronizedSet(mutableSetOf<String>())

    // 取消收敛只允许触碰取消请求创建时已经存在的 operation
    private val operationIdsBySongKey = ConcurrentHashMap<String, Set<String>>()

    // 取消请求与新请求可以交错，但旧 operation 的清理不能被新代次抹掉
    private val cleanupActiveSongKeys = ConcurrentHashMap.newKeySet<String>()

    // 取消入口先固定 operation 身份，后续新请求只能使用新的 operation
    private val snapshotJobs = ConcurrentHashMap<String, Deferred<Set<String>>>()

    // 取消入口的时间边界，延迟查询也不能把替代 operation 纳入旧清理
    private val snapshotCutoffs = ConcurrentHashMap<String, Long>()

    // 只有查询成功返回后才允许把空快照当作没有旧 operation
    private val snapshotResolvedKeys = ConcurrentHashMap.newKeySet<String>()

    // 快照超时也不能丢掉用户新请求，首次替代入队时强制换用新 operation
    private val forceNewSongKeys = ConcurrentHashMap.newKeySet<String>()

    private val convergenceJobs = ConcurrentHashMap<String, ConvergenceEntry>()

    fun markCancelled(songKey: String): Boolean = cancelledSongKeys.add(songKey)

    fun unmarkCancelled(songKey: String): Boolean = cancelledSongKeys.remove(songKey)

    fun unmarkCancelled(songKeys: Collection<String>): Boolean = cancelledSongKeys.removeAll(songKeys)

    fun isCancelled(songKey: String): Boolean = cancelledSongKeys.contains(songKey)

    fun operationIds(songKey: String): Set<String>? = operationIdsBySongKey[songKey]

    fun operationIdsOrEmpty(songKey: String): Set<String> = operationIds(songKey).orEmpty()

    fun putOperationIds(songKey: String, operationIds: Set<String>): Set<String>? =
        operationIdsBySongKey.put(songKey, operationIds)

    fun mergeOperationIds(songKey: String, operationIds: Set<String>) {
        operationIdsBySongKey.merge(songKey, operationIds) { previous, current -> previous + current }
    }

    fun removeOperationIds(songKey: String): Set<String>? = operationIdsBySongKey.remove(songKey)

    fun markCleanupActive(songKey: String): Boolean = cleanupActiveSongKeys.add(songKey)

    fun markCleanupActive(songKeys: Collection<String>): Boolean = cleanupActiveSongKeys.addAll(songKeys)

    fun clearCleanupActive(songKey: String): Boolean = cleanupActiveSongKeys.remove(songKey)

    fun isCleanupActive(songKey: String): Boolean = cleanupActiveSongKeys.contains(songKey)

    fun snapshotJob(songKey: String): Deferred<Set<String>>? = snapshotJobs[songKey]

    fun putSnapshotJobIfAbsent(songKey: String, job: Deferred<Set<String>>): Deferred<Set<String>>? =
        snapshotJobs.putIfAbsent(songKey, job)

    fun removeSnapshotJob(songKey: String, job: Deferred<Set<String>>): Boolean =
        snapshotJobs.remove(songKey, job)

    fun removeSnapshotJob(songKey: String): Deferred<Set<String>>? = snapshotJobs.remove(songKey)

    fun hasSnapshotJob(songKey: String): Boolean = snapshotJobs.containsKey(songKey)

    fun putSnapshotCutoffIfAbsent(songKey: String, cutoffMs: Long): Long? =
        snapshotCutoffs.putIfAbsent(songKey, cutoffMs)

    fun snapshotCutoff(songKey: String): Long? = snapshotCutoffs[songKey]

    fun removeSnapshotCutoff(songKey: String): Long? = snapshotCutoffs.remove(songKey)

    fun hasSnapshotCutoff(songKey: String): Boolean = snapshotCutoffs.containsKey(songKey)

    fun markSnapshotResolved(songKey: String): Boolean = snapshotResolvedKeys.add(songKey)

    fun clearSnapshotResolved(songKey: String): Boolean = snapshotResolvedKeys.remove(songKey)

    fun isSnapshotResolved(songKey: String): Boolean = snapshotResolvedKeys.contains(songKey)

    fun markForceNew(songKey: String): Boolean = forceNewSongKeys.add(songKey)

    fun clearForceNew(songKey: String): Boolean = forceNewSongKeys.remove(songKey)

    fun requiresForceNew(songKey: String): Boolean = forceNewSongKeys.contains(songKey)

    fun hasConvergence(songKey: String): Boolean = convergenceJobs.containsKey(songKey)

    /**
     * 登记一次取消收敛：同代次、同 operation 集合且仍在运行时复用旧任务并取消 [job]，
     * 否则取消旧任务并换成 [job]。返回 true 表示调用方应启动 [job]
     */
    fun installConvergence(
        songKey: String,
        generation: Long?,
        operationIds: Set<String>,
        job: Job
    ): Boolean = synchronized(convergenceJobs) {
        val previous = convergenceJobs[songKey]
        if (previous?.let { entry ->
                entry.generation == generation &&
                    entry.operationIds == operationIds &&
                    entry.job.isActive
            } == true
        ) {
            job.cancel()
            false
        } else {
            previous?.job?.cancel()
            convergenceJobs[songKey] = ConvergenceEntry(
                generation = generation,
                operationIds = operationIds,
                job = job
            )
            true
        }
    }

    /** 只移除仍由 [job] 持有的登记，避免旧任务结束时清掉替代任务 */
    fun releaseConvergence(songKey: String, job: Job) {
        synchronized(convergenceJobs) {
            val current = convergenceJobs[songKey]
            if (current?.job == job) {
                convergenceJobs.remove(songKey)
            }
        }
    }

    private data class ConvergenceEntry(
        val generation: Long?,
        val operationIds: Set<String>,
        val job: Job
    )
}
