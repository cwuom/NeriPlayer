package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.data.model.SongItem

internal object GlobalDownloadManagerTransferAdmissionPort : DownloadTransferAdmissionPort {
    override suspend fun reclaimOrphanedTransferLeaseIfSafe(
        context: Context,
        song: SongItem,
        operationId: String?,
        leaseOwnerId: String?,
        artifactClaim: ManagedDownloadArtifactClaim?,
        userInitiated: Boolean
    ): ManagedDownloadArtifactClaim? =
        GlobalDownloadManager.reclaimOrphanedTransferLeaseIfSafe(context, song, operationId, leaseOwnerId, artifactClaim, userInitiated)
}
