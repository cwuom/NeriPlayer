package moe.ouom.neriplayer.core.download.execution.persistence.recovery

import moe.ouom.neriplayer.core.download.execution.persistence.COMMIT_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.CORE_COMMITTED_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.CORE_COMMIT_BLOCKED_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.CORE_COMMIT_RECOVERY_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.CORE_COMMIT_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.CoreCommitJournalRecovery
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomAccess
import moe.ouom.neriplayer.core.download.execution.persistence.EXPLICIT_RESUME_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.EXPLICIT_STOP_RESTORE_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.HOST_ADMISSION_PROCESS_TOKEN
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
import moe.ouom.neriplayer.core.download.execution.persistence.StateEntry
import moe.ouom.neriplayer.core.download.execution.persistence.invalidateMalformedPayloadInTransaction
import moe.ouom.neriplayer.core.download.execution.persistence.resolveProcessExitRecoveryState
import moe.ouom.neriplayer.core.download.execution.persistence.transitionStateInRoom
import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationHeaderRow
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionRoomRecoveryStore(
    private val access: DownloadExecutionRoomAccess
) {
    internal suspend fun markCoreCommittedImpl(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedOperationId = normalizeDownloadOperationId(operationId) ?: return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            dao.findHeader(normalizedOperationId) ?: return@withTransaction false
            val changed = dao.markCoreCommitted(
                operationId = normalizedOperationId,
                expectedStates = CORE_COMMIT_SOURCE_STATES,
                updatedAtMs = System.currentTimeMillis()
            ) > 0
            val currentState = dao.findState(normalizedOperationId)
            changed || currentState in CORE_COMMITTED_STATES
        }
    }

    internal suspend fun reconcileCoreCommitJournalImpl(
        context: Context,
        operationId: String,
        stableKey: String? = null,
        expectedAttemptId: Long? = null,
        coreMetadataDurable: Boolean = false,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): CoreCommitJournalRecovery {
        val normalizedOperationId = operationId.trim().takeIf(String::isNotBlank)
            ?: return CoreCommitJournalRecovery(
                outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                state = null,
                stopRequestedByUser = false
            )
        val normalizedStableKey = stableKey?.trim()?.takeIf(String::isNotBlank)
        val normalizedAttemptId = expectedAttemptId?.takeIf { it > 0L }
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            var current = dao.findHeader(normalizedOperationId)
                ?: return@withTransaction CoreCommitJournalRecovery(
                    outcome = CoreCommitJournalRecovery.Outcome.MISSING,
                    state = null,
                    stopRequestedByUser = false
                )
            repeat(2) {
                if (
                    normalizedStableKey != null &&
                        current.stableKey != normalizedStableKey
                ) {
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                        state = current.state,
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                val decoded = access.readRequestFromHeader(dao, current)
                val request = decoded.request ?: run {
                    if (decoded.payloadWasRead) {
                        invalidateMalformedPayloadInTransaction(database, current)
                    }
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                        state = current.state,
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                val requestStableKey = request.song.stableKey()
                if (
                    requestStableKey != current.stableKey ||
                        normalizedStableKey != null && requestStableKey != normalizedStableKey ||
                        normalizedAttemptId != null &&
                            request.attemptId != null &&
                            request.attemptId != normalizedAttemptId
                ) {
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                        state = current.state,
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                if (current.state in CORE_COMMITTED_STATES) {
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.COMMITTED,
                        state = current.state,
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                if (current.state in CORE_COMMIT_BLOCKED_STATES) {
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                        state = current.state,
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                if (
                    current.stopRequestedByUser &&
                        current.state != "COMMITTING"
                ) {
                    return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                        state = current.state,
                        stopRequestedByUser = true
                    )
                }
                reconcileCoreCommitState(dao, current, normalizedOperationId, coreMetadataDurable)
                    ?.let { return@withTransaction it }
                current = dao.findHeader(normalizedOperationId)
                    ?: return@withTransaction CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.MISSING,
                        state = null,
                        stopRequestedByUser = false
                    )
            }
            CoreCommitJournalRecovery(
                outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                state = current.state,
                stopRequestedByUser = current.stopRequestedByUser
            )
        }
    }

    private suspend fun reconcileCoreCommitState(
        dao: DownloadOperationDao,
        current: DownloadOperationHeaderRow,
        normalizedOperationId: String,
        coreMetadataDurable: Boolean
    ): CoreCommitJournalRecovery? {
        if (current.state == "COMMITTING") {
            if (!coreMetadataDurable) {
                return CoreCommitJournalRecovery(
                    outcome = CoreCommitJournalRecovery.Outcome.PREPARED,
                    state = current.state,
                    stopRequestedByUser = current.stopRequestedByUser
                )
            }
            if (
                dao.markCoreCommitted(
                    operationId = normalizedOperationId,
                    expectedStates = CORE_COMMIT_SOURCE_STATES,
                    updatedAtMs = System.currentTimeMillis()
                ) > 0
            ) {
                return CoreCommitJournalRecovery(
                    outcome = CoreCommitJournalRecovery.Outcome.COMMITTED,
                    state = "CORE_COMMITTED",
                    stopRequestedByUser = current.stopRequestedByUser
                )
            }
        } else if (current.state in CORE_COMMIT_RECOVERY_SOURCE_STATES) {
            if (
                dao.transitionState(
                    operationId = normalizedOperationId,
                    expectedStates = listOf(current.state),
                    state = "COMMITTING",
                    updatedAtMs = System.currentTimeMillis(),
                    errorCode = "CORE_COMMIT_RECOVERY"
                ) > 0
            ) {
                if (!coreMetadataDurable) {
                    return CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.PREPARED,
                        state = "COMMITTING",
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
                if (
                    dao.markCoreCommitted(
                        operationId = normalizedOperationId,
                        expectedStates = CORE_COMMIT_SOURCE_STATES,
                        updatedAtMs = System.currentTimeMillis()
                    ) > 0
                ) {
                    return CoreCommitJournalRecovery(
                        outcome = CoreCommitJournalRecovery.Outcome.COMMITTED,
                        state = "CORE_COMMITTED",
                        stopRequestedByUser = current.stopRequestedByUser
                    )
                }
            }
        } else {
            return CoreCommitJournalRecovery(
                outcome = CoreCommitJournalRecovery.Outcome.BLOCKED,
                state = current.state,
                stopRequestedByUser = current.stopRequestedByUser
            )
        }
        return null
    }

    internal suspend fun markCommittingImpl(context: Context, operationId: String): Boolean {
        return transitionStateInRoom(
            context = context,
            operationId = operationId,
            expectedStates = COMMIT_SOURCE_STATES,
            requestedState = "COMMITTING",
            errorCode = null
        )
    }

    internal suspend fun markUserRequestedProcessExitOperationsImpl(
        context: Context,
        entries: Collection<StateEntry>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> {
        val requests = entries
            .filter { entry -> entry.request.userInitiated }
            .distinctBy { entry -> entry.request.operationId }
        if (requests.isEmpty()) return emptySet()
        val nowMs = System.currentTimeMillis()
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            requests.mapNotNullTo(linkedSetOf()) { entry ->
                val operationId = entry.request.operationId
                val stableKey = entry.request.song.stableKey()
                val header = dao.findHeader(operationId)
                    ?.takeIf { it.stableKey == stableKey }
                    ?.takeUnless { it.stopRequestedByUser }
                    ?: return@mapNotNullTo null
                val requeueState = resolveProcessExitRecoveryState(header.state)
                val requeued = requeueState != null && dao.requeueAfterProcessExit(
                    operationId = operationId,
                    stableKey = stableKey,
                    updatedAtMs = nowMs
                ) > 0
                val released = if (requeued) {
                    true
                } else if (header.state in IN_FLIGHT_OPERATION_STATES) {
                    dao.releaseAfterProcessExit(
                        operationId = operationId,
                        stableKey = stableKey,
                        updatedAtMs = nowMs
                    ) > 0
                } else {
                    false
                }
                stableKey.takeIf { released }
            }
        }
    }

    internal suspend fun requeueOrphanedRunningOperationsImpl(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val orphaned = dao.findOrphanedRunningOperationIdentities(
                processToken = HOST_ADMISSION_PROCESS_TOKEN
            )
            if (orphaned.isEmpty()) {
                return@withTransaction emptySet()
            }
            val requeued = dao.requeueOrphanedRunningOperations(
                processToken = HOST_ADMISSION_PROCESS_TOKEN,
                updatedAtMs = System.currentTimeMillis()
            )
            if (requeued <= 0) {
                emptySet()
            } else {
                orphaned.mapTo(linkedSetOf()) { identity -> identity.stableKey }
            }
        }
    }

    internal suspend fun rearmRetryableOperationsAfterProcessRestartImpl(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val retryable = dao.findRestartRearmableRetryOperationIdentities(
                processToken = HOST_ADMISSION_PROCESS_TOKEN
            )
            if (retryable.isEmpty()) {
                return@withTransaction emptySet()
            }
            val rearmed = dao.rearmRetryableOperationsAfterProcessRestart(
                processToken = HOST_ADMISSION_PROCESS_TOKEN,
                updatedAtMs = System.currentTimeMillis()
            )
            if (rearmed <= 0) {
                emptySet()
            } else {
                retryable.mapTo(linkedSetOf()) { identity -> identity.stableKey }
            }
        }
    }

    internal suspend fun clearRetryDeadlinesForImmediateRecoveryImpl(
        database: NeriUserDataDatabase
    ): Set<String> {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val retryable = dao.findImmediateRecoveryRetryOperationIdentities()
            if (retryable.isEmpty()) {
                return@withTransaction emptySet()
            }
            val rearmed = dao.clearRetryDeadlinesForImmediateRecovery(
                updatedAtMs = System.currentTimeMillis()
            )
            if (rearmed <= 0) {
                emptySet()
            } else {
                retryable.mapTo(linkedSetOf()) { identity -> identity.stableKey }
            }
        }
    }

    internal suspend fun clearUserStopForFreshStartImpl(
        context: Context,
        stableKeys: Collection<String>
    ): Boolean {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return false
        val dao = NeriUserDataDatabase.getInstance(context).downloadOperationDao()
        val updatedAtMs = System.currentTimeMillis()
        return keys.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).sumOf { chunk ->
            dao.clearUserStopForFreshStartAnyLibrary(
                stableKeys = chunk,
                updatedAtMs = updatedAtMs
            )
        } > 0
    }

    internal suspend fun prepareExplicitResumeImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        return database.downloadOperationDao().prepareExplicitResume(
            operationId = operationId,
            stableKey = normalizedKey,
            expectedStates = EXPLICIT_RESUME_SOURCE_STATES,
            updatedAtMs = System.currentTimeMillis()
        ) > 0
    }

    internal suspend fun prepareExplicitResumesForStableKeysImpl(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int {
        val normalizedKeys = stableKeys.map(String::trim).filter(String::isNotBlank).toSet()
        if (normalizedKeys.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            dao.findUserStoppedHeaders()
                .filter { header -> header.stableKey in normalizedKeys }
                .sumOf { header ->
                    dao.prepareExplicitResume(
                        operationId = header.operationId,
                        stableKey = header.stableKey,
                        expectedStates = EXPLICIT_RESUME_SOURCE_STATES,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
        }
    }

    internal suspend fun restoreExplicitStopImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        return database.downloadOperationDao().restoreExplicitStop(
            operationId = operationId,
            stableKey = normalizedKey,
            expectedStates = EXPLICIT_STOP_RESTORE_SOURCE_STATES,
            updatedAtMs = System.currentTimeMillis(),
            errorCode = errorCode
        ) > 0
    }

    suspend fun markStopped(context: Context, operationId: String): Boolean {
        return NeriUserDataDatabase.getInstance(context).downloadOperationDao()
            .requestUserStop(
                operationId = operationId,
                updatedAtMs = System.currentTimeMillis()
            ) > 0
    }
}

internal suspend fun clearUserStopForStableKeysInRoom(
    context: Context,
    stableKeys: Collection<String>
): Boolean {
    val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
    if (keys.isEmpty()) return false
    val dao = NeriUserDataDatabase.getInstance(context).downloadOperationDao()
    val updatedAtMs = System.currentTimeMillis()
    return keys.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).sumOf { chunk ->
        dao.clearUserStopForStableKeysAnyLibrary(
            stableKeys = chunk,
            updatedAtMs = updatedAtMs
        )
    } > 0
}
