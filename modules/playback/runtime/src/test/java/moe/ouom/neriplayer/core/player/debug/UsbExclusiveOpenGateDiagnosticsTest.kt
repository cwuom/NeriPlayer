package moe.ouom.neriplayer.core.player.debug

import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbExclusiveOpenGateDiagnosticsTest {

    @Test
    fun `deferred open reasons expose their cause without the countdown`() {
        assertEquals(
            "claim_interface_failed:iface=1 LIBUSB_ERROR_BUSY",
            usbExclusiveDeferredOpenCause(
                "native_open_deferred:claim_interface_failed:iface=1 LIBUSB_ERROR_BUSY remainingMs=17000"
            )
        )
        assertEquals("route_jitter", usbExclusiveDeferredOpenCause(" native_open_deferred:route_jitter "))
        listOf(null, "", "native_reopen_cooling_down remainingMs=900", "claim_interface_failed", "native_open_deferred:")
            .forEach { reason -> assertNull(reason, usbExclusiveDeferredOpenCause(reason)) }
    }

    @Test
    fun `a cooldown around a failed open reports the failure`() {
        listOf(
            "claim_interface_failed:iface=1 LIBUSB_ERROR_BUSY",
            "set_alt_failed:iface=2 alt=1",
            "no_compatible_usb_audio_format:uac2={iface=2/alt=1:subslot_mismatch_3}",
            "async_feedback_scheduler_unavailable:feedback=explicit:0x83",
            "sample_rate_unsupported:requested=44100"
        ).forEach { cause ->
            assertEquals(cause, usbExclusiveDeferredOpenFailure("native_open_deferred:$cause remainingMs=17000"))
        }
    }

    @Test
    fun `an unwrapped open error stays a failure after its cooldown expires`() {
        val raw = "claim_interface_failed:iface=1:LIBUSB_ERROR_BUSY"
        assertEquals(raw, usbExclusiveOpenFailure(raw))
        assertEquals(raw, usbExclusiveOpenFailure("native_open_deferred:$raw remainingMs=17000"))
        listOf(
            "native_open_deferred:route_jitter remainingMs=1200",
            "route_jitter",
            "playback_parameters_require_system_processor",
            "usb_exclusive_disabled",
            " ",
            null
        ).forEach { reason -> assertNull(reason, usbExclusiveOpenFailure(reason)) }
    }

    @Test
    fun `cooldowns that only wait for usb to settle are not failures`() {
        listOf(
            "native_open_deferred:route_jitter remainingMs=1200",
            "native_open_deferred:native_close_in_flight count=1",
            "native_open_deferred:usb_device_detached remainingMs=3000",
            "native_open_deferred:native_failure:usb_exclusive_disabled remainingMs=3500",
            "claim_interface_failed:iface=1",
            null
        ).forEach { reason -> assertNull(reason, usbExclusiveDeferredOpenFailure(reason)) }
    }

    @Test
    fun `failure messages name the real cause`() {
        assertEquals(
            CoreCommonR.string.settings_usb_exclusive_issue_device,
            usbExclusiveNativeFailureMessageResId("no_selected_system_usb_audio_output")
        )
        assertEquals(
            CoreCommonR.string.settings_usb_exclusive_issue_device,
            usbExclusiveNativeFailureMessageResId(
                "native_open_deferred:no_compatible_usb_audio_format:uac1={} remainingMs=17000"
            )
        )
        assertEquals(
            CoreCommonR.string.settings_usb_exclusive_issue_permission,
            usbExclusiveNativeFailureMessageResId("usb permission denied")
        )
        assertEquals(
            CoreCommonR.string.settings_usb_exclusive_issue_sample_rate,
            usbExclusiveNativeFailureMessageResId("sample_rate_unsupported:requested=44100")
        )
        assertEquals(
            CoreCommonR.string.settings_usb_exclusive_issue_bit_depth,
            usbExclusiveNativeFailureMessageResId("bit_depth_unsupported:requested=32")
        )
        listOf("usb_device_detached", "transport_failed", "native_open_deferred:route_jitter remainingMs=900")
            .forEach { reason ->
                assertEquals(
                    reason,
                    CoreCommonR.string.settings_usb_exclusive_issue_transport,
                    usbExclusiveNativeFailureMessageResId(reason)
                )
            }
    }
}
