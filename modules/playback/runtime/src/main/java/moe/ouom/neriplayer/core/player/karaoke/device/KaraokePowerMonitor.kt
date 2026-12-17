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
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val mutableCondition = MutableStateFlow(KaraokePowerCondition())
    private var listening = false

    val condition: StateFlow<KaraokePowerCondition> = mutableCondition.asStateFlow()

    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

    private val thermalListener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        PowerManager.OnThermalStatusChangedListener { refresh() }
    } else {
        null
    }

    @Synchronized
    fun setListening(enabled: Boolean) {
        if (listening == enabled) return
        listening = enabled
        val manager = powerManager ?: return
        if (enabled) {
            context.registerReceiver(powerSaveReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                manager.addThermalStatusListener(thermalListener as PowerManager.OnThermalStatusChangedListener)
            }
            refresh()
        } else {
            context.unregisterReceiver(powerSaveReceiver)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                manager.removeThermalStatusListener(thermalListener as PowerManager.OnThermalStatusChangedListener)
            }
            mutableCondition.value = KaraokePowerCondition()
        }
    }

    private fun refresh() {
        val manager = powerManager ?: return
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) manager.currentThermalStatus else 0
        mutableCondition.value = KaraokePowerCondition(powerSave = manager.isPowerSaveMode, thermalStatus = thermal)
    }
}
