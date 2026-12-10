package moe.ouom.neriplayer.core.player.service.car

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaButtonMultiClickDetectorTest {
    private val scheduler = ManualScheduler()
    private val resolved = mutableListOf<Int>()
    private val detector = MediaButtonMultiClickDetector(scheduler) { resolved += it }

    @Test
    fun `single double and triple clicks resolve to their own counts`() {
        click()
        scheduler.fire()
        click(); click()
        scheduler.fire()
        click(); click(); click()
        assertEquals(listOf(1, 2, 3), resolved)
        assertEquals(0, scheduler.pendingCount())
    }

    @Test
    fun `third click resolves immediately without waiting for the window`() {
        click(); click(); click()
        assertEquals(listOf(3), resolved)
    }

    @Test
    fun `each click restarts the click window`() {
        click()
        click()
        assertEquals(1, scheduler.pendingCount())
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun `play pause key from bluetooth uses the same multi click rules`() {
        assertTrue(detector.onKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN, 0))
        assertTrue(detector.onKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN, 0))
        scheduler.fire()
        assertEquals(listOf(2), resolved)
    }

    @Test
    fun `key up and long press repeats do not count as clicks`() {
        click()
        assertTrue(detector.onKey(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_UP, 0))
        assertTrue(detector.onKey(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN, 1))
        assertTrue(detector.onKey(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN, 2))
        scheduler.fire()
        assertEquals(listOf(1), resolved)
    }

    @Test
    fun `dedicated transport keys flush a pending click and fall back to the system`() {
        click()
        assertFalse(detector.onKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0))
        assertEquals(listOf(1), resolved)
        assertEquals(0, scheduler.pendingCount())
        assertFalse(detector.onKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN, 0))
        assertEquals(listOf(1), resolved)
    }

    @Test
    fun `cancel drops pending clicks`() {
        click(); click()
        detector.cancel()
        scheduler.fireAll()
        assertTrue(resolved.isEmpty())
    }

    private fun click() {
        assertTrue(detector.onKey(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN, 0))
    }

    private class ManualScheduler : MediaButtonClickScheduler {
        private val pending = mutableListOf<() -> Unit>()

        override fun schedule(action: () -> Unit): () -> Unit {
            pending += action
            return { pending.remove(action) }
        }

        fun pendingCount() = pending.size

        fun fire() = pending.removeAt(0).invoke()

        fun fireAll() {
            while (pending.isNotEmpty()) fire()
        }
    }
}
