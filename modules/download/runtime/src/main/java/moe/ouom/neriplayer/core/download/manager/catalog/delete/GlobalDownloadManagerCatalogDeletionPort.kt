package moe.ouom.neriplayer.core.download.manager.catalog.delete

import android.content.Context
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.requestAllDownloadTaskCancellation
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal object GlobalDownloadManagerCatalogDeletionPort : DownloadCatalogDeletionPort {
    override fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose,
        forceConvergence: Boolean
    ): Job =
        GlobalDownloadManager.requestAllDownloadTaskCancellation(purpose, forceConvergence)

    override fun scheduleDeleteCleanupRetry(
        context: Context,
        songKeys: Collection<String>,
        admissionTicket: Long?
    ) =
        GlobalDownloadManager.deleteWaitingTasks.scheduleDeleteCleanupRetry(context, songKeys, admissionTicket)

    override suspend fun deleteDownloadedSongsOnIo(
        appContext: Context,
        session: DownloadedSongDeleteSession
    ): DownloadedSongDeleteResult =
        GlobalDownloadManager.catalogDeleteFiles.deleteDownloadedSongsOnIo(appContext, session)

    override fun resetDownloadedSongDeleteFailureDismissal(context: Context) =
        GlobalDownloadManager.resetDownloadedSongDeleteFailureDismissal(context)
}
