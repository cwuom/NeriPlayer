package moe.ouom.neriplayer.core.player.usb.session

import android.content.Context
import moe.ouom.neriplayer.core.player.usb.PlayerManagerUsbExclusiveHostPort
import moe.ouom.neriplayer.core.player.usb.UsbExclusivePlayerHost
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.data.settings.usb.toUsbExclusivePreferences

internal fun interface UsbExclusiveSelectedDeviceKeyPort {
    fun readSelectedDeviceKey(context: Context): String
}

internal object AndroidUsbExclusiveSelectedDeviceKeyPort : UsbExclusiveSelectedDeviceKeyPort {
    private val host: UsbExclusivePlayerHost = PlayerManagerUsbExclusiveHostPort

    override fun readSelectedDeviceKey(context: Context): String {
        if (host.isPlayerInitialized()) {
            return host.usbExclusivePreferences.selectedDeviceKey
        }
        return readPlaybackPreferenceSnapshotSync(context)
            .toUsbExclusivePreferences()
            .selectedDeviceKey
    }
}
