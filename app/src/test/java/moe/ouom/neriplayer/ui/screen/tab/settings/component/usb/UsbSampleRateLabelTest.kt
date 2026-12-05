package moe.ouom.neriplayer.ui.screen.tab.settings.component.usb

import org.junit.Assert.assertEquals
import org.junit.Test

class UsbSampleRateLabelTest {

    @Test
    fun `whole kHz rates stay integer`() {
        assertEquals("8 kHz", 8_000.formatSampleRate())
        assertEquals("16 kHz", 16_000.formatSampleRate())
        assertEquals("48 kHz", 48_000.formatSampleRate())
        assertEquals("96 kHz", 96_000.formatSampleRate())
        assertEquals("192 kHz", 192_000.formatSampleRate())
        assertEquals("384 kHz", 384_000.formatSampleRate())
    }

    @Test
    fun `fractional kHz rates keep their real sub kHz part`() {
        assertEquals("44.1 kHz", 44_100.formatSampleRate())
        assertEquals("88.2 kHz", 88_200.formatSampleRate())
        assertEquals("176.4 kHz", 176_400.formatSampleRate())
        assertEquals("352.8 kHz", 352_800.formatSampleRate())
        // 余数是 50/25, 旧实现按整百截断会显示成 22.0 kHz / 11.0 kHz
        assertEquals("22.05 kHz", 22_050.formatSampleRate())
        assertEquals("11.025 kHz", 11_025.formatSampleRate())
    }

    @Test
    fun `sub kHz and invalid rates fall back to Hz`() {
        assertEquals("500 Hz", 500.formatSampleRate())
        assertEquals("0 Hz", 0.formatSampleRate())
        assertEquals("0 Hz", (-1).formatSampleRate())
    }
}
