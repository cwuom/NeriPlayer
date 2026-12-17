package moe.ouom.neriplayer.core.player.usb.device

import android.hardware.usb.UsbDevice
import android.media.AudioDeviceInfo
import android.media.AudioManager
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType

internal class UsbSystemAudioOutput<T>(
    val id: Int,
    val type: Int,
    val name: String,
    val address: String,
    val value: T
)

internal fun AudioManager.systemUsbOutputs(): List<UsbSystemAudioOutput<AudioDeviceInfo>>? =
    readUsbDeviceInfo {
        getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { device ->
            val type = device.type
            if (!isUsbOutputType(type) || !device.isSink) return@mapNotNull null
            UsbSystemAudioOutput(
                device.id, type, device.productName?.toString().orEmpty(), device.address.orEmpty(), device
            )
        }
    }

// 系统端口没有 VID 和 PID，须在全部音频主机中核对名称，未授权的同名设备也会造成歧义
internal class UsbOutputHost(selectedKey: String, private val connectedKeys: List<String>) {
    private val selectedKey = canonicalUsbExclusiveDeviceKey(selectedKey)

    fun matches(name: String, ports: List<UsbSystemAudioOutput<*>>): Boolean {
        if (name.isBlank()) return connectedKeys.singleOrNull() == selectedKey
        if (uniqueOwner(name) != selectedKey) return false
        if (connectedKeys.size == 1) return true
        // 多台设备时，另一端口与所有主机名称都不符，也可能是选中设备被系统改了名
        val owners = ports.map { uniqueOwner(it.name) ?: return false }
        return owners.distinct().size == owners.size
    }

    private fun uniqueOwner(name: String): String? =
        connectedKeys.singleOrNull { usbExclusiveDeviceKeyMatchesLabel(it, name) }
}

internal fun Collection<UsbDevice>.outputHost(selectedKey: String): UsbOutputHost {
    val keys = filter { it.hasAudioStreamingInterface() }.map { it.usbExclusiveDeviceKey() }
    return UsbOutputHost(selectedKey, keys)
}

internal fun <T> selectSystemUsbOutput(
    outputs: List<UsbSystemAudioOutput<T>>,
    deviceKey: String,
    host: UsbOutputHost? = null
): UsbExclusiveDeviceSelectionResult<T> {
    val candidates = outputs.sortedBy { it.id }
        .groupBy { it.name.trim().lowercase() to it.address.trim() }
        .values
        .flatMap { ports ->
            // 同一 DAC 可能同时公布不同类型的端口，同类端口重复或名称缺失时不能凭名称去重
            val types = ports.map { it.type }.toSet()
            if (ports.first().name.isBlank() || types.size != ports.size) ports else listOf(ports.first())
        }
    val selection = selectUsbExclusiveDevice(
        candidates = candidates,
        selectedDeviceKey = deviceKey,
        allowSingleFallback = host != null && candidates.singleOrNull()?.name?.isBlank() == true
    ) { usbExclusiveDeviceKeyMatchesLabel(deviceKey, it.name) }
    val selected = selection.device
    if (selected != null && host != null && !host.matches(selected.name, candidates)) {
        return UsbExclusiveDeviceSelectionResult(UsbExclusiveDeviceSelectionOutcome.NONE, null)
    }
    return UsbExclusiveDeviceSelectionResult(selection.outcome, selected?.value)
}
