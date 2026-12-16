package moe.ouom.neriplayer.core.download.execution.worker

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.jvm.JvmName
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

/** wakes a Wi-Fi-bound operation only after a Wi-Fi-class transport is available again */
class WifiBoundDownloadWakeWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val operationId = inputData.getString(OPERATION_ID_KEY)
            ?.let(::normalizeDownloadOperationId)
        if (operationId == null) {
            val networkType = applicationContext.currentDownloadNetworkTypeOrNull()
            if (!shouldHandoffWifiBoundDownloadWake(networkType)) {
                NPLogger.d(TAG, "WIFI 唤醒时当前网络仍不可用，稍后重试: networkType=$networkType, attempt=$runAttemptCount")
                return@withContext Result.retry()
            }
            val recovered = GlobalDownloadManager.recoverPendingDownloadsFromWifiWake(applicationContext)
            NPLogger.i(TAG, "WIFI 可用，恢复等待中的下载: recovered=$recovered, attempt=$runAttemptCount")
            return@withContext if (recovered) {
                Result.success()
            } else {
                Result.retry()
            }
        }
        val request = DownloadExecutionRoomStore.read(
            context = applicationContext,
            operationId = operationId
        ) ?: return@withContext Result.success()
        val state = DownloadExecutionRoomStore.state(
            context = applicationContext,
            operationId = operationId
        )
        if (!shouldScheduleWifiBoundDownloadWakeup(request.requiresWifiNetwork, state)) {
            return@withContext Result.success()
        }
        if (!shouldHandoffWifiBoundDownloadWake(applicationContext.currentDownloadNetworkTypeOrNull())) {
            return@withContext Result.retry()
        }
        when (
            val schedule = DownloadExecutionHosts.default.schedule(
                context = applicationContext,
                request = request
            )
        ) {
            is DownloadExecutionSchedule.Scheduled -> Result.success()
            is DownloadExecutionSchedule.Deferred -> Result.retry()
            is DownloadExecutionSchedule.Rejected -> {
                if (schedule.retryable) Result.retry() else Result.success()
            }
        }
    }

    companion object {
        private const val TAG = "NERI-DownloadWifiWake"
        internal const val OPERATION_ID_KEY = "operation_id"
        private const val WORK_NAME_PREFIX = "download_wifi_wake_"
        private const val GLOBAL_WORK_NAME = "download_wifi_wake_all"
        private const val WORK_TAG_PREFIX = "download_wifi_wake_operation_"
        private const val ALL_WIFI_WAKE_WORK_TAG = "download_wifi_wake_all"

        fun scheduleAll(context: Context): Boolean {
            return runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(
                        GLOBAL_WORK_NAME,
                        wifiBoundDownloadWakeExistingWorkPolicy,
                        buildGlobalRequest()
                    )
                true
            }.logFailure(TAG) { "登记 WIFI 唤醒失败，等待 WIFI 的下载不会自动恢复" }.getOrDefault(false)
        }

        fun schedule(
            context: Context,
            operationId: String
        ): Boolean {
            // 所有 WIFI 等待项由一个全局 worker 批量恢复，避免一首歌创建一个
            // WorkManager 任务导致约束回调和内存开销随队列线性增长
            return normalizeDownloadOperationId(operationId) != null && scheduleAll(context)
        }

        /** preserves a follow-up wake when a generic execution host hands work back to policy */
        fun rearmAfterNetworkPolicyWait(
            context: Context,
            operationId: String
        ): Boolean {
            return normalizeDownloadOperationId(operationId) != null && scheduleAll(context)
        }

        fun cancel(
            context: Context,
            operationId: String
        ) {
            val normalizedId = normalizeDownloadOperationId(operationId) ?: return
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(uniqueWorkName(normalizedId))
            }
        }

        fun cancelAll(
            context: Context,
            operationIds: Collection<String>
        ) {
            val normalizedIds = operationIds.mapNotNull(::normalizeDownloadOperationId).toSet()
            if (normalizedIds.isEmpty()) return
            runCatching {
                val workManager = WorkManager.getInstance(context.applicationContext)
                // 子集取消不能清掉全局唤醒，否则会连带影响仍在等待网络的歌曲
                normalizedIds.forEach { operationId ->
                    workManager.cancelUniqueWork(uniqueWorkName(operationId))
                }
            }
        }

        fun cancelAllOwned(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelAllWorkByTag(ALL_WIFI_WAKE_WORK_TAG)
            }
        }

        internal fun buildRequest(operationId: String): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<WifiBoundDownloadWakeWorker>()
                .setInputData(workDataOf(OPERATION_ID_KEY to operationId))
                .setConstraints(wifiClassNetworkConstraints())
                .addTag(WORK_TAG_PREFIX + operationId)
                .addTag(ALL_WIFI_WAKE_WORK_TAG)
                .build()
        }

        internal fun buildGlobalRequest(): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<WifiBoundDownloadWakeWorker>()
                .setConstraints(wifiClassNetworkConstraints())
                .addTag(ALL_WIFI_WAKE_WORK_TAG)
                .build()
        }

        internal fun uniqueWorkName(operationId: String): String {
            return WORK_NAME_PREFIX + operationId
        }

        private fun wifiClassNetworkConstraints(): Constraints {
            val networkRequest = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            return Constraints.Builder()
                .setRequiredNetworkRequest(networkRequest, NetworkType.CONNECTED)
                .build()
        }
    }
}

internal fun shouldScheduleWifiBoundDownloadWakeup(
    requiresWifiNetwork: Boolean,
    operationState: String?
): Boolean {
    return requiresWifiNetwork &&
        operationState in REUSABLE_OPERATION_STATES
}

internal val wifiBoundDownloadWakeExistingWorkPolicy = ExistingWorkPolicy.KEEP
internal val wifiBoundDownloadWakeHandoffRearmPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE

internal fun shouldHandoffWifiBoundDownloadWake(
    currentNetworkType: TrafficNetworkType
): Boolean = currentNetworkType == TrafficNetworkType.WIFI

@JvmName("shouldHandoffWifiBoundDownloadWakeNullable")
internal fun shouldHandoffWifiBoundDownloadWake(
    currentNetworkType: TrafficNetworkType?
): Boolean = currentNetworkType == TrafficNetworkType.WIFI
