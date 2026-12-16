package moe.ouom.neriplayer.core.startup.logging

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.logging.NPLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsChangeLoggerTest {
    private val usb = booleanPreferencesKey("unit_usb_exclusive")
    private val quality = stringPreferencesKey("unit_quality")
    private val proxy = stringPreferencesKey("unit_proxy")

    @Test
    fun `the saved state is logged once and later writes only log what changed`() = runTest {
        logSettings(
            flowOf(
                preferencesOf(usb to false, quality to "exhigh"),
                preferencesOf(usb to true, quality to "exhigh"),
                preferencesOf(usb to true, proxy to "http://user:pass@10.0.0.1:7890")
            )
        )

        val lines = NPLogger.recentLogs().lines().filter { it.contains("unit_") }

        assertEquals(4, lines.size)
        assertTrue(lines[0], lines[0].contains("Saved settings: {unit_quality=exhigh, unit_usb_exclusive=false}"))
        assertTrue(lines[1], lines[1].contains("unit_usb_exclusive: false -> true"))
        assertTrue(lines[2], lines[2].contains("unit_proxy: default -> text(30, #"))
        assertTrue(lines[3], lines[3].contains("unit_quality: exhigh -> default"))
        assertFalse(lines.joinToString(), lines.joinToString().contains("10.0.0.1"))
    }

    @Test
    fun `an address change is visible without its value`() {
        assertFalse(describeSetting("http://a.example") == describeSetting("http://b.example"))
        assertEquals("set(2)", describeSetting(setOf("a", "b")))
    }
}
