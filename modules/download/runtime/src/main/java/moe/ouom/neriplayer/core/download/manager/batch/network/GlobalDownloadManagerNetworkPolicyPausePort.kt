package moe.ouom.neriplayer.core.download.manager.batch.network

import moe.ouom.neriplayer.core.download.manager.batch.DownloadNetworkPolicyPausePort
import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.scheduleWifiBoundDownloadWakeTasks

internal object GlobalDownloadManagerNetworkPolicyPausePort : DownloadNetworkPolicyPausePort {
    override fun scheduleWifiBoundDownloadWakeTasks(context: Context, songKeys: Set<String>) =
        GlobalDownloadManager.scheduleWifiBoundDownloadWakeTasks(context, songKeys)
}
