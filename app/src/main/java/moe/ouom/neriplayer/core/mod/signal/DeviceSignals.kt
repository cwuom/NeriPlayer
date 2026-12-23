package moe.ouom.neriplayer.core.mod.signal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.hook.ModSignal
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.theme.isActualSystemDarkTheme

/** 换网络、转屏和切换应用时系统会连着报几次，停下来再说 */
private const val QUIET_MILLIS = 500L
private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

/** 手机的几样状态。每个流开始收集时才向系统注册，停下就注销 */
@OptIn(FlowPreview::class)
internal class DeviceSignals(private val context: Context) {
    fun volumes(): Flow<ModSignal> {
        val audio = context.getSystemService(AudioManager::class.java)
        return broadcasts(VOLUME_CHANGED).map {
            val stream = AudioManager.STREAM_MUSIC
            ModSignal.Volume(volumePercent(audio.getStreamVolume(stream), audio.getStreamMinVolume(stream), audio.getStreamMaxVolume(stream)))
        }
    }

    fun power(): Flow<ModSignal> {
        val power = context.getSystemService(PowerManager::class.java)
        return broadcasts(Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            .map { action -> ModSignal.Power(chargingAfter(action, ::isPlugged), power.isPowerSaveMode) }
    }

    /** 这个广播一直留着最后一次的内容，读一下就好，不用注册 */
    private fun isPlugged(): Boolean =
        (context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    fun visibility(): Flow<ModSignal> = AppFeedback.appVisibility.debounce(QUIET_MILLIS).map(ModSignal::Visible)

    fun themes(): Flow<ModSignal> {
        val settings = AppContainer.settingsRepo
        return combine(
            settings.forceDarkFlow, settings.followSystemDarkFlow, broadcasts(Intent.ACTION_CONFIGURATION_CHANGED)
        ) { forceDark, followSystem, _ ->
            ModSignal.Theme(ThemePreferenceSnapshot(forceDark = forceDark, followSystemDark = followSystem).resolveUseDark(isActualSystemDarkTheme(context)))
        }.debounce(QUIET_MILLIS)
    }

    fun networks(): Flow<ModSignal> = callbackFlow<ModSignal> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(networkOf(networkCapabilities::hasTransport, networkCapabilities::hasCapability))
            }

            override fun onLost(network: Network) {
                trySend(offline)
            }
        }
        // 已经断网时系统不会回调，先当作没有网，有的话紧接着就会收到
        trySend(offline)
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (error: RuntimeException) {
            // 系统限制每个应用能注册的数量，注册不上时这个事件不来，别的不受影响
            NPLogger.w("DeviceSignals", "default network callback was refused", error)
            awaitClose()
            return@callbackFlow
        }
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate().debounce(QUIET_MILLIS)

    /** 开始时先来一个 null，之后每次广播来一个它的 action */
    private fun broadcasts(vararg actions: String): Flow<String?> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.action)
            }
        }
        trySend(null)
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate()
}

private val offline = ModSignal.Network(ModNetwork.Offline, metered = false)

/** 插拔的广播比电池状态早到一点，以广播说的为准 */
internal fun chargingAfter(action: String?, isPlugged: () -> Boolean): Boolean = when (action) {
    Intent.ACTION_POWER_CONNECTED -> true
    Intent.ACTION_POWER_DISCONNECTED -> false
    else -> isPlugged()
}

internal fun volumePercent(volume: Int, min: Int, max: Int): Int =
    if (max <= min) 0 else ((volume - min) * 100f / (max - min)).roundToInt().coerceIn(0, 100)

/** 现在走的是哪种网络 */
internal fun currentNetwork(context: Context): ModNetwork {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities) ?: return ModNetwork.Offline
    return networkOf(capabilities::hasTransport, capabilities::hasCapability).network
}

/** 认不出底层线路的多半是 VPN，看它计不计流量 */
internal fun networkOf(hasTransport: (Int) -> Boolean, hasCapability: (Int) -> Boolean): ModSignal.Network {
    val metered = !hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    val cellular = when {
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> true
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> false
        else -> metered
    }
    return ModSignal.Network(if (cellular) ModNetwork.Cellular else ModNetwork.Wifi, metered)
}
