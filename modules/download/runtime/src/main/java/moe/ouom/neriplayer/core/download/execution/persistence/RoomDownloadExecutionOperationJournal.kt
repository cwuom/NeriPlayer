package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.persistence.recovery.DownloadExecutionRoomRecoveryStore
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest

private const val ACTIVE_STATE = "QUEUED"

internal class RoomDownloadExecutionOperationJournal(
    private val reads: DownloadExecutionRoomReadStore,
    private val writes: DownloadExecutionRoomWriteStore,
    private val cancellation: DownloadExecutionRoomCancellationStore,
    private val cancellationRequests: DownloadExecutionRoomCancellationRequests,
    private val status: DownloadExecutionRoomStatusStore,
    private val recovery: DownloadExecutionRoomRecoveryStore,
    private val admissions: DownloadExecutionRoomHostAdmissionStore
) : DownloadExecutionOperationJournal {
    override fun save(context: Context, request: DownloadExecutionRequest) {
        runBlocking(Dispatchers.IO) {
            writes.upsertImpl(
                context = context,
                request = request,
                state = ACTIVE_STATE
            )
        }
    }

    override suspend fun saveSuspending(context: Context, request: DownloadExecutionRequest) {
        writes.upsertImpl(
            context = context,
            request = request,
            state = ACTIVE_STATE
        )
    }

    override fun read(context: Context, operationId: String): DownloadExecutionRequest? {
        return runBlocking(Dispatchers.IO) {
            reads.read(context, operationId)
        }
    }

    override suspend fun readSuspending(
        context: Context,
        operationId: String
    ): DownloadExecutionRequest? {
        return reads.read(context, operationId)
    }

    override fun remove(context: Context, operationId: String) {
        runBlocking(Dispatchers.IO) {
            writes.delete(context, operationId)
        }
    }

    override suspend fun removeSuspending(context: Context, operationId: String) {
        writes.delete(context, operationId)
    }

    override fun markStopped(context: Context, operationId: String) {
        runBlocking(Dispatchers.IO) {
            recovery.markStopped(context, operationId)
        }
    }

    override suspend fun markStoppedSuspending(context: Context, operationId: String) {
        recovery.markStopped(context, operationId)
    }

    override fun isStopped(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            status.isStopped(context, operationId)
        }
    }

    override suspend fun isStoppedSuspending(context: Context, operationId: String): Boolean {
        return status.isStopped(context, operationId)
    }

    override fun isUserCancellationRequested(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            status.isUserCancellationRequested(context, operationId)
        }
    }

    override suspend fun isUserCancellationRequestedSuspending(
        context: Context,
        operationId: String
    ): Boolean {
        return status.isUserCancellationRequested(context, operationId)
    }

    override fun isExplicitResumePending(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            status.isExplicitResumePending(context, operationId)
        }
    }

    override suspend fun isExplicitResumePendingSuspending(
        context: Context,
        operationId: String
    ): Boolean {
        return status.isExplicitResumePending(context, operationId)
    }

    override fun stoppedSongKeys(context: Context): Set<String> {
        return runBlocking(Dispatchers.IO) {
            status.stoppedSongKeys(context)
        }
    }

    override fun listSchedulableForPumpPage(
        context: Context,
        afterCursor: DownloadExecutionPumpCursor?,
        limit: Int
    ): DownloadExecutionPumpPage {
        return runBlocking(Dispatchers.IO) {
            reads.listSchedulableForPumpPage(
                context = context,
                afterCursor = afterCursor,
                limit = limit
            )
        }
    }

    override suspend fun listSchedulableForPumpPageSuspending(
        context: Context,
        afterCursor: DownloadExecutionPumpCursor?,
        limit: Int
    ): DownloadExecutionPumpPage {
        return reads.listSchedulableForPumpPage(
            context = context,
            afterCursor = afterCursor,
            limit = limit
        )
    }

    override fun findOperationIdForSong(context: Context, songKey: String): String? {
        return runBlocking(Dispatchers.IO) {
            cancellation.findOperationIdForSong(context, songKey)
        }
    }

    override fun findOperationIdsForSong(context: Context, songKey: String): List<String> {
        return runBlocking(Dispatchers.IO) {
            cancellation.findOperationIdsForSong(context, songKey)
        }
    }

    override fun updateState(
        context: Context,
        operationId: String,
        state: String,
        errorCode: String?
    ): Boolean {
        return runBlocking(Dispatchers.IO) {
            writes.updateStateImpl(
                context = context,
                operationId = operationId,
                state = state,
                errorCode = errorCode
            )
        }
    }

    override suspend fun updateStateSuspending(
        context: Context,
        operationId: String,
        state: String,
        errorCode: String?
    ): Boolean {
        return writes.updateStateImpl(
            context = context,
            operationId = operationId,
            state = state,
            errorCode = errorCode
        )
    }

    override fun currentState(context: Context, operationId: String): String? {
        return runBlocking(Dispatchers.IO) {
            status.state(context, operationId)
        }
    }

    override suspend fun currentStateSuspending(
        context: Context,
        operationId: String
    ): String? {
        return status.state(context, operationId)
    }

    override fun tryStart(
        context: Context,
        operationId: String,
        allowExistingRunning: Boolean
    ): Boolean {
        return runBlocking(Dispatchers.IO) {
            writes.tryStartImpl(
                context = context,
                operationId = operationId,
                allowExistingRunning = allowExistingRunning
            )
        }
    }

    override suspend fun tryStartSuspending(
        context: Context,
        operationId: String,
        allowExistingRunning: Boolean,
        currentNetworkGeneration: Long?
    ): Boolean {
        return writes.tryStartImpl(
            context = context,
            operationId = operationId,
            allowExistingRunning = allowExistingRunning,
            currentNetworkGeneration = currentNetworkGeneration
        )
    }

    override fun requestCancel(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            cancellationRequests.requestCancelImpl(context, operationId)
        }
    }

    override suspend fun requestCancelSuspending(
        context: Context,
        operationId: String
    ): Boolean {
        return cancellationRequests.requestCancelImpl(context, operationId)
    }

    override fun markCoreCommitted(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            recovery.markCoreCommittedImpl(context, operationId)
        }
    }

    override suspend fun markCoreCommittedSuspending(
        context: Context,
        operationId: String
    ): Boolean {
        return recovery.markCoreCommittedImpl(context, operationId)
    }

    override fun markCommitting(context: Context, operationId: String): Boolean {
        return runBlocking(Dispatchers.IO) {
            recovery.markCommittingImpl(context, operationId)
        }
    }

    override suspend fun markCommittingSuspending(
        context: Context,
        operationId: String
    ): Boolean {
        return recovery.markCommittingImpl(context, operationId)
    }

    override fun pruneTerminalOperations(
        context: Context,
        cutoffMs: Long,
        limit: Int
    ): Int {
        return runBlocking(Dispatchers.IO) {
            cancellation.pruneTerminalOperations(
                context = context,
                cutoffMs = cutoffMs,
                limit = limit
            )
        }
    }

    override suspend fun pruneTerminalOperationsSuspending(
        context: Context,
        cutoffMs: Long,
        limit: Int
    ): Int {
        return cancellation.pruneTerminalOperations(
            context = context,
            cutoffMs = cutoffMs,
            limit = limit
        )
    }

    override fun tryAcquireHostAdmission(
        context: Context,
        operationId: String,
        capacity: Int
    ): Boolean {
        return runBlocking(Dispatchers.IO) {
            admissions.tryAcquireHostAdmissionImpl(
                context = context,
                operationId = operationId,
                capacity = capacity
            )
        }
    }

    override suspend fun tryAcquireHostAdmissionSuspending(
        context: Context,
        operationId: String,
        capacity: Int
    ): Boolean {
        return admissions.tryAcquireHostAdmissionImpl(
            context = context,
            operationId = operationId,
            capacity = capacity
        )
    }

    override fun releaseHostAdmission(context: Context, operationId: String) {
        runBlocking(Dispatchers.IO) {
            admissions.releaseHostAdmission(context, operationId)
        }
    }

    override suspend fun releaseHostAdmissionSuspending(
        context: Context,
        operationId: String
    ) {
        admissions.releaseHostAdmission(context, operationId)
    }

    override fun releaseHostAdmissions(context: Context, operationIds: Collection<String>) {
        runBlocking(Dispatchers.IO) {
            admissions.releaseHostAdmissionsImpl(context, operationIds)
        }
    }

    override suspend fun releaseHostAdmissionsSuspending(
        context: Context,
        operationIds: Collection<String>
    ) {
        admissions.releaseHostAdmissionsImpl(context, operationIds)
    }

}
