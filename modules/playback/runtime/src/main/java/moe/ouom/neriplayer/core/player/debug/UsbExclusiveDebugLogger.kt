package moe.ouom.neriplayer.core.player.debug

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType
import moe.ouom.neriplayer.common.logging.NPLogger

internal object UsbExclusiveDebugLogger {
    private const val TAG = "NERI-UsbExclusive"

    fun logSnapshot(
        context: Context,
        audioManager: AudioManager,
        reason: String,
        enabled: Boolean,
        preferredDevice: AudioDeviceInfo? = null
    ) {
        val outputDevices = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrElse { error ->
            NPLogger.w(TAG, "snapshot($reason): failed to query audio outputs", error)
            emptyList()
        }
        val usbOutputs = outputDevices.count { isUsbOutputType(it.mediaDeviceType) }

        NPLogger.d(
            TAG,
            "snapshot($reason): enabled=$enabled, preferred=${preferredDevice.describeAudioDevice()}, " +
                "audioOutputs=${outputDevices.size}, usbAudioOutputs=$usbOutputs, " +
                "outputs=${outputDevices.joinToString(prefix = "[", postfix = "]") { it.describeAudioDevice() }}"
        )
        logUsbHostDevices(context, reason)
    }

    fun logAudioDeviceCallback(
        reason: String,
        devices: Array<out AudioDeviceInfo>?
    ) {
        NPLogger.d(
            TAG,
            "$reason: count=${devices?.size ?: 0}, " +
                "devices=${devices.orEmpty().joinToString(prefix = "[", postfix = "]") { it.describeAudioDevice() }}"
        )
    }

    fun logFocusPolicy(
        usbExclusivePlayback: Boolean,
        allowMixedPlayback: Boolean,
        handleFocus: Boolean
    ) {
        NPLogger.d(
            TAG,
            "audioFocusPolicy(): usbExclusivePlayback=$usbExclusivePlayback, " +
                "allowMixedPlayback=$allowMixedPlayback, handleFocus=$handleFocus"
        )
    }

    private fun logUsbHostDevices(context: Context, reason: String) {
        val usbManager = try {
            context.getSystemService(Context.USB_SERVICE) as? UsbManager
        } catch (_: RuntimeException) {
            null
        }
        if (usbManager == null) {
            NPLogger.w(TAG, "usbHost($reason): UsbManager unavailable")
            return
        }

        val devices = runCatching {
            usbManager.deviceList.values.toList()
        }.getOrElse { error ->
            NPLogger.w(TAG, "usbHost($reason): failed to query USB devices", error)
            emptyList()
        }

        NPLogger.d(
            TAG,
            "usbHost($reason): devices=${devices.size}, " +
                "list=${devices.joinToString(prefix = "[", postfix = "]") { device -> describeSafely { device.describeUsbDevice(usbManager) } }}"
        )
    }

    // 诊断只需要类型和能力，避免读取蓝牙地址和用户设置的设备名称
    private fun AudioDeviceInfo?.describeAudioDevice(): String {
        if (this == null) return "none"
        return describeSafely {
            val outputType = type
            "id=$id,type=${audioDeviceTypeName(outputType)}($outputType),sink=$isSink,source=$isSource," +
                "rates=${sampleRates.compactForLog()},channels=${channelCounts.compactForLog()}," +
                "encodings=${encodings.compactForLog()}"
        }
    }

    private inline fun describeSafely(description: () -> String): String = try {
        description()
    } catch (error: RuntimeException) {
        "unavailable:${error.javaClass.simpleName}"
    }

    private fun UsbDevice.describeUsbDevice(usbManager: UsbManager): String {
        val permissionState = runCatching { usbManager.hasPermission(this) }
            .fold(
                onSuccess = { it.toString() },
                onFailure = { "error:${it.javaClass.simpleName}" }
            )

        return "name=$deviceName,vendor=$vendorId,product=$productId," +
            "class=${usbClassName(deviceClass)}($deviceClass),subclass=$deviceSubclass," +
            "protocol=$deviceProtocol,interfaces=$interfaceCount,hasPermission=$permissionState"
    }

    private fun IntArray.compactForLog(maxItems: Int = 8): String {
        if (isEmpty()) return "[]"
        val visible = take(maxItems).joinToString(prefix = "[", postfix = "]")
        return if (size <= maxItems) visible else "$visible+$size"
    }

    private fun audioDeviceTypeName(type: Int): String {
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "LINE_ANALOG"
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LINE_DIGITAL"
            AudioDeviceInfo.TYPE_DOCK -> "DOCK"
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
            else -> bleAudioDeviceTypeName(type) ?: "UNKNOWN"
        }
    }

    private fun bleAudioDeviceTypeName(type: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return when (type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> "BLE_BROADCAST"
            else -> null
        }
    }

    private fun usbClassName(deviceClass: Int): String {
        return when (deviceClass) {
            android.hardware.usb.UsbConstants.USB_CLASS_AUDIO -> "AUDIO"
            android.hardware.usb.UsbConstants.USB_CLASS_COMM -> "COMM"
            android.hardware.usb.UsbConstants.USB_CLASS_HID -> "HID"
            android.hardware.usb.UsbConstants.USB_CLASS_HUB -> "HUB"
            android.hardware.usb.UsbConstants.USB_CLASS_MASS_STORAGE -> "MASS_STORAGE"
            android.hardware.usb.UsbConstants.USB_CLASS_PER_INTERFACE -> "PER_INTERFACE"
            android.hardware.usb.UsbConstants.USB_CLASS_VENDOR_SPEC -> "VENDOR_SPEC"
            else -> "UNKNOWN"
        }
    }
}
