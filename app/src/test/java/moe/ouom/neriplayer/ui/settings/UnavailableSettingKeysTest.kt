package moe.ouom.neriplayer.ui.settings

import moe.ouom.neriplayer.core.player.service.lyrics.RomLyricSurfaceSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableSettingKeysTest {
    private val allSupported = RomLyricSurfaceSupport(
        flymeStatusBarLyrics = true,
        xiaomiSuperIsland = true,
        colorOsLockscreenLyrics = true,
    )

    @Test
    fun `status bar lyrics stays available on devices that support it`() {
        assertTrue(resolveUnavailableSettingKeys(allSupported).isEmpty())
    }

    @Test
    fun `status bar lyrics is hidden on devices that do not support it`() {
        assertEquals(
            setOf(STATUS_BAR_LYRICS_SETTING_KEY),
            resolveUnavailableSettingKeys(allSupported.copy(flymeStatusBarLyrics = false))
        )
    }

    @Test
    fun `vendor lyric surfaces are hidden independently`() {
        assertEquals(
            setOf(XIAOMI_SUPER_ISLAND_SETTING_KEY),
            resolveUnavailableSettingKeys(allSupported.copy(xiaomiSuperIsland = false))
        )
        assertEquals(
            setOf(COLOROS_LOCKSCREEN_LYRICS_SETTING_KEY),
            resolveUnavailableSettingKeys(allSupported.copy(colorOsLockscreenLyrics = false))
        )
    }

    @Test
    fun `hidden keys match the persisted setting keys`() {
        assertEquals("xiaomi_super_island_lyric_enabled", XIAOMI_SUPER_ISLAND_SETTING_KEY)
        assertEquals("coloros_lockscreen_lyrics_enabled", COLOROS_LOCKSCREEN_LYRICS_SETTING_KEY)
    }
}
