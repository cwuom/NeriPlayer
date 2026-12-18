package moe.ouom.neriplayer.core.player.usb.device

import android.hardware.usb.UsbDevice
import android.media.AudioDeviceInfo
import android.media.AudioManager
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.data.model.settings.usb.normalizeUsbExclusiveDeviceKey

// 系统端口名照抄声卡列表的“驱动名 - 短名称”，USB 声卡的驱动名固定为 USB-Audio，主机侧的产品名没有这一段
private const val ALSA_USB_DRIVER_PREFIX = "USB-Audio - "

internal class UsbSystemAudioOutput<T>(
    val id: Int,
    val type: Int,
    systemName: String,
    val address: String,
    val value: T
) {
    val name: String = systemName.removePrefix(ALSA_USB_DRIVER_PREFIX).trim()
}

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

// ALSA 的 shortname 包含末尾空字符，最多保留 31 个 UTF-8 字节
private const val ALSA_SHORT_NAME_BYTES = 31

internal class UsbHostLabel(val key: String, product: String?) {
    private val shortName = product?.encodeToByteArray()
        ?.takeIf { it.size > ALSA_SHORT_NAME_BYTES }
        ?.decodeToString(endIndex = ALSA_SHORT_NAME_BYTES)
        ?.removeSuffix("\uFFFD")
        ?.trimEnd()
    private val idName = usbExclusiveDeviceIdName(key)

    fun matchesShortName(name: String): Boolean =
        name.isNotBlank() && (name.equals(shortName, ignoreCase = true) || name.equals(idName, ignoreCase = true))
}

// 系统端口没有 VID 和 PID，须在全部音频主机中核对名称，未授权的同名设备也会造成歧义
internal class UsbOutputHost(selectedKey: String, private val connected: List<UsbHostLabel>) {
    private val selectedKey = normalizeUsbExclusiveDeviceKey(selectedKey)

    fun acceptsSinglePort(name: String): Boolean {
        val only = connected.singleOrNull() ?: return false
        return only.key == selectedKey && (name.isBlank() || only.matchesShortName(name))
    }

    fun matches(name: String, ports: List<UsbSystemAudioOutput<*>>): Boolean {
        if (ports.size == 1 && acceptsSinglePort(name)) return true
        if (name.isBlank()) return false
        if (uniqueOwner(name) != selectedKey) return false
        if (connected.size == 1) return true
        // 多台设备时，另一端口与所有主机名称都不符，也可能是选中设备被系统改了名
        val owners = ports.map { uniqueOwner(it.name) ?: return false }
        return owners.distinct().size == owners.size
    }

    private fun uniqueOwner(name: String): String? {
        if (connected.any { it.matchesShortName(name) }) return null
        return connected.singleOrNull { usbExclusiveDeviceKeyMatchesLabel(it.key, name) }?.key
    }
}

internal fun Collection<UsbDevice>.outputHost(selectedKey: String): UsbOutputHost {
    val hosts = filter { it.hasAudioStreamingInterface() }.map { device ->
        val product = device.productName
        UsbHostLabel(device.usbExclusiveDeviceKey(product), product)
    }
    return UsbOutputHost(selectedKey, hosts)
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
        allowSingleFallback = candidates.singleOrNull()?.let { host?.acceptsSinglePort(it.name) } == true
    ) { usbExclusiveDeviceKeyMatchesLabel(deviceKey, it.name) }
    val selected = selection.device
    if (selected != null && host != null && !host.matches(selected.name, candidates)) {
        return UsbExclusiveDeviceSelectionResult(UsbExclusiveDeviceSelectionOutcome.NONE, null)
    }
    return UsbExclusiveDeviceSelectionResult(selection.outcome, selected?.value)
}
