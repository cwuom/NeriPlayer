package moe.ouom.neriplayer.core.player.debug

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbExclusiveSystemRouteSummaryTest {

    @Test
    fun `disabled usb exclusive ignores every route signal`() {
        assertEquals("DISABLED", summary(enabled = false, systemOutput = true, routingAbsent = true))
    }

    @Test
    fun `a listed system usb output is the system route`() {
        assertEquals("SYSTEM_USB_AUDIO_ROUTE", summary(enabled = true, systemOutput = true, routingAbsent = true))
    }

    @Test
    fun `a permitted dac the system never published is reported as disabled routing`() {
        assertEquals(
            "SYSTEM_USB_AUDIO_ROUTING_DISABLED",
            summary(enabled = true, systemOutput = false, routingAbsent = true)
        )
    }

    @Test
    fun `without an output or a permitted dac the route is still pending`() {
        assertEquals(
            "WAITING_FOR_USB_AUDIO_OUTPUT",
            summary(enabled = true, systemOutput = false, routingAbsent = false)
        )
    }

    private fun summary(enabled: Boolean, systemOutput: Boolean, routingAbsent: Boolean): String =
        usbExclusiveSystemRouteSummary(
            usbExclusiveEnabled = enabled,
            selectedUsbOutputAvailable = systemOutput,
            systemUsbAudioRoutingAbsent = routingAbsent
        )
}
