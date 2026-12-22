package moe.ouom.neriplayer.core.download.execution.worker

import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.time.Duration.Companion.milliseconds

private const val IMMEDIATE_PUMP_POLL_MS = 250L

/**
 * 应用在后台时系统可能拒绝转到前台（Android 12 起的后台启动限制，Android 15 起的每日时长上限）
 * 任务本身照常做，只是没有通知，也可能更早被系统暂停
 */
internal suspend fun CoroutineWorker.setForegroundIfAllowed(info: ForegroundInfo): Boolean =
    enterForegroundIfAllowed { setForeground(info) }

internal suspend fun enterForegroundIfAllowed(enter: suspend () -> Unit): Boolean = try {
    enter()
    true
} catch (error: CancellationException) {
    throw error
} catch (error: IllegalStateException) {
    NPLogger.w("NERI-DownloadWorker", "系统拒绝转到前台，任务继续在后台执行", error)
    false
}

/** Android 14 起由用户发起的数据传输任务让进程保持运行，更早的系统只能靠前台服务 */
internal fun immediatePumpNeedsForeground(sdkInt: Int): Boolean = sdkInt < Build.VERSION_CODES.UPSIDE_DOWN_CAKE

internal suspend fun DownloadPumpScheduleCoordinator.awaitImmediateRelease(generation: Long) {
    while (isImmediateOwner(generation)) delay(IMMEDIATE_PUMP_POLL_MS.milliseconds)
}
