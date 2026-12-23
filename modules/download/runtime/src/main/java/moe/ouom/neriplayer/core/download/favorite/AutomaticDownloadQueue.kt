package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StagedPendingDownloadQueue
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.EXPLICIT_RESUME_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.HOST_ADMISSION_HANDOFF_STATES
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.manager.runtime.allowedByMods
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

/** 不由用户逐首点击触发的下载：写入持久队列，有 WIFI 时立即开始，否则等 WIFI 恢复 */
internal object AutomaticDownloadQueue {
    private const val TAG = "AutomaticDownloadQueue"

    /**
     * 返回 false 表示有歌曲没能写入队列，调用方需要稍后重试；重复提交不会产生重复任务
     *
     * 先拿票再问模组。想的工夫里用户取消了全部下载，票就作废，这一次到此为止，不再排队也不重试
     */
    suspend fun enqueue(context: Context, songs: List<SongItem>): Boolean {
        val wanted = songs.notDownloaded().distinctBy(SongItem::stableKey)
        if (wanted.isEmpty()) return true
        val ticket = GlobalDownloadManager.admission.awaitDownloadAdmissionTicketForStableKeys(context, wanted.map(SongItem::stableKey))
        val pending = allowedByMods(wanted)
        return pending.isEmpty() || cancelledSince(ticket) || queueAll(context, pending, ticket) || cancelledSince(ticket)
    }

    private fun cancelledSince(ticket: Long): Boolean = GlobalDownloadManager.admission.downloadsCancelledSince(ticket)

    private suspend fun queueAll(context: Context, pending: List<SongItem>, ticket: Long): Boolean {
        val songKeys = pending.map(SongItem::stableKey)
        val admission = GlobalDownloadManager.admission
        if (!GlobalDownloadManager.catalogDeletion.awaitDownloadedSongDeletion(songKeys)) {
            return waitForDeleteCleanup(context, pending, songKeys, ticket)
        }
        // 收藏连续变化会取消上一次提交；写进队列却没来得及唤醒的歌曲会一直停在那里
        return withContext(NonCancellable) {
            var staged: StagedPendingDownloadQueue? = null
            admission.admitDownloadMutationForStableKeys(context, ticket, songKeys) {
                staged = stage(context, pending, songKeys)
            }
            val queued = staged?.operationIds?.size ?: 0
            NPLogger.i(TAG, "自动下载已排队: requested=${pending.size}, queued=$queued")
            staged?.let { queue -> start(context, pending.filter { it.stableKey() in queue.operationIdsBySongKey }) }
            staged?.skippedSongKeys?.isEmpty() == true
        }
    }

    private fun start(context: Context, queued: List<SongItem>) {
        if (context.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI) {
            GlobalDownloadManager.scheduling.wakeDownloadExecutionPump(context, reason = "automatic_download_queued")
        } else {
            // 流量下唤醒共享泵会弹出「WIFI 已断开」的确认框，用户只是点了收藏
            GlobalDownloadManager.taskStore.ensureDownloadTasks(queued, DownloadStatus.WAITING_NETWORK)
            WifiBoundDownloadWakeWorker.scheduleAll(context)
        }
    }

    private suspend fun stage(
        context: Context,
        songs: List<SongItem>,
        songKeys: List<String>
    ): StagedPendingDownloadQueue? {
        val active = DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
            context = context,
            songKeys = songKeys,
            states = HOST_ADMISSION_HANDOFF_STATES,
            excludeUserStoppedOperations = true
        ).keys
        val waiting = songs.filterNot { it.stableKey() in active }
        val waitingKeys = waiting.map(SongItem::stableKey)
        releaseStoppedOperationsToWifi(context, waitingKeys)
        if (!GlobalDownloadManager.cancellationRecovery.clearSongCancellationForFreshStart(context, waitingKeys)) return null
        // 不能走 startBatchDownload：Android 14 起非用户发起的批次可能被标成 RUNNING 后无人执行，一直停在 0%
        return GlobalDownloadManager.admission.stageAndPromotePendingDownloadQueue(
            context = context,
            songs = waiting,
            userInitiated = false
        )
    }

    /** 停掉的旧任务会被恢复复用，先改成自动下载的任务，否则会沿用当时的流量许可 */
    private suspend fun releaseStoppedOperationsToWifi(context: Context, songKeys: List<String>) {
        DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
            context = context,
            songKeys = songKeys,
            states = EXPLICIT_RESUME_SOURCE_STATES
        ).values.filterNot { it.wifiOnly }.forEach { request ->
            DownloadExecutionRoomStore.releaseStoppedOperationToWifi(context, request)
        }
    }

    private suspend fun waitForDeleteCleanup(
        context: Context,
        songs: List<SongItem>,
        songKeys: List<String>,
        ticket: Long
    ): Boolean {
        val waiting = GlobalDownloadManager.deleteWaitingTasks
        val deferred = waiting.deferDownloadForDeleteCleanup(context, songs, userInitiated = false, admissionTicket = ticket)
        if (deferred) waiting.scheduleDeleteCleanupRetry(context, songKeys, ticket)
        return deferred
    }
}
