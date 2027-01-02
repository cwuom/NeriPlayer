package moe.ouom.neriplayer.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableSettingKeysTest {

    @Test
    fun `only supported displays offer the tablet navigation switch`() {
        val key = "hide_tablet_navigation_bar"
        assertTrue(key in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = false))
        assertTrue(key !in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true))
    }

    @Test
    fun `script conversion is only offered when the system has a Chinese language`() {
        val key = "lyric_chinese_conversion_enabled"
        assertTrue(key in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true, readsChinese = false))
        assertTrue(key !in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true, readsChinese = true))
    }

    @Test
    fun `spatial audio is only offered when its library can run`() {
        for (key in listOf("spatial_audio_enabled", "spatial_app_render_enabled")) {
            assertTrue(key in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true, spatialAudioSupported = false))
            assertTrue(key !in unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true, spatialAudioSupported = true))
        }
    }

    @Test
    fun `status bar lyrics stays available on devices that support it`() {
        assertTrue(
            resolveUnavailableSettingKeys(statusBarLyricsSupported = true).isEmpty()
        )
    }

    @Test
    fun `status bar lyrics is hidden on devices that do not support it`() {
        assertEquals(
            setOf(STATUS_BAR_LYRICS_SETTING_KEY),
            resolveUnavailableSettingKeys(statusBarLyricsSupported = false)
        )
    }
}
