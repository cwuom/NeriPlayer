package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.recovery.ExistingDownloadOperationEntryPoint
import moe.ouom.neriplayer.core.download.execution.scheduling.deadline.DownloadRetryDeadlineWakeCoordinator
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.player.download.network.currentDownloadParallelism
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadHostCollaborators
import moe.ouom.neriplayer.core.player.download.wiring.buildTransferPermitOwnersProvider
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule

class DefaultDownloadExecutionHost(
    operationStore: DownloadExecutionOperationStore =
        DownloadExecutionRoomStore.createOperationStore(),
    entryPoint: DownloadOperationEntryPoint =
        ExistingDownloadOperationEntryPoint,
    sdkInt: Int = Build.VERSION.SDK_INT,
    downloadParallelismProvider: (Context) -> Int =
        ::currentDownloadParallelism,
    pendingUidtGraceDelayProvider: ((Context, DownloadExecutionRequest) -> Long)? = null,
    transferPermitOwnersProvider: () -> Set<String> = buildTransferPermitOwnersProvider(),
    retryDeadlineWakeCoordinator: DownloadRetryDeadlineWakeCoordinator =
        DownloadRetryDeadlineWakeCoordinator { context, delayMs ->
            ForegroundDownloadWorker.schedulePump(context, initialDelayMs = delayMs)
        }
) : DownloadExecutionHost {
    private val admission = DownloadExecutionAdmission()
    private val ownership = DownloadExecutionScheduleOwnership()
    private val transferOwnership = DownloadExecutionTransferOwnership()
    private val tickets = DownloadExecutionScheduleTickets(operationStore, sdkInt, admission, ownership)
    private val scheduling = DownloadExecutionHostScheduling(
        operationStore, sdkInt, admission, ownership, transferOwnership, tickets, downloadParallelismProvider
    )
    private val transfers = DownloadExecutionTransferSlots(
        operationStore, admission, transferOwnership, scheduling, transferPermitOwnersProvider
    )
    private val audio = buildAudioDownloadHostCollaborators()
    private val cancellation = DownloadExecutionHostCancellation(
        operationStore, sdkInt, admission, ownership, scheduling, audio.operationRegistry, audio.cancellation
    )
    private val runner = DownloadExecutionHostExecution(
        operationStore, entryPoint, admission, ownership, transferOwnership, scheduling, tickets, transfers,
        audio.networkRecovery
    )
    private val pump = DownloadExecutionHostPump(
        retryDeadlineWakeCoordinator,
        DownloadExecutionPumpSelection(operationStore, sdkInt, scheduling, pendingUidtGraceDelayProvider),
        transfers,
        transferOwnership,
        scheduling,
        runner
    )
    private val processExit = DownloadExecutionProcessExitRecovery(sdkInt)

    override fun schedule(
        context: Context,
        request: DownloadExecutionRequest
    ): DownloadExecutionSchedule = scheduling.schedule(context, request)

    override fun cancel(
        context: Context,
        operationId: String
    ) = cancellation.cancel(context, operationId)

    override fun cancelForSong(
        context: Context,
        songKey: String
    ) = cancellation.cancelForSong(context, songKey)

    override fun cancelAll(
        context: Context,
        operationIds: Collection<String>
    ) = cancellation.cancelAll(context, operationIds)

    internal fun cancelAllOwned(context: Context) = cancellation.cancelAllOwned(context)

    override fun stopForSong(
        context: Context,
        songKey: String,
        preventReschedule: Boolean
    ) = cancellation.stopForSong(context, songKey, preventReschedule)

    override fun stop(
        context: Context,
        operationId: String,
        preventReschedule: Boolean
    ) = cancellation.stop(context, operationId, preventReschedule)

    internal fun stopForSystemRetry(
        context: Context,
        operationId: String
    ) = cancellation.stopForSystemRetry(context, operationId)

    internal fun prepareSchedulerStop(
        operationId: String,
        preventReschedule: Boolean
    ) = cancellation.prepareSchedulerStop(operationId, preventReschedule)

    override fun externallyStoppedSongKeys(context: Context): Set<String> = cancellation.externallyStoppedSongKeys(context)

    override fun requiresExplicitResume(
        context: Context,
        operationId: String?
    ): Boolean = cancellation.requiresExplicitResume(context, operationId)

    override fun operationIdForSong(context: Context, songKey: String): String? = cancellation.operationIdForSong(context, songKey)

    override fun isExecuting(operationId: String): Boolean = admission.isExecuting(operationId)

    override fun onTransferStarted(
        context: Context,
        operationId: String,
        attemptId: Long?,
        transferPermitOwnerKey: String?
    ): Long? = transfers.onTransferStarted(context, operationId, attemptId, transferPermitOwnerKey)

    override fun onCoreCommitted(
        context: Context,
        operationId: String,
        attemptId: Long?,
        transferOwnerToken: Long?
    ): Boolean = transfers.onCoreCommitted(context, operationId, attemptId, transferOwnerToken)

    override fun markUserRequestedProcessExitOperations(context: Context): Set<String> = processExit.markUserRequestedProcessExitOperations(context)

    override suspend fun execute(context: Context, operationId: String): DownloadExecutionResult =
        runner.execute(context, operationId)

    override suspend fun pump(context: Context): DownloadExecutionPumpResult = pump.pump(context)

    internal fun releaseHandoffAdmissionIfIdle(
        context: Context,
        operationId: String
    ) = scheduling.releaseHandoffAdmissionIfIdle(context, operationId)

    @VisibleForTesting
    internal fun reserveTransferSlot(operationId: String, attemptId: Long?, capacity: Int): Long? =
        transfers.reserveTransferSlot(operationId, attemptId, capacity)

    @VisibleForTesting
    internal fun releaseTransferReservation(operationId: String, reservationToken: Long) =
        transfers.releaseTransferReservation(operationId, reservationToken)

    @VisibleForTesting
    internal fun transferLaneOccupancy(context: Context): Int = transfers.transferLaneOccupancy(context)

    @VisibleForTesting
    internal fun hasTransferReservations(): Boolean = transferOwnership.reservationCount() != 0
}
