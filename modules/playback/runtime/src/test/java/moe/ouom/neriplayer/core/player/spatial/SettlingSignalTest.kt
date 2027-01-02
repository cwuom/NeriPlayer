package moe.ouom.neriplayer.core.player.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettlingSignalTest {
    private var now = 5_000L

    @Test
    fun `it can be used at once when it was on before the app started`() {
        assertTrue(SettlingSignal(true) { now }.ready)
        assertFalse(SettlingSignal(false) { now }.ready)
    }

    @Test
    fun `after it was turned on the system gets a moment to open its output`() {
        val signal = SettlingSignal(false) { now }
        signal.update(true)
        assertTrue(signal.state.value)
        assertFalse(signal.ready)
        now += 600
        // 系统会接连通知两次，不能每次都重新等
        signal.update(true)
        now += 400
        assertTrue(signal.ready)
    }

    @Test
    fun `every time it goes away counts once`() {
        val signal = SettlingSignal(true) { now }
        signal.update(false)
        signal.update(false)
        assertFalse(signal.ready)
        signal.update(true)
        signal.update(false)
        assertEquals(2, signal.disconnections.value)
    }
}
