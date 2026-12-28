package moe.ouom.neriplayer.core.player.usb.device

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_DEVICE_KEY

private const val TAG = "UsbExclusiveDeviceAccess"

internal fun Context.usbServiceOrNull(): UsbManager? =
    readUsbDeviceInfo { getSystemService(Context.USB_SERVICE) as? UsbManager }

internal fun Context.audioServiceOrNull(): AudioManager? =
    readUsbDeviceInfo { getSystemService(Context.AUDIO_SERVICE) as? AudioManager }

internal inline fun <T> readUsbDeviceInfo(read: () -> T): T? = try {
    read()
} catch (error: RuntimeException) {
    NPLogger.w(TAG, "USB device information unavailable: ${error.javaClass.simpleName}")
    null
}

// 没有授权或选中的 DAC 暂不可用时，不能把已连接的设备当作不存在
internal fun hasNoUsbAudioDevice(context: Context): Boolean = runCatching {
    val app = context.applicationContext
    val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    if (audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.isSink && it.isUsbAudioDeviceType() }) {
        return false
    }
    val usb = app.getSystemService(Context.USB_SERVICE) as? UsbManager
        ?: return !app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
    usb.deviceList.values.none { it.hasAudioStreamingInterface() }
}.getOrDefault(false)

internal fun hasPermittedUsbAudioOutput(
    context: Context,
    selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
): Boolean {
    var systemListsNone = false
    val output = selectedUsbOutput(context, selectedDeviceKey) { audioManager, usbManager ->
        systemListsNone = isSystemUsbAudioRoutingAbsent(audioManager, usbManager, selectedDeviceKey)
    }
    return output != null || systemListsNone
}

/** 系统为选中的 DAC 公布的输出，系统播放可以指定从它出声；没有或者查不到时返回 null */
internal fun systemUsbAudioOutput(
    context: Context,
    selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
): AudioDeviceInfo? = selectedUsbOutput(context, selectedDeviceKey) { _, _ -> }

private inline fun selectedUsbOutput(
    context: Context,
    selectedDeviceKey: String,
    whenSystemListsNone: (AudioManager, UsbManager) -> Unit
): AudioDeviceInfo? {
    val appContext = context.applicationContext ?: context
    val usbManager = appContext.usbServiceOrNull()
        ?: return null
    val devices = readUsbDeviceInfo { usbManager.deviceList.values.toList() } ?: return null
    val target = selectPermittedUsbAudioDevice(usbManager, selectedDeviceKey, devices).device ?: return null
    val audioManager = appContext.audioServiceOrNull()
        ?: return null
    val outputs = audioManager.systemUsbOutputs() ?: return null
    if (outputs.isEmpty()) {
        whenSystemListsNone(audioManager, usbManager)
        return null
    }
    val host = readUsbDeviceInfo { devices.outputHost(target.usbExclusiveDeviceKey()) } ?: return null
    return selectSystemUsbOutput(outputs, selectedDeviceKey, host).device
}

/**
 * 开发者选项"停用 USB 音频转接"打开后，系统不再为 DAC 发布任何 USB 音频设备，
 * AudioManager 的输入输出里都找不到它；native 独占本来就绕开系统音频，
 * 这时以 UsbManager 中已授权、带播放端点的选中设备为准。
 * 系统列出了 USB 录音设备而没有播放设备时转接仍然开着，只是这台设备不能播放，不算缺席
 */
internal fun isSystemUsbAudioRoutingAbsent(
    context: Context,
    selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
): Boolean {
    val appContext = context.applicationContext ?: context
    val audioManager = appContext.audioServiceOrNull()
        ?: return false
    val usbManager = appContext.usbServiceOrNull()
        ?: return false
    return isSystemUsbAudioRoutingAbsent(audioManager, usbManager, selectedDeviceKey)
}

private fun isSystemUsbAudioRoutingAbsent(
    audioManager: AudioManager,
    usbManager: UsbManager,
    selectedDeviceKey: String
): Boolean {
    // 查询失败或拿不到列表时不能断定系统没有发布 USB 设备
    val systemDevices = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
    }
        .getOrNull()
        ?: return false
    if (readUsbDeviceInfo { systemDevices.any { it.isUsbAudioDeviceType() } } != false) return false
    val selection = selectPermittedUsbAudioDevice(usbManager, selectedDeviceKey)
    if (selection.outcome != UsbExclusiveDeviceSelectionOutcome.SELECTED) return false
    return readUsbDeviceInfo { selection.device?.hasAudioStreamingOutputEndpoint() } == true
}

internal fun openPermittedUsbAudioDevice(
    context: Context,
    selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
): Pair<UsbDevice, UsbDeviceConnection>? {
    val usbManager = (context.applicationContext ?: context).usbServiceOrNull() ?: return null
    val selection = selectPermittedUsbAudioDevice(usbManager, selectedDeviceKey)
    val targetDevice = when (selection.outcome) {
        UsbExclusiveDeviceSelectionOutcome.SELECTED -> selection.device ?: return null
        UsbExclusiveDeviceSelectionOutcome.AMBIGUOUS -> {
            // auto 且在场多个 USB 音频设备:拒绝而非静默取首个,交由上层回退普通音频
            NPLogger.w(
                TAG,
                "openPermittedUsbAudioDevice(): ambiguous selection, refusing to guess"
            )
            return null
        }
        UsbExclusiveDeviceSelectionOutcome.NONE -> return null
    }
    val connection = readUsbDeviceInfo { usbManager.openDevice(targetDevice) } ?: return null
    return targetDevice to connection
}

internal fun selectPermittedUsbAudioDevice(
    usbManager: UsbManager,
    selectedDeviceKey: String,
    devices: Collection<UsbDevice>? = null
): UsbExclusiveDeviceSelectionResult<UsbDevice> {
    // 匹配中途失去设备身份时，不能把剩下的同型号设备当成唯一匹配
    return readUsbDeviceInfo {
        // 无名设备只有型号可比，未授权的同型号设备也会造成歧义
        val checkPermissionAfterSelection = selectedDeviceKey.unnamedUsbDeviceKeyOrNull() != null
        val candidates = (devices ?: usbManager.deviceList.values)
            .sortedBy { it.deviceName }
            .filter { device ->
                (checkPermissionAfterSelection || runCatching { usbManager.hasPermission(device) }.getOrDefault(false)) &&
                    device.hasAudioStreamingInterface()
            }
        val selection = selectUsbExclusiveDevice(
            candidates = candidates,
            selectedDeviceKey = selectedDeviceKey,
            allowSingleFallback = false
        ) { device -> device.matchesUsbExclusiveDeviceKey(selectedDeviceKey) }
        val device = selection.device
        if (!checkPermissionAfterSelection || device == null) return@readUsbDeviceInfo selection
        if (candidates.count { it.vendorId == device.vendorId && it.productId == device.productId } > 1) {
            return@readUsbDeviceInfo UsbExclusiveDeviceSelectionResult<UsbDevice>(
                UsbExclusiveDeviceSelectionOutcome.AMBIGUOUS, null
            )
        }
        if (usbManager.hasPermission(device)) selection else null
    } ?: UsbExclusiveDeviceSelectionResult(UsbExclusiveDeviceSelectionOutcome.NONE, null)
}

internal fun UsbDevice.hasAudioStreamingInterface(): Boolean {
    return (0 until interfaceCount).any { index ->
        getInterface(index).isAudioStreamingInterface()
    }
}

private fun UsbDevice.hasAudioStreamingOutputEndpoint(): Boolean {
    return (0 until interfaceCount).any { index ->
        val usbInterface = getInterface(index)
        usbInterface.isAudioStreamingInterface() &&
            (0 until usbInterface.endpointCount).any { endpointIndex ->
                val endpoint = usbInterface.getEndpoint(endpointIndex)
                // 录音接口的 OUT 反馈端点不算播放端点，native 也只接受 data 端点
                isIsochronousAudioDataOutEndpoint(endpoint.address, endpoint.attributes)
            }
    }
}

/**
 * 系统没有发布 USB 音频设备时，从已授权选中设备的描述符读出播放接口支持的声道数。
 * 只为读描述符临时开一个连接，不认领接口，不影响正在进行的独占会话；读不到返回空列表
 */
internal fun permittedUsbAudioOutputChannelCounts(
    context: Context,
    selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY,
    expectedDevice: UsbDevice? = null
): List<Int> {
    val appContext = context.applicationContext ?: context
    val usbManager = appContext.usbServiceOrNull() ?: return emptyList()
    val selection = selectPermittedUsbAudioDevice(usbManager, selectedDeviceKey)
    if (selection.outcome != UsbExclusiveDeviceSelectionOutcome.SELECTED) return emptyList()
    val device = selection.device ?: return emptyList()
    return runCatching {
        if (expectedDevice != null &&
            (device.deviceId != expectedDevice.deviceId || device.deviceName != expectedDevice.deviceName)
        ) return emptyList()
        val connection = usbManager.openDevice(device) ?: return emptyList()
        try {
            usbAudioOutputChannelCounts(connection.rawDescriptors)
        } finally {
            connection.close()
        }
    }.getOrElse { error ->
        NPLogger.w(TAG, "permittedUsbAudioOutputChannelCounts(): descriptor read failed", error)
        emptyList()
    }
}

private fun UsbInterface.isAudioStreamingInterface(): Boolean =
    interfaceClass == UsbConstants.USB_CLASS_AUDIO && interfaceSubclass == 0x02

private fun AudioDeviceInfo.isUsbAudioDeviceType(): Boolean {
    return type == AudioDeviceInfo.TYPE_USB_DEVICE ||
        type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
        type == AudioDeviceInfo.TYPE_USB_HEADSET
}
