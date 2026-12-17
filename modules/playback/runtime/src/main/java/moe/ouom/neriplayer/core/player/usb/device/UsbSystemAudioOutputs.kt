package moe.ouom.neriplayer.core.player.usb.device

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

internal fun <T> selectSystemUsbOutput(
    outputs: List<UsbSystemAudioOutput<T>>,
    deviceKey: String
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
        allowSingleFallback = usbExclusiveDeviceLabelFromKey(deviceKey) != null
    ) { usbExclusiveDeviceKeyMatchesLabel(deviceKey, it.name) }
    return UsbExclusiveDeviceSelectionResult(selection.outcome, selection.device?.value)
}
