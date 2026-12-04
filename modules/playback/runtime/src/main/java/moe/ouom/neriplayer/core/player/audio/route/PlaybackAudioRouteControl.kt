@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.audio.route

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession

internal class PlaybackAudioRouteControl(
    private val runtimeSession: PlayerRuntimeSession
) {
    fun handleAudioBecomingNoisyImpl(): Boolean =
        LanPlaybackBinding.interruptOr { runtimeSession.audioDeviceRouteOwner.onAudioBecomingNoisy() }

    fun handleUsbExclusivePlaybackSettingChanged(enabled: Boolean) {
        if (enabled) LanPlaybackBinding.interrupt("OUTPUT")
        runtimeSession.usbPlaybackRouteOwner.changeSetting(enabled)
    }

    fun cancelUsbExclusiveRecovery(reason: String) {
        runtimeSession.usbExclusiveLivenessOwner.cancelJobs()
        NPLogger.d("NERI-UsbExclusive", "cancelUsbExclusiveRecovery(): reason=$reason")
    }
}
