package moe.ouom.neriplayer.ui.screen.tab.settings.component.usb

import moe.ouom.neriplayer.data.model.playback.usb.UsbHostDeviceDebugInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbDeviceOptionsTest {
    @Test
    fun `identical DACs share one disabled explanation and a separate DAC can be selected`() {
        val dac = device("DAC", "dac")
        val other = device("Other", "other")
        val control = device("Control", "control").copy(hasAudioStreamingInterface = false)
        val options = usbDeviceOptions(listOf(dac, control, other, dac.copy(deviceName = "port2")), "duplicate")
        assertEquals(
            listOf(
                UsbDeviceSelectionOption(dac.deviceKey, "DAC", "duplicate", enabled = false),
                UsbDeviceSelectionOption(other.deviceKey, "Other", other.vendorProductId)
            ),
            options
        )
        assertEquals(listOf(UsbDeviceSelectionOption(dac.deviceKey, "DAC", dac.vendorProductId)),
            usbDeviceOptions(listOf(dac), "duplicate"))
    }

    @Test
    fun `a partial scan cannot establish that the remaining DAC is unique`() {
        val dac = device("DAC", "dac")
        val option = usbDeviceOptions(listOf(dac), "duplicate", incompleteHint = "scanning").single()
        assertEquals(UsbDeviceSelectionOption(dac.deviceKey, "DAC", "scanning", enabled = false), option)
    }

    private fun device(name: String, label: String) = UsbHostDeviceDebugInfo(
        deviceKey = "usb:7:8:$label",
        deviceName = "port1",
        productName = name,
        manufacturerName = "",
        vendorId = 7,
        productId = 8,
        deviceClass = 1,
        deviceClassName = "AUDIO",
        deviceSubclass = 0,
        deviceProtocol = 0,
        interfaceCount = 1,
        hasAudioInterface = true,
        hasAudioStreamingInterface = true,
        hasPermission = false,
        interfaces = emptyList()
    )
}
