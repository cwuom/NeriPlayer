package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager

internal object GlobalDownloadManagerRecoveryTriggersPort : DownloadRecoveryTriggersPort {
    override fun onWifiBoundDownloadNetworkRestoredImpl(
        context: Context,
        reason: String,
        networkGeneration: Long
    ): Boolean =
        GlobalDownloadManager.onWifiBoundDownloadNetworkRestored(context, reason, networkGeneration)
}
