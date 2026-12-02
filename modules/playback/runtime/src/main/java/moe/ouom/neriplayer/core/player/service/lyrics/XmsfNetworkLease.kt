package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal interface XmsfLeaseAlarm {
    fun arm(atElapsedMs: Long)
    fun cancel()
}

/**
 * XMSF 断网的限时租约：持有方播放歌词时不断续约，停止续约后最多两个租期就会被闹钟收回。
 *
 * 闹钟只在到期时间越过已排时间时才重排，约每个租期一次，避免逐行歌词都跨进程设闹钟。
 */
internal class XmsfNetworkLease(
    private val durationMs: Long,
    private val alarm: XmsfLeaseAlarm,
) {
    private var expiresAtElapsedMs = 0L
    private var alarmAtElapsedMs = 0L
    private var restoreRetries = 0

    @Synchronized
    fun renew(nowElapsedMs: Long) {
        expiresAtElapsedMs = nowElapsedMs + durationMs
        restoreRetries = 0
        if (alarmAtElapsedMs < expiresAtElapsedMs) {
            alarmAtElapsedMs = expiresAtElapsedMs + durationMs
            alarm.arm(alarmAtElapsedMs)
        }
    }

    @Synchronized
    fun isLive(nowElapsedMs: Long): Boolean = expiresAtElapsedMs > nowElapsedMs

    /** 闹钟到点时租约若仍有效（持有方还在续约），把闹钟顺延到新的到期之后 */
    @Synchronized
    fun rearmIfLive(nowElapsedMs: Long): Boolean {
        if (!isLive(nowElapsedMs)) return false
        alarmAtElapsedMs = expiresAtElapsedMs + durationMs
        alarm.arm(alarmAtElapsedMs)
        return true
    }

    /** 恢复失败（如 Shizuku 暂不可用）时按退避重排闹钟，直到恢复成功后 [release] */
    @Synchronized
    fun scheduleRestoreRetry(nowElapsedMs: Long) {
        val delayMs = (durationMs shl restoreRetries).coerceAtMost(MAX_RESTORE_RETRY_DELAY_MS)
        restoreRetries = (restoreRetries + 1).coerceAtMost(MAX_RESTORE_BACKOFF_SHIFT)
        alarmAtElapsedMs = nowElapsedMs + delayMs
        alarm.arm(alarmAtElapsedMs)
    }

    /**
     * 闹钟到点：持有方仍在续约就顺延；已不再断网就收起闹钟；
     * 否则恢复联网，失败且仍处于断网时排下一次重试，避免停播后 XMSF 一直断着
     */
    suspend fun handleExpiry(
        nowElapsedMs: Long,
        isBlocked: () -> Boolean,
        restore: suspend () -> Boolean,
    ) {
        if (rearmIfLive(nowElapsedMs)) return
        if (!isBlocked()) {
            release()
            return
        }
        if (!restore() && isBlocked()) scheduleRestoreRetry(nowElapsedMs)
    }

    @Synchronized
    fun release() {
        expiresAtElapsedMs = 0L
        restoreRetries = 0
        if (alarmAtElapsedMs == 0L) return
        alarmAtElapsedMs = 0L
        alarm.cancel()
    }

    companion object {
        const val DEFAULT_DURATION_MS = 60_000L
        const val MAX_RESTORE_RETRY_DELAY_MS = 30 * 60_000L
        private const val MAX_RESTORE_BACKOFF_SHIFT = 5
    }
}

internal class AlarmManagerXmsfLeaseAlarm(context: Context) : XmsfLeaseAlarm {
    private val appContext = context.applicationContext
    private val alarmManager = appContext.getSystemService(AlarmManager::class.java)
    private val pendingIntent = PendingIntent.getBroadcast(
        appContext,
        REQUEST_CODE,
        Intent(appContext, XmsfNetworkLeaseReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    override fun arm(atElapsedMs: Long) {
        // 非精确闹钟不需要额外权限；允许在 Doze 中投递，否则息屏期间推送会一直断着
        runCatching {
            alarmManager?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pendingIntent)
        }.onFailure { Log.w(XiaomiSuperIslandLyricBridge.TAG, "Unable to arm XMSF lease alarm", it) }
    }

    override fun cancel() {
        runCatching { alarmManager?.cancel(pendingIntent) }
    }

    private companion object {
        const val REQUEST_CODE = 0x584d5346
    }
}

/** 租约到期后由系统闹钟拉起；进程已被杀时也会先启动应用进程再投递 */
internal class XmsfNetworkLeaseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(RECEIVER_BUDGET_MS) {
                    ShizukuXmsfNetworkHelper.restoreAfterLeaseExpiry(appContext, SystemClock.elapsedRealtime())
                } ?: run {
                    Log.w(XiaomiSuperIslandLyricBridge.TAG, "XMSF lease restore did not finish in time")
                    ShizukuXmsfNetworkHelper.scheduleRestoreRetryIfBlocked(appContext, SystemClock.elapsedRealtime())
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        // 按前台广播 10 秒的 ANR 上限留余量
        const val RECEIVER_BUDGET_MS = 9_000L
    }
}
