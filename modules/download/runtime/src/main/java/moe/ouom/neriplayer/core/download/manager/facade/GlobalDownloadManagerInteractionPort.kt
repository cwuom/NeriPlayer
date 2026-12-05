package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager

internal object GlobalDownloadManagerInteractionPort : DownloadInteractionPort {
    override suspend fun recoverPendingDownloadsFromWifiWakeImpl(
        context: Context,
        admissionTicket: Long?
    ): Boolean =
        GlobalDownloadManager.recoverPendingDownloadsFromWifiWake(context, admissionTicket)
}
