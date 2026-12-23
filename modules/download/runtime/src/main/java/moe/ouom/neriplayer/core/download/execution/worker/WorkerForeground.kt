package moe.ouom.neriplayer.core.download.execution.worker

import java.util.concurrent.atomic.AtomicInteger
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.time.Duration.Companion.milliseconds

private const val IMMEDIATE_PUMP_POLL_MS = 250L
private const val COVERED_PUMP_POLL_MS = 1_000L
private const val TRANSFER_JOB_POLLS = 12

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

/** 进程内泵自己正在传的下载；交给系统传输任务的不算，那些有系统保活 */
internal object InProcessTransfers {
    private val running = AtomicInteger()

    val any: Boolean get() = running.get() > 0

    suspend fun <T> track(transfer: suspend () -> T): T {
        running.incrementAndGet()
        try {
            return transfer()
        } finally {
            running.decrementAndGet()
        }
    }
}

/**
 * Android 14 起由用户发起的数据传输任务让进程保持运行，它由进程内泵稍后提交，要等一会儿才看得到
 * 更早的系统没有这种任务，自动下载和被系统拒绝的下载也没有，都只能靠前台服务
 * 有传输任务也不能就此离开：它只管自己那一首，泵随时可能开始传别的
 */
internal suspend fun DownloadPumpScheduleCoordinator.needsForegroundGuard(
    generation: Long,
    sdkInt: Int = Build.VERSION.SDK_INT,
    hasOwnTransfers: () -> Boolean = { InProcessTransfers.any },
    hasTransferJob: () -> Boolean
): Boolean {
    var pollsWithoutJob = if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) 0 else TRANSFER_JOB_POLLS
    while (isImmediateOwner(generation)) {
        if (hasOwnTransfers() || pollsWithoutJob >= TRANSFER_JOB_POLLS) return true
        val covered = hasTransferJob()
        if (covered) pollsWithoutJob = 0 else pollsWithoutJob++
        delay((if (covered) COVERED_PUMP_POLL_MS else IMMEDIATE_PUMP_POLL_MS).milliseconds)
    }
    return false
}

internal suspend fun DownloadPumpScheduleCoordinator.awaitImmediateRelease(generation: Long) {
    while (isImmediateOwner(generation)) delay(IMMEDIATE_PUMP_POLL_MS.milliseconds)
}
