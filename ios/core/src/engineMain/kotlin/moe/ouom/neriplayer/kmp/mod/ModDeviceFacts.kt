package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.hook.ModNetwork
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModSignal

/** 要一直盯着的两样状态，只在有模组要听时才盯 */
data class ModNeeds(val volume: Boolean = false, val power: Boolean = false)

/** 解码器读出来的声音，不知道的是 0 */
internal class ModSound(val songKey: String, val codec: String, val sampleRateHz: Int, val bitDepth: Int)

/** 手机的几样状态，由界面告诉这里。只说种类，不说设备和网络的名字 */
class ModDeviceFacts internal constructor(private val ui: CoroutineScope) {
    internal val output = MutableStateFlow<ModOutput?>(null)
    internal val network = MutableStateFlow<ModSignal.Network?>(null)
    internal val volume = MutableStateFlow<Int?>(null)
    internal val power = MutableStateFlow<ModSignal.Power?>(null)
    internal val isDark = MutableStateFlow<Boolean?>(null)
    internal val sound = MutableStateFlow<ModSound?>(null)
    private val needs = MutableStateFlow(ModNeeds())

    /** [ModNeeds] 里变成 true 的那一样，要马上报一次现在的样子 */
    fun observeNeeds(onChange: (ModNeeds) -> Unit): Subscription = Subscription(ui.launch { needs.collect { onChange(it) } })

    internal suspend fun needing(change: ModNeeds.(Boolean) -> ModNeeds, use: suspend () -> Unit) {
        needs.update { it.change(true) }
        try {
            use()
        } finally {
            needs.update { it.change(false) }
        }
    }

    /** speaker、wired、bluetooth、usb，别的都算 other */
    fun outputChanged(kind: String) {
        output.value = ModOutput.entries.firstOrNull { it.id == kind } ?: ModOutput.Other
    }

    fun networkChanged(isOnline: Boolean, isCellular: Boolean, isMetered: Boolean) {
        val kind = if (!isOnline) ModNetwork.Offline else if (isCellular) ModNetwork.Cellular else ModNetwork.Wifi
        network.value = ModSignal.Network(kind, isOnline && isMetered)
    }

    /** 从 0 到 1 */
    fun volumeChanged(value: Double) {
        volume.value = (value * 100 + 0.5).toInt().coerceIn(0, 100)
    }

    fun powerChanged(isCharging: Boolean, savesPower: Boolean) {
        power.value = ModSignal.Power(isCharging, savesPower)
    }

    fun themeChanged(isDark: Boolean) {
        this.isDark.value = isDark
    }

    fun soundRead(song: Song, codec: String, sampleRateHz: Int, bitDepth: Int) {
        sound.value = ModSound(song.key, codec, sampleRateHz, bitDepth)
    }
}
