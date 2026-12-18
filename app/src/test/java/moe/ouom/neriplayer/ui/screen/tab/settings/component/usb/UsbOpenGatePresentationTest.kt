package moe.ouom.neriplayer.ui.screen.tab.settings.component.usb

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbHardwareVolumeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbOpenGatePresentationTest {

    @Test
    fun `initialization and transient writes offer different actions only during native playback`() {
        val native = UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB
        assertEquals(CoreCommonR.string.settings_usb_exclusive_volume_reconnect,
            usbVolumeIssue(native, UsbHardwareVolumeStatus.RECONNECT))
        assertEquals(CoreCommonR.string.settings_usb_exclusive_volume_failed,
            usbVolumeIssue(native, UsbHardwareVolumeStatus.RETRY))
        assertNull(usbVolumeIssue(native, UsbHardwareVolumeStatus.ACTIVE))
        assertNull(usbVolumeIssue(native, UsbHardwareVolumeStatus.FIXED))
        assertNull(usbVolumeIssue(UsbExclusiveAudioPathState.EFFECTIVE_SYSTEM, UsbHardwareVolumeStatus.RECONNECT))
    }

    @Test
    fun `a cooldown that still blocks opening is shown as waiting`() {
        assertEquals(
            UsbOpenGatePresentation.Waiting,
            usbOpenGatePresentation(
                waitingReason = "native_open_deferred:route_jitter remainingMs=1200",
                liveGateReason = "native_open_deferred:route_jitter remainingMs=800",
                openFailureCause = null
            )
        )
    }

    @Test
    fun `an expired cooldown stops claiming to wait`() {
        listOf("native_open_deferred:route_jitter remainingMs=1200", "native_reopen_cooling_down remainingMs=50")
            .forEach { reason ->
                assertEquals(
                    reason,
                    UsbOpenGatePresentation.Expired,
                    usbOpenGatePresentation(reason, liveGateReason = null, openFailureCause = null)
                )
            }
    }

    @Test
    fun `a cooldown around a failed open is shown as that failure`() {
        assertEquals(
            UsbOpenGatePresentation.Failed,
            usbOpenGatePresentation(
                waitingReason = "native_open_deferred:claim_interface_failed remainingMs=17000",
                liveGateReason = "native_open_deferred:claim_interface_failed remainingMs=16000",
                openFailureCause = "claim_interface_failed"
            )
        )
    }

    @Test
    fun `reasons that are not cooldowns are left to the other states`() {
        listOf(null, "", "none", "mixed_system_output", "native_reconfiguration_cooldown").forEach { reason ->
            assertEquals(
                reason.toString(),
                UsbOpenGatePresentation.None,
                usbOpenGatePresentation(reason, liveGateReason = "native_open_deferred:x", openFailureCause = " ")
            )
        }
    }
}
