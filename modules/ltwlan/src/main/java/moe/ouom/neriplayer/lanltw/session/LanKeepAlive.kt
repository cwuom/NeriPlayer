package moe.ouom.neriplayer.lanltw.session

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.VisibleForTesting

internal const val LAN_KEEP_ALIVE_LEASE_MS = 15 * 60_000L

/**
 * API 34 起 HIGH_PERF 会被系统直接换成 LOW_LATENCY（仅亮屏且前台时生效），
 * 直接申请 LOW_LATENCY 行为不变；更低版本 HIGH_PERF 在息屏和后台仍有效，继续使用。
 */
@Suppress("DEPRECATION")
internal fun lanWifiLockMode(sdkInt: Int): Int =
    if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    } else {
        WifiManager.WIFI_MODE_FULL_HIGH_PERF
    }

/** Locks supplement an existing playback service; they do not create a foreground service. */
class LanKeepAlive(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    // WifiLock 没有超时参数，与 CPU 锁同一租期，会话停止续约后一并释放
    private val expireWifi = Runnable { releaseWifi() }

    @Suppress("WakelockTimeout")
    fun acquire() {
        release()
        try {
            cpu = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NeriPlayer:LanSession").apply { setReferenceCounted(false); acquire(LAN_KEEP_ALIVE_LEASE_MS) }
            wifi = app.getSystemService(WifiManager::class.java).createWifiLock(lanWifiLockMode(Build.VERSION.SDK_INT), "NeriPlayer:LanSession").apply { setReferenceCounted(false); acquire() }
            scheduleWifiExpiry()
        } catch (error: Exception) { release(); throw error }
    }
    fun renew() {
        cpu?.acquire(LAN_KEEP_ALIVE_LEASE_MS)
        if (wifi != null) scheduleWifiExpiry()
    }
    fun release() {
        cpu?.let { if (it.isHeld) it.release() }
        releaseWifi()
        cpu = null
    }

    @get:VisibleForTesting
    internal val wifiLockHeld: Boolean
        get() = wifi?.isHeld == true

    private fun scheduleWifiExpiry() {
        handler.removeCallbacks(expireWifi)
        handler.postDelayed(expireWifi, LAN_KEEP_ALIVE_LEASE_MS)
    }

    private fun releaseWifi() {
        handler.removeCallbacks(expireWifi)
        wifi?.let { if (it.isHeld) it.release() }
        wifi = null
    }
}
