package moe.ouom.neriplayer.core.download

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.presentation.QueuedDownloadRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

internal data class ActiveProgressCheckpointBinding(
    val operationId: String,
    val attemptId: Long,
    val admissionTicket: Long? = null
) {
    // 随本次执行解绑释放，重试即使复用 attempt 也要重新确认检查点
    @Volatile
    var lastPersisted: DownloadProgress? = null
}

internal data class PendingProgressCheckpoint(
    val context: Context,
    val progress: DownloadProgress,
    val binding: ActiveProgressCheckpointBinding
)

/** 队列持久化完成前不让新 operation 进入运行态 */
internal data class StagedPendingDownloadQueue(
    val operationIds: List<String>,
    val skippedSongKeys: Set<String>,
    val operationIdsBySongKey: Map<String, String> = emptyMap(),
    val operationRequestsBySongKey: Map<String, DownloadExecutionRequest> = emptyMap()
)

internal data class PreparedConfirmedDownload(
    val artifactClaim: ManagedDownloadArtifactClaim?,
    val requiresFinalizationRecovery: Boolean,
    val acquiredLeaseId: String?,
    val attemptId: Long,
    val userInitiated: Boolean,
    val isBatchOperation: Boolean,
    val requiresFreshTransfer: Boolean
)

internal class BatchDownloadSession(
    val context: Context,
    val requestedSongs: List<SongItem>,
    val sourceSongCount: Int,
    val cleanupBeforeStart: Boolean,
    val requestGeneration: Long,
    val admissionTicket: Long,
    val deferForNetworkPolicy: Boolean,
    val userInitiated: Boolean,
    val operationIdsBySongKey: Map<String, String>,
    val operationRequestsBySongKey: Map<String, DownloadExecutionRequest>,
    val batchPresentationId: Long,
    val durableBatchIdentity: DownloadBatchIdentity? = null,
    val initialDownloadLibrarySnapshot:
        DownloadLibrarySnapshot? = null
) {
    val pendingSongs = mutableListOf<QueuedDownloadRequest>()
    val handedOffSongKeys = mutableSetOf<String>()
    val scheduledSongKeys = mutableSetOf<String>()
    val operationStatesBySongKey = linkedMapOf<String, String>()
    var shouldYieldToSharedPump = false
    val artifactClaims = linkedMapOf<String, ManagedDownloadArtifactClaim?>()
    val artifactLeaseIdsBySongKey = linkedMapOf<String, String>()
    val scheduleMetadataBySongKey = linkedMapOf<String, BatchOperationScheduleMetadata>()
    val preparedAttemptIds = linkedMapOf<String, Long>()
    val settledSongKeys = mutableSetOf<String>()
    val settledAttemptIds = linkedMapOf<String, Long>()
    val optimisticDownloadedSongs = mutableListOf<DownloadedSong>()
    var skippedLocalSongs = 0
    var preparedQueuedSongs = 0

    fun enqueue(song: SongItem, attemptId: Long, operationId: String) {
        preparedQueuedSongs++
        pendingSongs += QueuedDownloadRequest(
            song = song,
            attemptId = attemptId,
            operationId = operationId
        )
    }
}

internal data class PreparedBatchArtifact(
    val operationId: String,
    val artifactClaim: ManagedDownloadArtifactClaim?,
    val requiresFinalizationRecovery: Boolean,
    val acquiredLeaseId: String?,
    val attemptId: Long?
)

internal data class BatchOperationScheduleMetadata(
    val operationId: String,
    val preserveStaging: Boolean,
    val requiresWifiNetwork: Boolean,
    val attemptId: Long?,
    val artifactLeaseId: String,
    val userInitiated: Boolean,
    val downloadAudioQuality: DownloadAudioQualitySelection?
)

/**
 * 允许长网络阶段暂时让出歌曲锁
 *
 * 同一首歌的状态检查仍在锁内进行，但 DNS、socket 读取和旧任务取消收敛不能
 * 占住这把锁，否则取消后的新代次会一直等到旧网络超时才有机会开始
 */
internal class ReleasableSongExecutionLockScope(
    private val mutex: Mutex
) {
    private var held = true

    suspend fun <T> withoutSongExecutionLock(block: suspend () -> T): T {
        check(held) { "song execution lock is already released" }
        mutex.unlock()
        held = false
        return try {
            block()
        } finally {
            // 取消也必须先重新取得锁，保证外层 finally 不会把新代次留在无序状态
            withContext(NonCancellable) {
                mutex.lock()
                held = true
            }
        }
    }

    fun close() {
        if (held) {
            held = false
            mutex.unlock()
        }
    }
}
