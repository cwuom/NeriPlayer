package moe.ouom.neriplayer.common.device

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceDisplayNameTest {
    @Test
    fun `system device name wins and is trimmed`() {
        assertEquals("一加 15", deviceDisplayName("  一加 15 ", "OnePlus", "PLK110"))
    }

    @Test
    fun `blank system name falls back to manufacturer and model`() {
        assertEquals("OnePlus PLK110", deviceDisplayName(" ", "OnePlus", "PLK110"))
        assertEquals("Xiaomi 24129PN74C", deviceDisplayName(null, "xiaomi", "24129PN74C"))
        assertEquals("Google Pixel 10 Pro XL", deviceDisplayName(null, "Google", "Pixel 10 Pro XL"))
    }

    @Test
    fun `missing parts and a model that already names the maker are not padded or repeated`() {
        assertEquals("ONEPLUS A6000", deviceDisplayName(null, "OnePlus", "ONEPLUS A6000"))
        assertEquals("SM-S9280", deviceDisplayName(null, "", "SM-S9280"))
        assertEquals("OnePlus", deviceDisplayName(null, "OnePlus", ""))
    }
}
