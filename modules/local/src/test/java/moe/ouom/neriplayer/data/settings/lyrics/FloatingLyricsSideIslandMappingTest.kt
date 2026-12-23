package moe.ouom.neriplayer.data.settings.lyrics

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import moe.ouom.neriplayer.data.settings.toFloatingLyricsPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingLyricsSideIslandMappingTest {
    @Test
    fun `existing users keep the horizontal lyrics`() {
        assertEquals(FloatingLyricsSideIsland(), emptyPreferences().toFloatingLyricsPreferences().sideIsland)
        assertEquals(false, FloatingLyricsSideIsland().enabled)
    }

    @Test
    fun `every field is stored and read back`() {
        val island = FloatingLyricsSideIsland(
            enabled = true,
            onRightEdge = false,
            positionY = 0.65f,
            collapsed = true
        )
        val stored = mutablePreferencesOf().apply { putFloatingLyricsSideIsland(island) }

        assertEquals(island, stored.toFloatingLyricsPreferences().sideIsland)
    }

    @Test
    fun `a damaged position falls back to a usable one`() {
        assertEquals(
            FloatingLyricsSideIsland().positionY,
            FloatingLyricsSideIsland(positionY = Float.NaN).normalized().positionY
        )
        assertEquals(1f, FloatingLyricsSideIsland(positionY = 7f).normalized().positionY)
    }
}
