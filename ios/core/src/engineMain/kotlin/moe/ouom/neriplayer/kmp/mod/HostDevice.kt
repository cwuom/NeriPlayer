package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.ModVibration
import moe.ouom.neriplayer.mod.broker.ModVolume

/** 震动由界面来做。系统音量在 iOS 上只有用户自己能调，应用没有这个入口 */
internal class HostDevice(private val screen: HostScreen) : ModDevice {
    override fun vibrate(vibration: ModVibration): Boolean = screen.surface?.run {
        when (vibration) {
            is ModVibration.Preset -> vibrate(vibration.id)
            is ModVibration.Pattern -> vibrate(vibration.millis)
        }
    } == true

    override fun volume(): ModVolume = throw IOException(FIXED)
    override fun setVolume(level: Int) = throw IOException(FIXED)

    private companion object {
        const val FIXED = "iOS does not let apps read or change the volume of the device"
    }
}
