package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import android.os.Build
import android.os.PowerManager
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeHeat
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.deviceSignal

/** 省电或明显发热时先停着；凉到比开始限制时更低才接着做 */
internal class PrepareConditions(private val read: () -> KaraokePowerCondition) {
    constructor(context: Context) : this({ readCondition(context) })

    private var heat = KaraokeHeat()

    fun hold(): PrepareHold? {
        val condition = read()
        heat = heat.next(condition)
        return when {
            condition.powerSave -> PrepareHold.POWER_SAVER
            heat.forced -> PrepareHold.HOT
            else -> null
        }
    }
}

private fun readCondition(context: Context): KaraokePowerCondition {
    val manager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return KaraokePowerCondition()
    return KaraokePowerCondition(
        powerSave = deviceSignal("power saver") { manager.isPowerSaveMode } == true,
        thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            deviceSignal("thermal status") { manager.currentThermalStatus } ?: 0
        } else {
            0
        }
    )
}
