package moe.ouom.neriplayer.ui.screen.playlist.completion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SongCompletionLayoutTest {
    @Test
    fun `an old cover steps aside when there is no new one`() {
        val layers = CoverLayers().apply { show("old") }
        assertFalse(layers.isLeaving(layers.shown.single()))
        layers.show("new")
        assertFalse("the new one covers it", layers.isLeaving(layers.shown.first()))
        layers.show(null)
        assertEquals(listOf(true, false), layers.shown.map(layers::isLeaving))
    }

    @Test
    fun `an opened row is pushed up only as far as its title`() {
        assertEquals(0, rowOverflow(top = 100, height = 200, viewportEnd = 400))
        assertEquals(50, rowOverflow(top = 250, height = 200, viewportEnd = 400))
        assertEquals("taller than the list", 100, rowOverflow(top = 100, height = 900, viewportEnd = 400))
        assertEquals("already above the edge", 0, rowOverflow(top = -20, height = 900, viewportEnd = 400))
    }
}
