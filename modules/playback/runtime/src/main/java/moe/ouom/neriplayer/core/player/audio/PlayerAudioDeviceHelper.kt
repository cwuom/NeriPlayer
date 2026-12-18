package moe.ouom.neriplayer.core.player.audio

import android.media.AudioDeviceInfo

// 拔出后同一批回调里仍可能包含失效的设备
internal val AudioDeviceInfo?.mediaDeviceType: Int
    get() = try {
        this?.type ?: AudioDeviceInfo.TYPE_UNKNOWN
    } catch (_: RuntimeException) {
        AudioDeviceInfo.TYPE_UNKNOWN
    }

internal fun AudioDeviceInfo.mediaPortId(): Int? = try {
    id.takeIf { it > 0 }
} catch (_: RuntimeException) {
    null
}

internal fun AudioDeviceInfo?.isMediaSink(): Boolean = try {
    this?.isSink == true
} catch (_: RuntimeException) {
    false
}

// 设备在回调送达前就可能被拔掉，产品名还可能受蓝牙权限限制
internal fun AudioDeviceInfo.mediaProductName(): String? = try {
    productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
} catch (_: RuntimeException) {
    null
}

internal fun isBluetoothOutputType(type: Int): Boolean {
    return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
        type == AudioDeviceInfo.TYPE_HEARING_AID ||
        (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ||
        (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
}

internal fun isUsbOutputType(type: Int): Boolean {
    return type == AudioDeviceInfo.TYPE_USB_DEVICE ||
        type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
        type == AudioDeviceInfo.TYPE_USB_HEADSET
}

internal fun isWiredOutputType(type: Int): Boolean {
    return type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
        type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
        isUsbOutputType(type)
}

internal fun isHeadsetLikeOutput(type: Int): Boolean {
    return isBluetoothOutputType(type) || isWiredOutputType(type)
}

internal fun requiresDisconnectConfirmation(type: Int): Boolean {
    return isBluetoothOutputType(type)
}
