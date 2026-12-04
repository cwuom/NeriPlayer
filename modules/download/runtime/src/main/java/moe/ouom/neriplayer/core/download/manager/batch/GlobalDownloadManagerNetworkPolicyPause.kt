package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.WifiBoundNetworkPolicySnapshot
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.isWifiBoundNetworkPolicyStillRequired
import moe.ouom.neriplayer.core.download.manager.admission.mutateWifiBoundNetworkPolicyIfStillRequired
import moe.ouom.neriplayer.core.download.manager.runtime.scheduleWifiBoundDownloadWakeTasks
import moe.ouom.neriplayer.core.download.manager.runtime.wakeDownloadExecutionPump
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal fun GlobalDownloadManager.recoverPendingDownloadsOnCurrentNetwork(context: Context) {
    val appContext = context.applicationContext
    // 批次许可由持久队列逐项检查，不能再用全局许可或旧内存任务拦住唤醒
    // 当前完全离线也要登记 Worker，让已确认的继续意图在网络恢复后执行
    wakeDownloadExecutionPump(appContext, reason = "mobile_data_user_confirmed")
}

internal suspend fun GlobalDownloadManager.pauseDownloadTasksForNetworkPolicy(
    context: Context,
    policySnapshot: WifiBoundNetworkPolicySnapshot,
    networkPolicyEpoch: Long = networkPolicy.wifiBoundPolicyEpoch(),
    networkGeneration: Long = AudioDownloadManager.networkRecovery.currentDownloadNetworkGeneration()
): Boolean {
    if (!isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
        return false
    }
    if (policySnapshot.affectedSongKeys.isEmpty()) {
        return false
    }
    val paused = mutateWifiBoundNetworkPolicyIfStillRequired(
        context = context,
        snapshotEpoch = networkPolicyEpoch
    ) {
        AudioDownloadManager.cancellation.pauseDownloadsForNetworkPolicy(
            policySnapshot.policyBoundSongKeys
        )
        taskStore.applyWaitingNetworkStatus(policySnapshot.displayWaitingTasks)
        policySnapshot.policyBoundTasks.filter { task ->
            task.status == DownloadStatus.DOWNLOADING ||
                AudioDownloadManager.operationRegistry.isSongDownloadActive(task.song.stableKey())
        }.forEach { task ->
            DownloadExecutionHosts.default.stopForSong(
                context = context.applicationContext,
                songKey = task.song.stableKey(),
                preventReschedule = false
            )
        }
        networkPolicy.revokeMobileDataOverride()
    }
    if (!paused) {
        return false
    }
    if (policySnapshot.batchIdentities.isNotEmpty()) {
        runCatching {
            DownloadExecutionRoomStore.markBatchesNetworkWaiting(
                context = context.applicationContext,
                identities = policySnapshot.batchIdentities.map { identity ->
                    identity.toRoomBatchIdentity()
                },
                networkGeneration = networkGeneration,
                expectedNetworkGeneration = null
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "持久化批次网络等待状态失败，保留 operation 恢复路径: ${error.message}",
                error
            )
        }
    }
    scheduleWifiBoundDownloadWakeTasks(context, policySnapshot.affectedSongKeys)
    return true
}
