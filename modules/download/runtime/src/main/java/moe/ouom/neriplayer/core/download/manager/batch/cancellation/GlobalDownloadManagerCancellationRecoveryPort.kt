package moe.ouom.neriplayer.core.download.manager.batch.cancellation

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.scheduleCancellationConvergence

internal object GlobalDownloadManagerCancellationRecoveryPort : DownloadCancellationRecoveryPort {
    override fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String>
    ) = GlobalDownloadManager.scheduleCancellationConvergence(context, songKey, cancellationGeneration, operationIds)
}
