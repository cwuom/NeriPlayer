package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationHeaderRow
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionRoomCancellationRequests(
    private val cancellation: DownloadExecutionRoomCancellationStore
) {
    internal suspend fun requestCancelImpl(context: Context, operationId: String): Boolean {
        val database = NeriUserDataDatabase.getInstance(context)
        val dao = database.downloadOperationDao()
        if (
            dao.transitionState(
                operationId = operationId,
                expectedStates = CANCELABLE_OPERATION_STATES,
                state = "CANCEL_REQUESTED",
                updatedAtMs = System.currentTimeMillis(),
                errorCode = "USER_CANCELLED"
            ) > 0
        ) {
            return true
        }
        if (
            dao.requestStoppedCancellation(
                operationId = operationId,
                updatedAtMs = System.currentTimeMillis()
            ) > 0
        ) {
            return true
        }
        return dao.requestCommitBoundaryStop(
            operationId = operationId,
            expectedStates = COMMIT_BOUNDARY_CANCEL_STATES,
            updatedAtMs = System.currentTimeMillis()
        ) > 0
    }

    internal suspend fun requestCancelImpl(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean {
        val dao = database.downloadOperationDao()
        if (
            dao.transitionState(
                operationId = operationId,
                expectedStates = CANCELABLE_OPERATION_STATES,
                state = "CANCEL_REQUESTED",
                updatedAtMs = updatedAtMs,
                errorCode = "USER_CANCELLED"
            ) > 0
        ) {
            return true
        }
        if (
            dao.requestStoppedCancellation(
                operationId = operationId,
                updatedAtMs = updatedAtMs
            ) > 0
        ) {
            return true
        }
        return dao.requestCommitBoundaryStop(
            operationId = operationId,
            expectedStates = COMMIT_BOUNDARY_CANCEL_STATES,
            updatedAtMs = updatedAtMs
        ) > 0
    }

    internal suspend fun requestCancelForStableKeysBeforeImpl(
        context: Context,
        boundaries: Collection<CancellationBoundary>,
        excludedOperationIds: Collection<String> = emptySet(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> {
        val boundaryByKey = boundaries.asSequence()
            .map { boundary ->
                boundary.stableKey.trim() to boundary.createdAtMsAtMost.coerceAtLeast(0L)
            }
            .filter { (stableKey, _) -> stableKey.isNotBlank() }
            .groupBy({ (stableKey, _) -> stableKey }, { (_, cutoff) -> cutoff })
            .mapValues { (_, cutoffs) -> cutoffs.maxOrNull() ?: 0L }
        if (boundaryByKey.isEmpty()) return emptySet()
        val excludedIds = excludedOperationIds
            .asSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val headers = boundaryByKey.keys
                .toList()
                .chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                .flatMap { stableKeyChunk ->
                    dao.findAllHeadersByStableKeysAnyLibrary(
                        stableKeys = stableKeyChunk,
                        states = CANCELLATION_CANDIDATE_OPERATION_STATES
                    )
                }
            val eligibleHeaders = headers.filter { header ->
                header.operationId !in excludedIds &&
                    header.createdAtMs <= (boundaryByKey[header.stableKey] ?: -1L)
            }
            val cancelIds = eligibleHeaders
                .filter { header ->
                    header.state in setOf(
                        "PENDING_QUEUE",
                        "QUEUED",
                        WAITING_STORAGE_MUTATION_OPERATION_STATE,
                        "RUNNING",
                        "STOPPED",
                        "RETRYABLE"
                    ) && !header.stopRequestedByUser
                }
                .map(DownloadOperationHeaderRow::operationId)
                .distinct()
            val commitBoundaryIds = eligibleHeaders
                .filter { header ->
                    header.state in setOf(
                        "COMMITTING",
                        "CORE_COMMITTED",
                        "ASSETS_ENRICHING",
                        "DEGRADED_COMPLETE"
                    ) && !header.stopRequestedByUser
                }
                .map(DownloadOperationHeaderRow::operationId)
                .distinct()
            val updatedAtMs = System.currentTimeMillis()
            cancelIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
                dao.requestCancellations(chunk, updatedAtMs)
            }
            commitBoundaryIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
                dao.requestCommitBoundaryCancellations(chunk, updatedAtMs)
            }
            (cancelIds + commitBoundaryIds).toSet()
        }
    }

    internal suspend fun purgeCancelledImpl(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return
        listOf("CANCEL_REQUESTED", "CANCELLED").forEach { state ->
            cancellation.deleteByStateAndStableKeys(
                context = context,
                state = state,
                stableKeys = keys,
                database = database
            )
        }
    }

    internal suspend fun purgeCancelledOperationIdsImpl(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int {
        val ids = operationIds.map(String::trim).filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) return 0
        val eligibleIds = ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).flatMap { chunk ->
            database.downloadOperationDao()
                .findAllHeadersByOperationIds(chunk)
                .filter { header -> header.state in setOf("CANCEL_REQUESTED", "CANCELLED") }
                .map(DownloadOperationHeaderRow::operationId)
        }
        return deleteOperationsWithAdmissions(database, eligibleIds)
    }
}
