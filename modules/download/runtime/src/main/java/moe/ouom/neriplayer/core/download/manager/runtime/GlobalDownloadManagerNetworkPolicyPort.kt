package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.SongItem

internal object GlobalDownloadManagerNetworkPolicyPort : DownloadNetworkPolicyPort {
    override suspend fun deferQueuedDownloadStartForNetworkPolicyIfNeeded(
        context: Context,
        songs: List<SongItem>,
        attemptIdsBySongKey: Map<String, Long>,
        requestGeneration: Long,
        reason: String,
        deferForNetworkPolicy: Boolean
    ): Set<String> =
        GlobalDownloadManager.deferQueuedDownloadStartForNetworkPolicyIfNeeded(context, songs, attemptIdsBySongKey, requestGeneration, reason, deferForNetworkPolicy)
}
