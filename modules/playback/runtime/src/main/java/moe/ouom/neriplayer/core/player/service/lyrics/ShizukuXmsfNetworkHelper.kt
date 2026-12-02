package moe.ouom.neriplayer.core.player.service.lyrics

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import moe.ouom.neriplayer.core.player.shizuku.ShizukuPermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.shizuku.ShizukuHook

/**
 * Capsulyric's retrying XMSF helper, adapted for NeriPlayer.
 *
 * The settings page owns the explicit permission request. Playback only waits
 * for a cold-start Shizuku binder and checks an already granted permission, so
 * a lyric update can never open a second permission dialog.
 */
internal object ShizukuXmsfNetworkHelper {
    private const val TAG = "NeriPlayerXmsf"
    private const val XMSF_PACKAGE = "com.xiaomi.xmsf"
    private const val MAX_RETRIES = 2
    private const val RETRY_DELAY_MS = 500L
    private const val PREFS_NAME = "xiaomi_super_island_xmsf"
    private const val KEY_BLOCKED = "xmsf_networking_blocked"

    /** 歌词桥和租约闹钟共用，闹钟恢复不会插进桥接层的断网窗口中间 */
    val networkMutex = Mutex()

    @Volatile
    private var lease: XmsfNetworkLease? = null

    /** True when a previous process may have died while XMSF networking was blocked. */
    fun isMarkedBlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BLOCKED, false)

    private fun markBlocked(context: Context, blocked: Boolean) {
        // commit() on purpose: the marker must be on disk before the firewall rule changes.
        prefs(context).edit(commit = true) { putBoolean(KEY_BLOCKED, blocked) }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun lease(context: Context): XmsfNetworkLease =
        lease ?: synchronized(this) {
            lease ?: XmsfNetworkLease(
                XmsfNetworkLease.DEFAULT_DURATION_MS,
                AlarmManagerXmsfLeaseAlarm(context)
            ).also { lease = it }
        }

    /** 断网期间每次歌词推进都续约；停止续约后由闹钟兜底恢复 */
    fun renewLease(context: Context, nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        lease(context).renew(nowElapsedMs)
    }

    private fun clearBlockedState(context: Context) {
        markBlocked(context, false)
        lease(context).release()
    }

    suspend fun setXmsfNetworkingEnabled(context: Context, enabled: Boolean): Boolean {
        val appContext = context.applicationContext
        val uid = runCatching { appContext.packageManager.getPackageUid(XMSF_PACKAGE, 0) }
            .getOrElse {
                Log.i(TAG, "XMSF is not installed")
                clearBlockedState(appContext)
                return false
            }
        // Playback must never open a permission dialog. The settings sheet is the explicit
        // permission entry point; here we only wait for a cold-start binder and check the grant.
        if (!ShizukuPermissionHelper.isPermissionGrantedWhenReady()) {
            Log.w(TAG, "Shizuku is unavailable or permission is not granted")
            return false
        }

        return withContext(Dispatchers.IO) {
            if (!enabled) {
                markBlocked(appContext, true)
                // 闹钟先于防火墙规则排好，进程在断网窗口里被杀也会被收回
                renewLease(appContext)
            }
            var lastFailure: Throwable? = null
            repeat(MAX_RETRIES) { attempt ->
                try {
                    ShizukuHook.setPackageNetworkingEnabled(uid, enabled)
                    Log.d(TAG, "XMSF networking ${if (enabled) "restored" else "blocked"} for uid=$uid")
                    if (enabled) clearBlockedState(appContext)
                    return@withContext true
                } catch (error: Throwable) {
                    lastFailure = error
                    Log.w(TAG, "Capsulyric hook attempt ${attempt + 1}/$MAX_RETRIES failed", error)
                    if (attempt + 1 < MAX_RETRIES) delay(RETRY_DELAY_MS)
                }
            }
            Log.w(TAG, "No compatible XMSF firewall backend", lastFailure)
            false
        }
    }

    /** 租约闹钟到点：持有方仍在续约就顺延，否则把上次留下的断网恢复掉，失败时退避重试 */
    suspend fun restoreAfterLeaseExpiry(context: Context, nowElapsedMs: Long) {
        val appContext = context.applicationContext
        networkMutex.withLock {
            lease(appContext).handleExpiry(nowElapsedMs, isBlocked = { isMarkedBlocked(appContext) }) {
                Log.i(TAG, "XMSF lease expired; restoring networking")
                setXmsfNetworkingEnabled(appContext, true)
            }
        }
    }

    /** 闹钟回调超时没跑完时用，保证仍在断网就还有下一次恢复 */
    fun scheduleRestoreRetryIfBlocked(context: Context, nowElapsedMs: Long) {
        val appContext = context.applicationContext
        if (isMarkedBlocked(appContext)) lease(appContext).scheduleRestoreRetry(nowElapsedMs)
    }
}
