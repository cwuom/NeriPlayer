package moe.ouom.neriplayer.core.download.execution.host

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.INTERRUPTED_DOWNLOAD_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.stableKey

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal fun hasPendingUidtJob(context: Context, operationId: String): Boolean {
    return UidtDownloadJobService.hasPendingJob(context, operationId)
}

@RequiresApi(Build.VERSION_CODES.R)
private fun latestProcessExit(
    activityManager: ActivityManager,
    packageName: String
): ApplicationExitInfo? {
    return runCatching {
        activityManager.getHistoricalProcessExitReasons(packageName, 0, 5)
            .firstOrNull()
    }.getOrNull()
}

@RequiresApi(Build.VERSION_CODES.R)
internal fun isUserRequestedProcessExitReason(reason: Int): Boolean {
    return reason == ApplicationExitInfo.REASON_USER_STOPPED
}

private const val PROCESS_EXIT_PREFERENCES = "download_execution_host"
private const val PROCESS_EXIT_TIMESTAMP_KEY = "last_user_requested_exit_timestamp"

internal class DownloadExecutionProcessExitRecovery(
    private val sdkInt: Int
) {
    fun markUserRequestedProcessExitOperations(context: Context): Set<String> {
        if (sdkInt < Build.VERSION_CODES.R) return emptySet()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val activityManager = context.getSystemService(ActivityManager::class.java)
            ?: return emptySet()
        val latestExit = latestProcessExit(activityManager, context.packageName) ?: return emptySet()
        // 从最近任务移除和强行停止都可能报告 REASON_USER_REQUESTED，这属于进程生命周期
        // 变化而不是取消下载，持久 operation 要等下次打开应用后恢复
        if (!isUserRequestedProcessExitReason(latestExit.reason)) {
            return emptySet()
        }
        val preferences = context.getSharedPreferences(
            PROCESS_EXIT_PREFERENCES,
            Context.MODE_PRIVATE
        )
        val lastHandledTimestamp = preferences.getLong(PROCESS_EXIT_TIMESTAMP_KEY, 0L)
        if (latestExit.timestamp <= lastHandledTimestamp) {
            return emptySet()
        }
        if (sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            preferences.edit {
                putLong(PROCESS_EXIT_TIMESTAMP_KEY, latestExit.timestamp)
            }
            return emptySet()
        }
        val activeStates = listOf("PENDING_QUEUE", "QUEUED", "RETRYABLE") +
            INTERRUPTED_DOWNLOAD_OPERATION_STATES
        val entries = try {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                DownloadExecutionRoomStore.listByStatesAnyLibrary(
                    context = context,
                    states = activeStates,
                    excludeUserStoppedOperations = true
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "读取用户停止进程的 durable operation 失败，保留退出标记待下次重试: " +
                    error.message,
                error
            )
            return emptySet()
        }
        val recoveredKeys = try {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                DownloadExecutionRoomStore.markUserRequestedProcessExitOperations(
                    context = context.applicationContext,
                    entries = entries
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "写入用户停止标记失败，保留退出时间戳待下次重试: ${error.message}",
                error
            )
            return emptySet()
        }
        val expectedUserInitiatedCount = entries
            .asSequence()
            .filter { it.request.userInitiated }
            .map { it.request.song.stableKey() }
            .toSet()
            .size
        if (recoveredKeys.size < expectedUserInitiatedCount) {
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "部分下载 operation 未完成进程退出恢复，保留退出时间戳待下次重试"
            )
            return emptySet()
        }
        preferences.edit {
            putLong(PROCESS_EXIT_TIMESTAMP_KEY, latestExit.timestamp)
        }
        return recoveredKeys
    }
}
