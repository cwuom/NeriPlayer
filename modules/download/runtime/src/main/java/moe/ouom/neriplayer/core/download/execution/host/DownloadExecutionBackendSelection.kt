package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import moe.ouom.neriplayer.common.units.DAY_MS
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun scheduleUidt(
    context: Context,
    operationId: String,
    pendingJobLimit: Int
): Boolean {
    return UidtDownloadJobService.schedule(
        context = context,
        operationId = operationId,
        pendingJobLimit = pendingJobLimit
    )
}

internal fun selectDownloadExecutionBackend(
    sdkInt: Int,
    userInitiated: Boolean
): DownloadExecutionSchedule.Backend {
    return if (
        userInitiated &&
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    ) {
        DownloadExecutionSchedule.Backend.UIDT_JOB
    } else {
        DownloadExecutionSchedule.Backend.FOREGROUND_WORK
    }
}

internal fun scheduleUidtIfSupported(
    context: Context,
    operationId: String,
    sdkInt: Int,
    pendingJobLimit: Int
): Boolean {
    if (
        sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    ) {
        return false
    }
    return scheduleUidt(context, operationId, pendingJobLimit)
}

internal const val TERMINAL_OPERATION_RETENTION_MS = 7 * DAY_MS
internal const val TERMINAL_OPERATION_PRUNE_LIMIT = 64
internal const val HOST_ADMISSION_RETRY_DELAY_MS = 200L
internal const val MAX_DEFERRED_SCHEDULES_PER_PASS = 32

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal fun cancelUidt(
    context: Context,
    operationId: String
) {
    UidtDownloadJobService.cancel(context, operationId)
}
