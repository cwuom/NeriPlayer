package moe.ouom.neriplayer.ui.bigscreen.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BigSeekStateTest {
    private val state = BigSeekState()

    @Test
    fun `presses add up in the preview until they are taken`() {
        repeat(3) { state.move(5_000L, position = 60_000L, duration = 200_000L) }

        assertEquals(75_000L, state.preview)
        assertEquals(3, state.revision)
        assertEquals(75_000L, state.take())
        assertNull(state.preview)
    }

    @Test
    fun `the preview stays inside the song`() {
        state.move(-15_000L, position = 4_000L, duration = 200_000L)
        assertEquals(0L, state.preview)
        state.moveTo(500_000L, duration = 200_000L)
        assertEquals(200_000L, state.preview)
    }

    @Test
    fun `an unknown length cannot be dragged`() {
        state.move(5_000L, position = 0L, duration = 0L)
        state.moveTo(5_000L, duration = -1L)
        assertNull(state.preview)
        assertEquals(0, state.revision)
    }

    @Test
    fun `holding the key speeds up`() {
        assertEquals(listOf(5_000L, 5_000L, 15_000L, 15_000L, 30_000L), listOf(0, 5, 6, 19, 20).map(::bigSeekStep))
    }
}
