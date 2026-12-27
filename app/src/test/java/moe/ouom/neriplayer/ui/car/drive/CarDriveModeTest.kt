package moe.ouom.neriplayer.ui.car.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarDriveModeTest {
    private val saved = mutableListOf<Boolean>()

    private fun mode(chosen: Boolean = false) = CarDriveMode(chosen) { saved += it }

    @Test
    fun `the choice is kept for the next start`() {
        val mode = mode()
        mode.enter()
        assertTrue(mode.active)
        mode.enter()
        mode.leave()
        assertFalse(mode.active)
        assertEquals(listOf(true, false), saved)
        assertTrue(mode(chosen = true).active)
    }

    @Test
    fun `a moving car turns it on and keeps it on`() {
        val mode = mode()
        mode.onDriving(driving = true, watched = true)
        assertTrue(mode.active && mode.locked)
        mode.leave()
        assertTrue("cannot leave while moving", mode.active)
        assertEquals("the car decided, not the user", emptyList<Boolean>(), saved)
    }

    @Test
    fun `a red light does not swap the screen`() {
        val mode = mode()
        mode.onDriving(driving = true, watched = true)
        mode.onDriving(driving = false, watched = true)
        assertTrue(mode.active)
        assertFalse(mode.locked)
        mode.leave()
        assertFalse(mode.active)
    }

    @Test
    fun `parking with the app in the background brings the full screen back`() {
        val mode = mode()
        mode.onDriving(driving = true, watched = true)
        mode.onDriving(driving = false, watched = false)
        assertFalse(mode.active)
        val chosen = mode(chosen = true)
        chosen.onDriving(driving = true, watched = true)
        chosen.onDriving(driving = false, watched = false)
        assertTrue("the user had turned it on", chosen.active)
    }
}
