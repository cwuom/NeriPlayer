package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.ModVolume
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration

/** 震动和提示音由界面来做。系统音量在 iOS 上只有用户自己能调，应用没有这个入口 */
internal class HostDevice(private val screen: HostScreen) : ModDevice {
    override fun vibrate(vibration: ModVibration): Boolean =
        vibration.beats().let { beats -> beats.isNotEmpty() && screen.surface?.vibrate(beats) == true }

    override fun haptics(): ModHaptics {
        val isOn = screen.surface?.canVibrate() == true
        return ModHaptics(isOn, strength = isOn, curve = isOn, tuned = if (isOn) HapticFeel.entries.toSet() else emptySet())
    }

    /** 手机是不是静音只有系统知道，静音时它自己不响 */
    override fun sound(sound: ByteArray, volume: Float): Boolean {
        val shown = screen.surface ?: return false
        shown.playSound(sound.asData(), volume)?.let { throw IOException(it) }
        return true
    }

    override fun volume(): ModVolume = throw IOException(FIXED)
    override fun setVolume(level: Int) = throw IOException(FIXED)

    private companion object {
        const val FIXED = "iOS does not let apps change the volume of the device"
    }
}
