package moe.ouom.neriplayer.core.player.karaoke.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.common.logging.NPLogger

/** 系统对功耗的要求；thermalStatus 取 PowerManager.THERMAL_STATUS_* */
internal data class KaraokePowerCondition(
    val powerSave: Boolean = false,
    val thermalStatus: Int = 0
) {
    /** 开始发热，应当降低负载 */
    val warm: Boolean get() = thermalStatus >= THERMAL_MODERATE

    /** 完全没有发热 */
    val cool: Boolean get() = thermalStatus == 0

    /** 系统要求明显降低负载，停止人声分离 */
    val overheated: Boolean get() = thermalStatus >= THERMAL_SEVERE

    private companion object {
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
    }
}

/** 只在卡拉 OK 开启期间监听省电模式和温度状态 */
internal class KaraokePowerMonitor(private val context: Context) {
    private class Registration(val manager: PowerManager) {
        var receiver: BroadcastReceiver? = null
        var removeThermal: (() -> Unit)? = null
    }

    private val mutableCondition = MutableStateFlow(KaraokePowerCondition())
    private var current: Registration? = null

    val condition: StateFlow<KaraokePowerCondition> = mutableCondition.asStateFlow()

    @Synchronized
    fun setListening(enabled: Boolean) {
        if (!enabled) {
            stop()
            return
        }
        if (current != null) return
        val manager = deviceSignal("power service") {
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        } ?: return
        val registration = Registration(manager)
        current = registration
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = refresh(registration)
        }
        registration.receiver = deviceSignal("register power saver") {
            context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            receiver
        }
        refresh(registration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = PowerManager.OnThermalStatusChangedListener { refresh(registration, it) }
            if (deviceSignal("register thermal") { manager.addThermalStatusListener(listener) } != null) {
                registration.removeThermal = { manager.removeThermalStatusListener(listener) }
            }
        }
    }

    private fun stop() {
        val registration = current ?: return
        // 先作废旧回调，单项注销失败也不应影响另一项
        current = null
        registration.receiver?.let { receiver ->
            deviceSignal("unregister power saver") { context.unregisterReceiver(receiver) }
        }
        registration.removeThermal?.let { remove -> deviceSignal("unregister thermal", remove) }
        // 注销监听并不代表设备已经降温，重开时读数失败还需要上一次的温度
        mutableCondition.value = mutableCondition.value.copy(powerSave = false)
    }

    @Synchronized
    private fun refresh(registration: Registration, reported: Int? = null) {
        if (current !== registration) return
        val manager = registration.manager
        val previous = mutableCondition.value
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            reported ?: deviceSignal("thermal status") { manager.currentThermalStatus } ?: previous.thermalStatus
        } else {
            0
        }
        val saver = deviceSignal("power saver") { manager.isPowerSaveMode } ?: previous.powerSave
        mutableCondition.value = KaraokePowerCondition(powerSave = saver, thermalStatus = thermal)
    }
}

// 厂商服务可能在运行时拒绝访问或暂时断开，仅包住系统调用
internal inline fun <T> deviceSignal(name: String, read: () -> T): T? = try {
    read()
} catch (error: RuntimeException) {
    NPLogger.w("NERI-Karaoke", "Unavailable device signal: $name", error)
    null
}
