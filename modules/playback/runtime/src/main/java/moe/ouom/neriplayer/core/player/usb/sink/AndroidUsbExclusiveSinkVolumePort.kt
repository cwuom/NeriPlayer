@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.audio.processing.PlaybackVolumeBalanceState
import moe.ouom.neriplayer.core.player.usb.UsbExclusivePlayerHost
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.transport.UsbExclusiveNativeBridge
import moe.ouom.neriplayer.data.model.playback.usb.UsbHardwareVolumeStatus

internal class AndroidUsbExclusiveSinkVolumePort(
    private val fallbackSink: AudioSink,
    private val host: UsbExclusivePlayerHost
) : UsbExclusiveSinkVolumePort {
    override fun bitPerfect(): Boolean = host.usbExclusivePreferences.bitPerfect

    override fun setNativeBitPerfect(handle: Long, enabled: Boolean) {
        UsbExclusiveNativeBridge.setPlayerBitPerfect(handle, enabled)
    }

    override fun channelBalance(): Float = PlaybackVolumeBalanceState.current()

    override fun setNativeChannelBalance(handle: Long, balance: Float) {
        UsbExclusiveNativeBridge.setPlayerBalance(handle, balance)
    }

    override fun setNativeVolume(handle: Long, volume: Float) {
        UsbExclusiveSessionController.setPlayerVolume(handle, volume)
    }

    override fun setFallbackVolume(volume: Float) {
        fallbackSink.setVolume(volume)
    }

    override fun publishVolume(volume: Float) {
        UsbExclusiveAudioPathTracker.updateVolume(volume)
    }

    override fun hardwareVolumeMode(handle: Long): UsbHardwareVolumeStatus =
        UsbExclusiveNativeBridge.hardwareVolumeMode(handle)

    override fun setHardwareVolume(handle: Long, fraction: Float): Boolean =
        UsbExclusiveNativeBridge.setHardwareVolume(handle, fraction)

    override fun publishHardwareVolume(status: UsbHardwareVolumeStatus) {
        UsbExclusiveAudioPathTracker.updateHardwareVolume(status)
    }
}
