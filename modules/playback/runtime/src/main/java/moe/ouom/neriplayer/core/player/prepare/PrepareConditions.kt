package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeHeat
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.deviceSignal

/** 省电或明显发热时先停着；凉到比开始限制时更低才接着做 */
internal class PrepareConditions(private val read: () -> KaraokePowerCondition) {
    constructor(context: Context) : this({ readCondition(context) })

    private var heat = KaraokeHeat()

    fun hold(): PrepareHold? {
        val condition = read()
        val hot = isHot(condition)
        return when {
            condition.powerSave -> PrepareHold.POWER_SAVER
            hot -> PrepareHold.HOT
            else -> null
        }
    }

    /** 听的人正等着用的，省电时也做，发热时才停 */
    suspend fun awaitCool() {
        while (isHot(read())) delay(CHECK_MS)
    }

    private fun isHot(condition: KaraokePowerCondition): Boolean {
        heat = heat.next(condition)
        return heat.forced
    }
}

/** 干活时隔一阵看一眼，[mayGoOn] 说不行就停下，返回 null */
internal suspend fun <T : Any> whileAllowed(mayGoOn: () -> Boolean, work: suspend () -> T): T? = coroutineScope {
    val working = async { work() }
    val watching = async { do delay(CHECK_MS) while (mayGoOn()) }
    val done: T? = select {
        working.onAwait { it }
        watching.onAwait { null }
    }
    working.cancel()
    watching.cancel()
    done
}

/** 多久看一次能不能继续 */
internal const val CHECK_MS = 15_000L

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
