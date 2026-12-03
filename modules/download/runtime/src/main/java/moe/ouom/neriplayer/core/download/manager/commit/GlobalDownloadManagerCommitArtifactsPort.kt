package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.runtime.cleanupUnfinalizedDownloadForRetry
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.data.model.SongItem

internal object GlobalDownloadManagerCommitArtifactsPort : DownloadCommitArtifactsPort {
    override suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences?,
        operationId: String?
    ) =
        GlobalDownloadManager.rollbackCancelledDownload(context, song, storedAudio, sidecarReferences, operationId)

    override suspend fun cleanupUnfinalizedDownloadForRetry(
        context: Context,
        song: SongItem,
        forceStorageRefresh: Boolean
    ) =
        GlobalDownloadManager.cleanupUnfinalizedDownloadForRetry(context, song, forceStorageRefresh)
}
