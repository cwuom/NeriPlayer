package moe.ouom.neriplayer.core.download.execution.worker

import android.os.Build
import androidx.work.ListenableWorker

/** 下标与 JobParameters.STOP_REASON_* 的取值一致，WorkManager 沿用同一套编号 */
private val SYSTEM_STOP_REASONS = listOf(
    "UNDEFINED",
    "CANCELLED_BY_APP",
    "PREEMPT",
    "TIMEOUT",
    "DEVICE_STATE",
    "CONSTRAINT_BATTERY_NOT_LOW",
    "CONSTRAINT_CHARGING",
    "CONSTRAINT_CONNECTIVITY",
    "CONSTRAINT_DEVICE_IDLE",
    "CONSTRAINT_STORAGE_NOT_LOW",
    "QUOTA",
    "BACKGROUND_RESTRICTION",
    "APP_STANDBY",
    "USER",
    "SYSTEM_PROCESSING",
    "ESTIMATED_APP_LAUNCH_TIME_CHANGED",
    "TIMEOUT_ABANDONED"
)

internal fun describeSystemStopReason(reason: Int): String =
    SYSTEM_STOP_REASONS.getOrNull(reason)?.let { name -> "$name($reason)" } ?: reason.toString()

/** 停止原因从 API 31 起才能读取 */
internal fun ListenableWorker.stopReasonForLog(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) describeSystemStopReason(stopReason) else "unavailable"
