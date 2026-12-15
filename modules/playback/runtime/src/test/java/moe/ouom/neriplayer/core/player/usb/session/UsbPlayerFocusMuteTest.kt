package moe.ouom.neriplayer.core.player.usb.session

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbPlayerFocusMuteTest {
    private val applied = mutableListOf<Pair<Long, Boolean>>()
    private val focusMute = UsbPlayerFocusMute { handle, muted ->
        synchronized(applied) { applied += handle to muted }
        true
    }

    @Test
    fun `focus lost before the handle is published is applied once the handle is ready`() {
        assertNull(focusMute.set(true) { null })
        assertTrue(applied.isEmpty())

        focusMute.reapply(7L)

        assertEquals(listOf(7L to true), applied)
    }

    @Test
    fun `focus regained on a live handle reaches native immediately`() {
        assertEquals(true, focusMute.set(false) { 7L })
        assertEquals(listOf(7L to false), applied)
        assertNull(focusMute.set(true) { 0L })
    }

    @Test
    fun `reset forgets suppression without touching native`() {
        focusMute.set(true) { null }

        focusMute.reset()
        focusMute.reapply(0L)

        assertFalse(focusMute.suppressed)
        assertTrue(applied.isEmpty())
    }

    @Test
    fun `a focus change during a slow reapply lands after it so native ends on the latest value`() {
        val reapplyEntered = CountDownLatch(1)
        val releaseReapply = CountDownLatch(1)
        val slow = UsbPlayerFocusMute { handle, muted ->
            if (applied.isEmpty()) {
                reapplyEntered.countDown()
                releaseReapply.await(5, TimeUnit.SECONDS)
            }
            synchronized(applied) { applied += handle to muted }
            true
        }
        slow.set(true) { null }
        val reapply = thread { slow.reapply(7L) }
        assertTrue(reapplyEntered.await(5, TimeUnit.SECONDS))
        val regain = thread { slow.set(false) { 7L } }
        regain.join(100L)
        assertTrue("the focus change waits for the in-flight reapply", regain.isAlive)

        releaseReapply.countDown()
        reapply.join(5_000L)
        regain.join(5_000L)

        assertEquals(listOf(7L to true, 7L to false), applied)
    }
}
