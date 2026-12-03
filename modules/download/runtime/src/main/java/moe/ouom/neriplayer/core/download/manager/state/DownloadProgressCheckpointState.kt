package moe.ouom.neriplayer.core.download.manager.state

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.ActiveProgressCheckpointBinding
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.PendingProgressCheckpoint
import moe.ouom.neriplayer.core.download.policy.PendingWorkingProgressSnapshot
import moe.ouom.neriplayer.core.player.download.progress.DownloadProgressProjectionStore

/**
 * 下载进度投影与检查点：最新进度、每首歌当前的检查点绑定、待合并写入的检查点与写入任务，
 * 以及启动时一次性建立的工作文件进度快照
 */
internal class DownloadProgressCheckpointState {
    val latestProgressStore = DownloadProgressProjectionStore()

    private val bindings = ConcurrentHashMap<String, ActiveProgressCheckpointBinding>()

    private val checkpointLock = Any()
    private val pendingCheckpoints = linkedMapOf<String, PendingProgressCheckpoint>()
    private var checkpointWriterJob: Job? = null

    private val workingSnapshotLock = Any()
    private val workingSnapshotLoaded = AtomicBoolean(false)

    @Volatile
    var pendingWorkingProgressSnapshot = PendingWorkingProgressSnapshot.Empty
        private set

    fun binding(songKey: String): ActiveProgressCheckpointBinding? = bindings[songKey]

    fun bind(songKey: String, binding: ActiveProgressCheckpointBinding) {
        bindings[songKey] = binding
    }

    /** 只解除仍是 [binding] 的绑定，新 attempt 的绑定保持不变 */
    fun unbind(songKey: String, binding: ActiveProgressCheckpointBinding): Boolean =
        bindings.remove(songKey, binding)

    /** 同一 key 只保留最新检查点；没有活跃写入任务时在锁内调用 [launchWriter] */
    fun enqueueCheckpoint(
        key: String,
        checkpoint: PendingProgressCheckpoint,
        launchWriter: () -> Job
    ) {
        synchronized(checkpointLock) {
            pendingCheckpoints[key] = checkpoint
            if (checkpointWriterJob?.isActive != true) {
                checkpointWriterJob = launchWriter()
            }
        }
    }

    /** 取走全部待写检查点；为空时在同一临界区注销写入任务并返回 null */
    fun drainCheckpointsOrRetireWriter(): List<PendingProgressCheckpoint>? =
        synchronized(checkpointLock) {
            if (pendingCheckpoints.isEmpty()) {
                checkpointWriterJob = null
                return null
            }
            pendingCheckpoints.values.toList().also {
                pendingCheckpoints.clear()
            }
        }

    fun hasPendingCheckpoints(): Boolean = synchronized(checkpointLock) {
        pendingCheckpoints.isNotEmpty()
    }

    fun retireCheckpointWriter() {
        synchronized(checkpointLock) {
            checkpointWriterJob = null
        }
    }

    /**
     * 双重检查只加载一次工作文件快照；[load] 返回 null 表示本次未完整读取，
     * 不标记已加载并返回空快照，让后续调用重试
     */
    fun loadPendingWorkingProgressSnapshotOnce(
        load: () -> PendingWorkingProgressSnapshot?
    ): PendingWorkingProgressSnapshot {
        if (workingSnapshotLoaded.get()) {
            return pendingWorkingProgressSnapshot
        }
        return synchronized(workingSnapshotLock) {
            if (workingSnapshotLoaded.get()) {
                return@synchronized pendingWorkingProgressSnapshot
            }
            val loaded = load() ?: return@synchronized PendingWorkingProgressSnapshot.Empty
            pendingWorkingProgressSnapshot = loaded
            workingSnapshotLoaded.set(true)
            loaded
        }
    }
}
