package moe.ouom.neriplayer.core.download.manager.batch

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal object GlobalDownloadManagerClearRecoveryPort : DownloadClearRecoveryPort {
    override fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose,
        forceConvergence: Boolean
    ): Job =
        GlobalDownloadManager.requestAllDownloadTaskCancellation(purpose, forceConvergence)
}
