package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager

internal object GlobalDownloadManagerSchedulingPort : DownloadSchedulingPort {
    override fun onWifiBoundDownloadNetworkRestored(context: Context, reason: String): Boolean =
        GlobalDownloadManager.onWifiBoundDownloadNetworkRestored(context, reason)
}
