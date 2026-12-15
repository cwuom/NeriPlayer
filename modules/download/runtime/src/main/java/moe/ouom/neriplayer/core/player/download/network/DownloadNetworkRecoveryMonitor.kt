package moe.ouom.neriplayer.core.player.download.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.network.DownloadNetworkPolicyTracker
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.playback.shouldTriggerNetworkRecovery
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull
import moe.ouom.neriplayer.data.traffic.currentTrafficNetworkType
import moe.ouom.neriplayer.data.traffic.downloadNetworkTypeOrNull
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess

internal const val DOWNLOAD_NETWORK_POLICY_PREFS = "download_network_policy_state"

internal const val NETWORK_GENERATION_PREF = "network_generation"

internal const val RECOVERY_OPPORTUNITY_COOLDOWN_MS = 2_500L

internal const val DOWNLOAD_TRAFFIC_FLUSH_BYTES = 512L * 1024L

internal fun newDownloadTrafficAccumulator(): TrafficByteAccumulator {
    val appContext = DownloadHosts.environment.applicationContext
    val networkType = appContext.currentTrafficNetworkType()
    return TrafficByteAccumulator(DOWNLOAD_TRAFFIC_FLUSH_BYTES) { bytes ->
        DownloadHosts.environment.recordDownloadBytes(
            networkType = networkType,
            bytes = bytes
        )
    }
}

internal fun persistDownloadNetworkGeneration(context: Context, generation: Long) {
    val persisted = context.applicationContext
        .getSharedPreferences(DOWNLOAD_NETWORK_POLICY_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putLong(NETWORK_GENERATION_PREF, generation.coerceAtLeast(0L))
        .commit()
    if (!persisted) {
        NPLogger.w(AUDIO_DOWNLOAD_TAG, "持久化下载网络代次失败: generation=$generation")
    }
}

internal fun interruptDownloadsForWifiLoss(
    networkType: TrafficNetworkType?,
    reason: String,
    networkGeneration: Long? = null
) {
    if (networkType != TrafficNetworkType.WIFI) {
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "WIFI 下载环境已切换，准备中断下载: reason=$reason, " +
                "nextType=${networkType ?: "UNKNOWN"}"
        )
        GlobalDownloadManager.interruptDownloadsForWifiDisconnected(
            callbackNetworkType = networkType,
            networkGeneration = networkGeneration
        )
    }
}

internal class DownloadNetworkRecoveryMonitor(
    private val httpClient: AudioDownloadHttpClient,
    private val retrySignal: DownloadRetrySignal,
    private val downloadNetworkPolicyTracker: DownloadNetworkPolicyTracker
) {
    private val networkRecoveryMonitorLock = Any()

    private var lastConfirmedInternetAccess = false

    @Volatile
    private var lastRecoveryOpportunityAtMs = 0L

    @Volatile
    private var networkRecoveryMonitorRegistered = false

    @get:VisibleForTesting
    internal val isRegistered: Boolean get() = networkRecoveryMonitorRegistered

    internal fun initialize(context: Context) {
        val appContext = context.applicationContext
        synchronized(networkRecoveryMonitorLock) {
            if (networkRecoveryMonitorRegistered) {
                return
            }
            val connectivityManager: ConnectivityManager =
                appContext.getSystemService(ConnectivityManager::class.java) ?: return
            val initialNetwork = connectivityManager.activeNetwork
            val initialNetworkType = initialNetwork
                ?.let { network -> connectivityManager.getNetworkCapabilities(network) }
                ?.downloadNetworkTypeOrNull()
            val persistedNetworkGeneration = appContext
                .getSharedPreferences(DOWNLOAD_NETWORK_POLICY_PREFS, Context.MODE_PRIVATE)
                .getLong(NETWORK_GENERATION_PREF, 0L)
            downloadNetworkPolicyTracker.seed(
                networkKey = initialNetwork,
                networkType = initialNetworkType,
                initialGeneration = persistedNetworkGeneration
            )
            // 仪器测试会切换共享 SAF 夹具，系统网络回调不能在测试中异步恢复这些文件
            if (DownloadHosts.environment.instrumentationTestActive) return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handleDefaultDownloadNetworkCallback(
                        context = appContext,
                        connectivityManager = connectivityManager,
                        callbackNetwork = network,
                        reason = "network_available"
                    )
                    if (shouldNotifyRecoveryForConfirmedInternet(appContext)) {
                        notifyRecoveryOpportunity("network_available")
                    }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    _networkCapabilities: NetworkCapabilities
                ) {
                    handleDefaultDownloadNetworkCallback(
                        context = appContext,
                        connectivityManager = connectivityManager,
                        callbackNetwork = network,
                        reason = "network_capabilities_changed"
                    )
                    if (shouldNotifyRecoveryForConfirmedInternet(appContext)) {
                        notifyRecoveryOpportunity("network_available")
                    }
                }

                override fun onLost(network: Network) {
                    synchronized(networkRecoveryMonitorLock) {
                        lastConfirmedInternetAccess = false
                    }
                    handleDefaultDownloadNetworkLost(
                        context = appContext,
                        connectivityManager = connectivityManager,
                        network = network
                    )
                }
            }
            val registered = runCatching {
                connectivityManager.registerDefaultNetworkCallback(callback)
                true
            }.getOrDefault(false)
            if (registered) {
                networkRecoveryMonitorRegistered = true
            }
        }
    }

    internal fun notifyRecoveryOpportunity(reason: String) {
        val appContext = DownloadHosts.environment.applicationContext
        val nowMs = System.currentTimeMillis()
        synchronized(networkRecoveryMonitorLock) {
            if (nowMs - lastRecoveryOpportunityAtMs < RECOVERY_OPPORTUNITY_COOLDOWN_MS) {
                NPLogger.d(AUDIO_DOWNLOAD_TAG, "跳过重复下载恢复机会: reason=$reason")
                return
            }
            lastRecoveryOpportunityAtMs = nowMs
        }
        // Connectivity 回调线程不能同步查询 Room/SAF；恢复入口本身会在 IO
        // 协程中做候选检查，没有候选时立即返回
        httpClient.evictDownloadConnections()
        retrySignal.advance()
        GlobalDownloadManager.recoverPendingDownloadsForNetworkRestored(
            context = appContext,
            reason = reason
        )
        NPLogger.d(AUDIO_DOWNLOAD_TAG, "下载恢复机会已触发: reason=$reason")
    }

    internal fun shouldNotifyRecoveryForConfirmedInternet(context: Context): Boolean {
        val confirmed = context.hasConfirmedInternetAccess()
        synchronized(networkRecoveryMonitorLock) {
            val shouldNotify = shouldTriggerNetworkRecovery(
                wasConfirmed = lastConfirmedInternetAccess,
                isConfirmed = confirmed
            )
            lastConfirmedInternetAccess = confirmed
            return shouldNotify
        }
    }

    internal fun handleDefaultDownloadNetworkCallback(
        context: Context,
        connectivityManager: ConnectivityManager,
        callbackNetwork: Network,
        reason: String
    ) {
        val activeNetwork = runCatching { connectivityManager.activeNetwork }
            .getOrElse { error ->
                NPLogger.d(
                    AUDIO_DOWNLOAD_TAG,
                    "忽略网络回调: 无法读取 activeNetwork, error=${error.message}"
                )
                return
        }
        if (activeNetwork != callbackNetwork) {
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "忽略过时网络回调: callback=$callbackNetwork, " +
                    "active=$activeNetwork, reason=$reason"
            )
            // 回调可能在系统切换默认网络的窗口内到达，直接以当前 active
            // 快照收敛一次，避免旧 WIFI 事件把策略留在错误状态
            val currentNetwork = activeNetwork ?: return
            val currentType = runCatching {
                connectivityManager.getNetworkCapabilities(currentNetwork)
                    ?.downloadNetworkTypeOrNull()
            }.getOrElse { error ->
                NPLogger.d(
                    AUDIO_DOWNLOAD_TAG,
                    "忽略过时网络回调的 active 快照: 无法读取 capabilities, " +
                        "error=${error.message}"
                )
                return
            } ?: return
            handleDefaultDownloadNetworkObserved(
                context = context,
                network = currentNetwork,
                networkType = currentType,
                reason = "${reason}_active_snapshot",
                activeNetworkKnown = true
            )
            return
        }
        val activeType = runCatching {
            connectivityManager.getNetworkCapabilities(activeNetwork)
                ?.downloadNetworkTypeOrNull()
        }.getOrElse { error ->
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "忽略网络回调: 无法读取 capabilities, error=${error.message}"
            )
            return
        } ?: run {
            NPLogger.d(AUDIO_DOWNLOAD_TAG, "忽略网络回调: active capabilities 尚未稳定, reason=$reason")
            return
        }
        handleDefaultDownloadNetworkObserved(
            context = context,
            network = callbackNetwork,
            networkType = activeType,
            reason = reason,
            activeNetworkKnown = true
        )
    }

    internal fun handleDefaultDownloadNetworkObserved(
        context: Context,
        network: Network,
        networkType: TrafficNetworkType,
        reason: String,
        activeNetworkKnown: Boolean = true
    ) {
        val observation = downloadNetworkPolicyTracker.observeDefaultNetwork(
            networkKey = network,
            networkType = networkType,
            activeNetworkKey = network,
            activeNetworkKnown = activeNetworkKnown
        )
        if (observation.changed) {
            persistDownloadNetworkGeneration(context, observation.generation)
        }
        if (observation.becameWifi) {
            GlobalDownloadManager.onWifiBoundDownloadNetworkRestored(
                context = context,
                reason = reason,
                networkGeneration = observation.generation
            )
            GlobalDownloadManager.scheduleWifiRecoveryProbe(
                context = context,
                reason = reason
            )
        }
        if (observation.shouldPause) {
            interruptDownloadsForWifiLoss(
                networkType = networkType,
                reason = reason,
                networkGeneration = observation.generation
            )
        }
    }

    internal fun handleDefaultDownloadNetworkLost(
        context: Context,
        connectivityManager: ConnectivityManager,
        network: Network
    ) {
        val activeNetworkSnapshot = runCatching { connectivityManager.activeNetwork }
            .getOrElse { error ->
                NPLogger.d(
                    AUDIO_DOWNLOAD_TAG,
                    "忽略网络丢失回调: 无法读取 activeNetwork, error=${error.message}"
                )
                return
            }
        val shouldPause = downloadNetworkPolicyTracker.onDefaultNetworkLost(
            networkKey = network,
            activeNetworkKey = activeNetworkSnapshot,
            activeNetworkKnown = true
        )
        val networkGeneration = downloadNetworkPolicyTracker.currentGeneration()
        persistDownloadNetworkGeneration(
            context = context,
            generation = networkGeneration
        )
        val nextNetworkType = context.currentDownloadNetworkTypeOrNull()
        if (nextNetworkType == TrafficNetworkType.WIFI) {
            // onLost 可能和新的 WIFI 回调竞态，这里补一次恢复触发
            // 避免漏掉回调后等待中的下载一直停住
            GlobalDownloadManager.scheduleWifiRecoveryProbe(
                context = context,
                reason = "network_lost_replacement_wifi"
            )
            return
        }
        if (!shouldPause) {
            return
        }
        // activeNetwork 切换窗口里网络类型可能暂时为空。此时只暂停传输，
        // 等后续 MOBILE/ROAMING 回调确认后再消费 WIFI 丢失边沿并弹出流量提示
        if (nextNetworkType != null) {
            downloadNetworkPolicyTracker.markWifiLossHandled()
        }
        interruptDownloadsForWifiLoss(
            networkType = nextNetworkType,
            reason = "network_lost",
            networkGeneration = networkGeneration
        )
    }

    internal fun currentDownloadNetworkGeneration(): Long =
        downloadNetworkPolicyTracker.currentGeneration()
}
