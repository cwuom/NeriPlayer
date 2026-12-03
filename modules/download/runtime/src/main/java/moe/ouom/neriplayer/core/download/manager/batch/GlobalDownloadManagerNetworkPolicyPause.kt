package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.WifiBoundNetworkPolicySnapshot
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.download.toRoomBatchIdentity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal class DownloadNetworkPolicyPause(
    private val networkPolicy: DownloadNetworkPolicyState,
    private val taskStore: DownloadTaskStore,
    private val admission: DownloadAdmission,
    private val scheduling: DownloadScheduling,
    private val audioOperations: () -> AudioDownloadOperationRegistry,
    private val currentNetworkGeneration: () -> Long,
    private val pauseAudioDownloads: (Collection<String>) -> Unit,
    private val port: DownloadNetworkPolicyPausePort
) {
    fun recoverPendingDownloadsOnCurrentNetwork(context: Context) {
        val appContext = context.applicationContext
        // 批次许可由持久队列逐项检查，不能再用全局许可或旧内存任务拦住唤醒
        // 当前完全离线也要登记 Worker，让已确认的继续意图在网络恢复后执行
        scheduling.wakeDownloadExecutionPump(appContext, reason = "mobile_data_user_confirmed")
    }

    suspend fun pauseDownloadTasksForNetworkPolicy(
        context: Context,
        policySnapshot: WifiBoundNetworkPolicySnapshot,
        networkPolicyEpoch: Long = networkPolicy.wifiBoundPolicyEpoch(),
        networkGeneration: Long = currentNetworkGeneration()
    ): Boolean {
        if (!admission.isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
            return false
        }
        if (policySnapshot.affectedSongKeys.isEmpty()) {
            return false
        }
        val paused = admission.mutateWifiBoundNetworkPolicyIfStillRequired(
            context = context,
            snapshotEpoch = networkPolicyEpoch
        ) {
            pauseAudioDownloads(
                policySnapshot.policyBoundSongKeys
            )
            taskStore.applyWaitingNetworkStatus(policySnapshot.displayWaitingTasks)
            policySnapshot.policyBoundTasks.filter { task ->
                task.status == DownloadStatus.DOWNLOADING ||
                    audioOperations().isSongDownloadActive(task.song.stableKey())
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
        port.scheduleWifiBoundDownloadWakeTasks(context, policySnapshot.affectedSongKeys)
        return true
    }
}

internal interface DownloadNetworkPolicyPausePort {
    fun scheduleWifiBoundDownloadWakeTasks(context: Context, songKeys: Set<String>)
}
