package moe.ouom.neriplayer.core.player.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStatePersistClockTest {
    private val clock = PlaybackStatePersistClock()

    @Test
    fun `periodic persist waits for the interval since the last persist`() {
        assertTrue(clock.tryStartPeriodicPersist(nowMs = 15_000L, intervalMs = 15_000L))
        assertEquals(15_000L, clock.lastPersistAtMs)

        assertFalse(clock.tryStartPeriodicPersist(nowMs = 29_999L, intervalMs = 15_000L))
        assertEquals("a refused attempt keeps the previous time", 15_000L, clock.lastPersistAtMs)

        assertTrue(clock.tryStartPeriodicPersist(nowMs = 30_000L, intervalMs = 15_000L))
    }

    @Test
    fun `explicit persist and reset move the clock`() {
        clock.markPersisted(10_000L)
        assertFalse(clock.tryStartPeriodicPersist(nowMs = 20_000L, intervalMs = 15_000L))

        clock.reset()
        assertEquals(0L, clock.lastPersistAtMs)
        assertTrue(clock.tryStartPeriodicPersist(nowMs = 20_000L, intervalMs = 15_000L))
    }
}
