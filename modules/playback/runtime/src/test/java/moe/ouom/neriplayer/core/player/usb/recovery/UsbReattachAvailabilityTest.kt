package moe.ouom.neriplayer.core.player.usb.recovery

import moe.ouom.neriplayer.data.model.playback.usb.UsbAudioOutputDebugInfo
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveDiagnosticsSnapshot
import moe.ouom.neriplayer.data.model.playback.usb.UsbHostDeviceDebugInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class UsbReattachAvailabilityTest {

    @Test
    fun `a system usb output makes the selected output available`() {
        val availability = diagnostics(selectedOutput = mock(UsbAudioOutputDebugInfo::class.java))
            .toReattachAvailability()

        assertEquals(UsbReattachAvailability(false, true, false), availability)
    }

    @Test
    fun `disabled usb audio routing counts as an available output`() {
        val availability = diagnostics(routingAbsent = true, hostPermission = true).toReattachAvailability()

        assertEquals(UsbReattachAvailability(false, true, true), availability)
    }

    @Test
    fun `disabled routing already proves the selected dac is permitted`() {
        // 诊断里排在前面的可能是另一台未授权的音频设备
        val availability = diagnostics(routingAbsent = true, hostPermission = false).toReattachAvailability()

        assertEquals(UsbReattachAvailability(false, true, true), availability)
    }

    @Test
    fun `no output and no host report nothing available`() {
        val availability = diagnostics(canRequestPermission = true).toReattachAvailability()

        assertEquals(UsbReattachAvailability(true, false, false), availability)
    }

    @Test
    fun `a selected host without permission is not granted`() {
        val availability = diagnostics(hostPermission = false).toReattachAvailability()

        assertEquals(UsbReattachAvailability(false, false, false), availability)
    }

    private fun diagnostics(
        selectedOutput: UsbAudioOutputDebugInfo? = null,
        routingAbsent: Boolean = false,
        hostPermission: Boolean? = null,
        canRequestPermission: Boolean = false,
    ): UsbExclusiveDiagnosticsSnapshot {
        val host = hostPermission?.let { granted ->
            mock(UsbHostDeviceDebugInfo::class.java).also { `when`(it.hasPermission).thenReturn(granted) }
        }
        return mock(UsbExclusiveDiagnosticsSnapshot::class.java).also {
            `when`(it.selectedUsbOutput).thenReturn(selectedOutput)
            `when`(it.systemUsbAudioRoutingAbsent).thenReturn(routingAbsent)
            `when`(it.selectedUsbHostDevice).thenReturn(host)
            `when`(it.canRequestPermission).thenReturn(canRequestPermission)
        }
    }
}
