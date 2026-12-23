package moe.ouom.neriplayer.core.mcp

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.net.InetAddress
import java.net.NetworkInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.lanltw.session.lanHostAddress
import moe.ouom.neriplayer.lanltw.session.lanNetworkRequest

internal data class McpStatus(val address: String? = null, val starting: Boolean = false, val error: Int? = null)

class ListeningMcpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var server: ListeningStatsHttpServer? = null
    private var boundHost: String? = null
    private var network: Network? = null
    private var watching = false
    private var closed = false
    private var workshop: ModWorkshopGate? = null
    private val socketLock = Any()

    private val monitor = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(lost: Network) {
            scope.launch { if (network == lost) stopSelf() }
        }
        override fun onLinkPropertiesChanged(changed: Network, info: LinkProperties) {
            scope.launch {
                if (network == changed && info.linkAddresses.none { it.address.hostAddress == boundHost }) stopSelf()
            }
        }
    }
    private val hotspot = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val host = boundHost ?: return
            if (network == null) scope.launch {
                if (!withContext(Dispatchers.IO) { hasAddress(host) }) stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (state.value.starting || server != null) return START_NOT_STICKY
        state.value = McpStatus(starting = true)
        val port = intent.getIntExtra(PORT, 0)
        try {
            showNotification()
            scope.launch { startListening(port) }
        } catch (_: RuntimeException) {
            fail(R.string.mcp_failed)
        }
        return START_NOT_STICKY
    }

    private suspend fun startListening(port: Int) {
        try {
            require(port in 1..65535)
            val settings = AppContainer.settingsRepo
            val usbOnly = settings.settingFlow(AutoSettingsSchema.network.listeningMcpUsbOnly).first()
            val host = if (usbOnly) LOOPBACK else withContext(Dispatchers.IO) { lanHostAddress(connectivity) }
            if (host.isEmpty()) return fail(R.string.mcp_unavailable)
            boundHost = host
            // 走 USB 时只听本机地址，网络怎么变都不影响
            if (!usbOnly) watchNetwork(host)
            val gate = ModWorkshopGate(
                this, scope, AppContainer.mods.workshop, settings.settingFlow(AutoSettingsSchema.network.listeningMcpMods)
            )
            workshop = gate
            withContext(Dispatchers.IO) {
                McpAccessToken.get(applicationContext)
                val endpoint = ListeningStatsHttpServer(host, port, { McpAccessToken.get(applicationContext) },
                    ListeningStatsProtocol(AppContainer.playbackStatsRepo::readListeningReport, gate::tools))
                synchronized(socketLock) {
                    if (closed) return@withContext
                    server = endpoint
                    endpoint.start(5000, true)
                }
            }
            if (!closed) state.value = McpStatus(address = "http://$host:$port/mcp")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail(R.string.mcp_failed)
        }
    }

    private fun watchNetwork(host: String) {
        network = connectivity.allNetworks.firstOrNull { candidate ->
            connectivity.getLinkProperties(candidate)?.linkAddresses.orEmpty().any { it.address.hostAddress == host }
        }
        connectivity.registerNetworkCallback(lanNetworkRequest(), monitor)
        watching = true
        ContextCompat.registerReceiver(this, hotspot, IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun hasAddress(host: String) = runCatching {
        NetworkInterface.getByInetAddress(InetAddress.getByName(host))?.isUp == true
    }.getOrDefault(false)

    private fun fail(message: Int) {
        state.value = McpStatus(error = message)
        stopSelf()
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.mcp_title), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, ListeningMcpService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mcp_share).setContentTitle(getString(R.string.mcp_running))
            .setOngoing(true).addAction(0, getString(R.string.mcp_stop), stop).build())
    }

    override fun onDestroy() {
        scope.cancel()
        workshop?.close()
        if (watching) {
            connectivity.unregisterNetworkCallback(monitor)
            runCatching { unregisterReceiver(hotspot) }
        }
        synchronized(socketLock) {
            closed = true
            server?.stop()
            server = null
        }
        state.value = McpStatus(error = state.value.error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val START = "mcp.start"
        private const val STOP = "mcp.stop"
        private const val PORT = "port"
        private const val CHANNEL = "listening_mcp"
        private const val NOTIFICATION_ID = 6580
        private const val LOOPBACK = "127.0.0.1"
        private val state = MutableStateFlow(McpStatus())
        internal val status = state.asStateFlow()
        internal fun start(context: Context, port: Int) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ListeningMcpService::class.java)
                    .setAction(START).putExtra(PORT, port))
            } catch (_: RuntimeException) {
                state.value = McpStatus(error = R.string.mcp_failed)
            }
        }
        internal fun stop(context: Context) {
            context.stopService(Intent(context, ListeningMcpService::class.java))
        }
    }
}
