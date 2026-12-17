package moe.ouom.neriplayer.core.player.karaoke

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class KaraokeHoldTimeoutTest {
    private val previous = KaraokeModelSpec("m", File("m.pte"), KaraokeStftLayout(), File("runtime"))
    private val next = previous.copy(id = "p", file = File("p.pte"))

    @Test
    fun `a window of the previous model does not shorten the wait for the new one`() {
        assertEquals(HOLD_MAX_MS, karaokeHoldAfter(measured = previous, current = next, computeSeconds = 0.1, currentMs = HOLD_MAX_MS))
    }

    @Test
    fun `the wait follows the measured speed of the model in use`() {
        assertEquals(600L, karaokeHoldAfter(measured = next, current = next, computeSeconds = 0.1, currentMs = HOLD_MAX_MS))
        assertEquals(1_350L, karaokeHoldAfter(measured = next, current = next, computeSeconds = 1.0, currentMs = 600L))
        assertEquals(HOLD_MAX_MS, karaokeHoldAfter(measured = next, current = next, computeSeconds = 9.0, currentMs = 600L))
    }
}
