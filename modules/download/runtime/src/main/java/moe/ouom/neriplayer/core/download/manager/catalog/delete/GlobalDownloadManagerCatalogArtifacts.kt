package moe.ouom.neriplayer.core.download.manager.catalog.delete

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactRemovalResult
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadSongDeletePlan
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal suspend fun removeManagedDownloadArtifacts(
    context: Context,
    songName: String,
    storedAudio: StoredEntry?,
    explicitReferences: List<String> = emptyList(),
    useCachedSnapshotOnly: Boolean = false
): ManagedDownloadArtifactRemovalResult {
    return ManagedDownloadStorage.removeArtifacts(
        context = context,
        songName = songName,
        storedAudio = storedAudio,
        explicitReferences = explicitReferences,
        useCachedSnapshotOnly = useCachedSnapshotOnly,
        logger = { message -> NPLogger.d(TAG, message) }
    )
}

internal suspend fun buildManagedDownloadDeletePlans(
    context: Context,
    songs: List<DownloadedSong>
): List<ManagedDownloadSongDeletePlan> {
    return ManagedDownloadStorage.buildDeletePlans(context, songs)
}

internal class DownloadCatalogArtifacts(
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator
) {
    internal suspend fun markDownloadArtifactFinalized(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        leaseId: String?
    ): Boolean {
        return runCatching {
            managedDownloadArtifactCoordinator.markFinalized(
                context = context,
                song = song,
                storedAudio = storedAudio,
                expectedLeaseId = leaseId
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "写入下载 artifact 完成状态失败: ${error.message}", error)
        }.getOrNull()?.isApplied == true
    }

    internal suspend fun markDownloadArtifactRetryable(
        context: Context,
        song: SongItem,
        leaseId: String?,
        errorCode: String
    ) {
        runCatching {
            managedDownloadArtifactCoordinator.markRetryable(
                context = context,
                song = song,
                expectedLeaseId = leaseId,
                errorCode = errorCode
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "写入下载 artifact 重试状态失败: ${error.message}", error)
        }
    }

    internal suspend fun markDownloadArtifactWaitingForStorage(
        context: Context,
        song: SongItem,
        leaseId: String?,
        errorCode: String
    ) {
        try {
            managedDownloadArtifactCoordinator.markWaitingForStorage(
                context = context,
                song = song,
                expectedLeaseId = leaseId,
                errorCode = errorCode
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(TAG, "写入下载 artifact 空间等待状态失败: ${error.message}", error)
        }
    }

    internal suspend fun markDownloadArtifactRepairRequired(
        context: Context,
        song: SongItem,
        leaseId: String?,
        errorCode: String
    ) {
        runCatching {
            managedDownloadArtifactCoordinator.markRepairRequired(
                context = context,
                song = song,
                expectedLeaseId = leaseId,
                errorCode = errorCode
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "写入下载 artifact 修复状态失败: ${error.message}", error)
        }
    }

    internal suspend fun markDownloadArtifactMissingConfirmed(
        context: Context,
        song: SongItem,
        errorCode: String?
    ) {
        runCatching {
            managedDownloadArtifactCoordinator.markMissingConfirmed(
                context = context,
                song = song,
                errorCode = errorCode
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "写入下载 artifact 缺失确认状态失败: ${error.message}", error)
        }
    }

    internal fun handOffDownloadArtifactLeaseToTaskClear(
        context: Context,
        songKey: String,
        operationId: String?,
        expectedLeaseId: String
    ): Boolean {
        if (
            !PersistentDownloadClearFenceStore.hasPersistedFence(context) ||
                !PersistentDownloadClearFenceStore.isTaskProgressActive(context) ||
                !PersistentDownloadClearFenceStore.isBlocked(
                    context = context,
                    stableKey = songKey,
                    operationId = operationId
                )
        ) {
            return false
        }
        executionState.releaseArtifactLease(songKey, expectedLeaseId)
        return true
    }

    internal suspend fun releaseDownloadArtifactClaim(
        context: Context,
        song: SongItem,
        expectedLeaseId: String
    ) {
        val songKey = song.stableKey()
        executionState.releaseArtifactLease(songKey, expectedLeaseId)
        suspend fun persistCancellation() {
            val settled = managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                context = context,
                song = song,
                expectedLeaseId = expectedLeaseId,
                requestedState = ManagedDownloadArtifactState.CANCELLED,
                errorCode = "USER_CANCELLED"
            )
            if (!settled) {
                NPLogger.d(
                    TAG,
                    "取消时未找到匹配 artifact lease，保留当前根对账: " +
                        "song=$songKey"
                )
            }
        }
        try {
            if (PersistentDownloadClearFenceStore.isActive(context)) {
                // 清空期间取消回调也要把 artifact 状态落盘，避免重启后重新出现旧任务
                withContext(NonCancellable) {
                    persistCancellation()
                }
            } else {
                persistCancellation()
            }
        } catch (error: CancellationException) {
            if (!PersistentDownloadClearFenceStore.isActive(context)) {
                throw error
            }
            // 栅栏刚在 Provider 调用期间生效时，补一次不可取消的持久化
            try {
                withContext(NonCancellable) {
                    persistCancellation()
                }
            } catch (retryError: CancellationException) {
                NPLogger.w(
                    TAG,
                    "清空期间 artifact 取消状态未确认，保留恢复凭据: " +
                        "song=$songKey, error=${retryError.message}",
                    retryError
                )
            } catch (retryError: Exception) {
                NPLogger.w(
                    TAG,
                    "清空期间 artifact 取消状态未确认，保留恢复凭据: " +
                        "song=$songKey, error=${retryError.message}",
                    retryError
                )
            }
        } catch (error: Exception) {
            NPLogger.w(TAG, "释放下载 artifact lease 失败: ${error.message}", error)
        }
    }

    internal suspend fun releaseDownloadArtifactAfterExecutionOwnershipLoss(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedLeaseId: String,
        boundedRoomWait: Boolean = false
    ) {
        if (
            !boundedRoomWait &&
                handOffDownloadArtifactLeaseToTaskClear(
                    context = context,
                    songKey = song.stableKey(),
                    operationId = operationId,
                    expectedLeaseId = expectedLeaseId
                )
        ) {
            return
        }
        val operationState = if (boundedRoomWait) {
            withDownloadClearRoomTimeout(
                operation = "read artifact ownership operation state"
            ) {
                DownloadExecutionRoomStore.state(context, operationId)
            }
        } else {
            DownloadExecutionRoomStore.state(context, operationId)
        }
        val stoppedByUser = if (boundedRoomWait) {
            withDownloadClearRoomTimeout(
                operation = "read artifact ownership stop marker"
            ) {
                DownloadExecutionRoomStore.isStopped(context, operationId)
            }
        } else {
            DownloadExecutionRoomStore.isStopped(context, operationId)
        }
        val preserveForResume = operationState == "RETRYABLE" || stoppedByUser
        if (preserveForResume) {
            markDownloadArtifactRetryable(
                context = context,
                song = song,
                leaseId = expectedLeaseId,
                errorCode = "EXECUTION_OWNERSHIP_LOST"
            )
            executionState.releaseArtifactLease(song.stableKey(), expectedLeaseId)
        } else {
            releaseDownloadArtifactClaim(context, song, expectedLeaseId)
        }
    }
}
