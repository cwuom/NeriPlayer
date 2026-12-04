package moe.ouom.neriplayer.core.download.manager.admission

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.recovery.recoverPendingAudioWritesFromRoot
import moe.ouom.neriplayer.core.download.manager.recovery.recoverUnfinalizedPublishedAudioFromRoot
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest

internal object GlobalDownloadManagerAdmissionPort : DownloadAdmissionPort {
    override suspend fun recoverPendingAudioWritesFromRoot(context: Context, admissionTicket: Long) {
        GlobalDownloadManager.recoverPendingAudioWritesFromRoot(context, admissionTicket = admissionTicket)
    }

    override suspend fun recoverUnfinalizedPublishedAudioFromRoot(context: Context, admissionTicket: Long) =
        GlobalDownloadManager.recoverUnfinalizedPublishedAudioFromRoot(context, admissionTicket)

    override fun recoverPendingDownloadsForNetworkRestored(context: Context, reason: String) =
        GlobalDownloadManager.recoverPendingDownloadsForNetworkRestored(context, reason)

    override fun wakeDownloadExecutionPump(context: Context, reason: String): Boolean =
        GlobalDownloadManager.scheduling.wakeDownloadExecutionPump(context, reason)

    override fun resolveBatchWaitingOperationStableKey(
        directRequest: DownloadExecutionRequest?,
        metadataStableKey: String?,
        identityStableKey: String?
    ): String? = GlobalDownloadManager.resolveBatchWaitingOperationStableKey(directRequest, metadataStableKey, identityStableKey)

    override fun isBatchWaitingOperationReadable(
        directRequest: DownloadExecutionRequest?,
        metadataAvailable: Boolean,
        stableKey: String?,
        identityStableKey: String?
    ): Boolean = GlobalDownloadManager.isBatchWaitingOperationReadable(directRequest, metadataAvailable, stableKey, identityStableKey)
}
