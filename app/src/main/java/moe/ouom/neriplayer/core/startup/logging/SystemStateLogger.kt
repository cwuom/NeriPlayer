package moe.ouom.neriplayer.core.startup.logging

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.formatDiagnosticTime
import moe.ouom.neriplayer.common.logging.logFailure

/** 网络、电源、温控这些外部变化常是播放中断的真正原因，只在记录日志时监听 */
internal class SystemStateLogger(private val app: Application) {
    private val networkCallback = NetworkLogger()
    private val powerReceiver = PowerReceiver()
    private var enabled = false
    private var exitsLogged = false

    fun setEnabled(value: Boolean) {
        if (value == enabled) return
        enabled = value
        if (value) start() else stop()
    }

    private fun start() {
        if (!exitsLogged && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            exitsLogged = true
            runCatching { logPreviousExits() }.logFailure(TAG) { "Failed to read previous process exits" }
        }
        runCatching {
            connectivity()?.registerDefaultNetworkCallback(networkCallback)
        }.logFailure(TAG) { "Network changes will not be logged" }
        runCatching {
            ContextCompat.registerReceiver(app, powerReceiver, powerFilter(), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.logFailure(TAG) { "Power changes will not be logged" }
        NPLogger.i(TAG, "Power state: ${describePower(app)}")
    }

    private fun stop() {
        runCatching { connectivity()?.unregisterNetworkCallback(networkCallback) }
        runCatching { app.unregisterReceiver(powerReceiver) }
    }

    private fun connectivity(): ConnectivityManager? = app.getSystemService(ConnectivityManager::class.java)

    private fun powerFilter() = IntentFilter().apply {
        addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_POWER_CONNECTED)
        addAction(Intent.ACTION_POWER_DISCONNECTED)
    }

    /** 被系统杀掉的进程自己留不下日志，原因只能从这里补 */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun logPreviousExits() {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return
        // WebView 沙箱进程频繁回收，会把应用自己的退出记录挤出结果
        manager.getHistoricalProcessExitReasons(app.packageName, 0, 0)
            .filter { it.processName.startsWith(app.packageName) }
            .take(MAX_PREVIOUS_EXITS)
            .forEach { NPLogger.i(TAG, "Previous exit: ${describeExit(it)}") }
    }

    private inner class PowerReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            NPLogger.i(TAG, "${intent.action?.substringAfterLast('.')}: ${describePower(app)}")
        }
    }

    internal companion object {
        private const val TAG = "SystemState"
        private const val MAX_PREVIOUS_EXITS = 5

        @SuppressLint("SwitchIntDef")
        @RequiresApi(Build.VERSION_CODES.R)
        fun describeExit(exit: ApplicationExitInfo): String {
            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_CRASH -> "CRASH"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
                ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
                ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
                else -> "OTHER"
            }
            return "$reason(${exit.reason}) at ${formatDiagnosticTime(exit.timestamp)}, process=${exit.processName}, " +
                "pid=${exit.pid}, status=${exit.status}, importance=${exit.importance}, " +
                "pss=${exit.pss}KB, rss=${exit.rss}KB, description=${exit.description}"
        }
    }

    private class NetworkLogger : ConnectivityManager.NetworkCallback() {
        private var lastDescription: String? = null

        override fun onAvailable(network: Network) = NPLogger.i(TAG, "Default network available: $network")

        override fun onLost(network: Network) {
            lastDescription = null
            NPLogger.w(TAG, "Default network lost: $network")
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) =
            NPLogger.i(TAG, "Default network $network blocked=$blocked")

        // 信号强度每变一次都会回调，只记录影响请求的变化
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val description = describeNetwork(capabilities)
            if (description == lastDescription) return
            lastDescription = description
            NPLogger.i(TAG, "Default network $network: $description")
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = NPLogger.d(
            TAG,
            "Default network $network link: interface=${properties.interfaceName}, dnsServers=${properties.dnsServers.size}, " +
                "privateDns=${properties.isPrivateDnsActive}, httpProxy=${properties.httpProxy != null}"
        )
    }
}

internal fun describeNetwork(capabilities: NetworkCapabilities): String {
    val transports = listOf(
        NetworkCapabilities.TRANSPORT_WIFI to "WIFI",
        NetworkCapabilities.TRANSPORT_CELLULAR to "CELLULAR",
        NetworkCapabilities.TRANSPORT_ETHERNET to "ETHERNET",
        NetworkCapabilities.TRANSPORT_BLUETOOTH to "BLUETOOTH",
        NetworkCapabilities.TRANSPORT_VPN to "VPN"
    ).filter { (transport, _) -> capabilities.hasTransport(transport) }.joinToString("+") { it.second }
    return "transport=${transports.ifEmpty { "OTHER" }}, " +
        "validated=${capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}, " +
        "captivePortal=${capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)}, " +
        "metered=${!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)}"
}
