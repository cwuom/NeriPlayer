package moe.ouom.neriplayer.core.startup.logging

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.logging.NPLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsChangeLoggerTest {
    private val usb = booleanPreferencesKey("usb_exclusive_playback")
    private val quality = stringPreferencesKey("audio_quality")
    private val directory = stringPreferencesKey("download_directory_label")

    @Test
    fun `the saved state is logged once and later writes only log what changed`() = runTest {
        logSettings(
            flowOf(
                preferencesOf(usb to false, quality to "exhigh"),
                preferencesOf(usb to true, quality to "exhigh"),
                preferencesOf(usb to true, directory to "Alice")
            )
        )

        val lines = NPLogger.recentLogs().lines().filter { it.contains("Settings: ") }.takeLast(4)

        assertTrue(lines[0], lines[0].contains("Saved settings: [audio_quality=exhigh, usb_exclusive_playback=false]"))
        assertTrue(lines[1], lines[1].contains("usb_exclusive_playback: false -> true"))
        assertTrue(lines[2], lines[2].contains("audio_quality: exhigh -> default"))
        assertTrue(lines[3], lines[3].contains("download_directory_label: default -> text(5)"))
        assertFalse(lines.joinToString(), lines.joinToString().contains("Alice"))
    }

    @Test
    fun `only settings with fixed options show their text`() {
        assertEquals("exhigh", describeSetting("audio_quality", "exhigh"))
        assertEquals("text(5)", describeSetting("network_proxy_endpoint", "proxy"))
        assertEquals("text(5)", describeSetting("setting_added_later", "Alice"))
        assertEquals("set(2)", describeSetting("any", setOf("a", "b")))
    }

    @Test
    fun `a setting that could not be read is subscribed again`() = runTest {
        var subscriptions = 0
        val settings = flow {
            subscriptions += 1
            if (subscriptions < 3) throw IOException("storage busy")
            emit("ready")
        }

        assertEquals("ready", settings.resubscribeOnFailure("unit settings").first())
        assertEquals(3, subscriptions)
    }
}
