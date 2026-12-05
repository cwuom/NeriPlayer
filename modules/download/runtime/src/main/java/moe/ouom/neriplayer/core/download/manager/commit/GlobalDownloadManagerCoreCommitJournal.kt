package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.persistence.CoreCommitJournalRecovery
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.policy.commit.shouldAcceptOrphanCoreCommit
import moe.ouom.neriplayer.data.model.SongItem

internal suspend fun grantCoreCommit(
    context: Context,
    song: SongItem,
    songKey: String,
    normalizedOperationId: String?,
    operationState: String?,
    expectedAttemptId: Long?
): Boolean {
    if (
        normalizedOperationId != null &&
            operationState != null &&
            !isDurableCoreOperationState(operationState)
    ) {
        val commitAdmission = when (operationState) {
            "COMMITTING",
            WAITING_STORAGE_MUTATION_OPERATION_STATE,
            "RETRYABLE",
            "STOPPED" -> {
                val recovery = DownloadExecutionRoomStore.reconcileCoreCommitJournal(
                    context = context,
                    operationId = normalizedOperationId,
                    stableKey = songKey,
                    expectedAttemptId = expectedAttemptId,
                    coreMetadataDurable = false
                )
                when (recovery.outcome) {
                    CoreCommitJournalRecovery.Outcome.COMMITTED,
                    CoreCommitJournalRecovery.Outcome.PREPARED -> true

                    CoreCommitJournalRecovery.Outcome.MISSING,
                    CoreCommitJournalRecovery.Outcome.BLOCKED -> {
                        NPLogger.w(
                            TAG,
                            "operation journal core commit 恢复被阻止: " +
                                "song=${song.name}, operationId=$normalizedOperationId, " +
                                "state=${recovery.state}, " +
                                "stopRequested=${recovery.stopRequestedByUser}"
                        )
                        false
                    }
                }
            }

            else -> DownloadExecutionRoomStore.markCommitting(
                context,
                normalizedOperationId
            )
        }
        if (!commitAdmission) {
            NPLogger.w(
                TAG,
                "operation journal 未确认进入 COMMITTING，保留音频等待恢复: " +
                    "song=${song.name}, operationId=$normalizedOperationId, " +
                    "state=$operationState"
            )
            return false
        }
    }
    return true
}

internal suspend fun commitCoreJournal(
    context: Context,
    song: SongItem,
    songKey: String,
    normalizedOperationId: String?,
    expectedAttemptId: Long?,
    allowMissingTask: Boolean,
    coreMetadataDurable: Boolean
): Boolean {
    return normalizedOperationId?.let { id ->
        if (DownloadExecutionRoomStore.markCoreCommitted(context, id)) {
            true
        } else {
            val recovery = DownloadExecutionRoomStore.reconcileCoreCommitJournal(
                context = context,
                operationId = id,
                stableKey = songKey,
                expectedAttemptId = expectedAttemptId,
                coreMetadataDurable = coreMetadataDurable
            )
            when (recovery.outcome) {
                CoreCommitJournalRecovery.Outcome.COMMITTED -> {
                    true
                }

                CoreCommitJournalRecovery.Outcome.PREPARED -> {
                    false
                }

                CoreCommitJournalRecovery.Outcome.MISSING -> {
                    val accepted = shouldAcceptOrphanCoreCommit(
                        allowMissingTask = allowMissingTask,
                        operationState = recovery.state,
                        coreMetadataDurable = coreMetadataDurable
                    )
                    if (accepted) {
                        NPLogger.i(
                            TAG,
                            "operation journal 已清空但 core 凭据完整，按孤儿音频收尾: " +
                                "song=${song.name}, operationId=$id"
                        )
                    }
                    accepted
                }

                CoreCommitJournalRecovery.Outcome.BLOCKED -> {
                    NPLogger.w(
                        TAG,
                        "core metadata 已写入但 operation journal 被取消或阻止: " +
                            "song=${song.name}, operationId=$id, " +
                            "state=${recovery.state}, " +
                            "stopRequested=${recovery.stopRequestedByUser}"
                    )
                    false
                }
            }
        }
    } ?: true
}
