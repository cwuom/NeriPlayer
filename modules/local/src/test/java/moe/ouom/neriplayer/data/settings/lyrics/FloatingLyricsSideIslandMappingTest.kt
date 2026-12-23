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
        val stored = mutablePreferencesOf().apply {
            selectFloatingLyricsSideIsland(enabled = true)
            placeFloatingLyricsSideIsland(island)
        }

        assertEquals(island, stored.toFloatingLyricsPreferences().sideIsland)
    }

    @Test
    fun `a late gesture does not bring back a mode the user has left`() {
        val stored = mutablePreferencesOf().apply {
            selectFloatingLyricsSideIsland(enabled = true)
            selectFloatingLyricsSideIsland(enabled = false)
            placeFloatingLyricsSideIsland(FloatingLyricsSideIsland(enabled = true, positionY = 0.4f))
        }

        assertEquals(false, stored.toFloatingLyricsSideIsland().enabled)
        assertEquals(0.4f, stored.toFloatingLyricsSideIsland().positionY)
    }

    @Test
    fun `saving other settings keeps where the island was put`() {
        val placed = FloatingLyricsSideIsland(enabled = true, onRightEdge = false, positionY = 0.7f, collapsed = true)
        val stored = mutablePreferencesOf().apply {
            selectFloatingLyricsSideIsland(enabled = true)
            placeFloatingLyricsSideIsland(placed)
            selectFloatingLyricsSideIsland(enabled = true)
        }
        assertEquals(placed, stored.toFloatingLyricsSideIsland())

        stored.selectFloatingLyricsSideIsland(enabled = false)
        stored.selectFloatingLyricsSideIsland(enabled = true)
        assertEquals(placed.copy(collapsed = false), stored.toFloatingLyricsSideIsland())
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
