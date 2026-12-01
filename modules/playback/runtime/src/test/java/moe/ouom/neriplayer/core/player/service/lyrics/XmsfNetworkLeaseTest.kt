package moe.ouom.neriplayer.core.player.service.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XmsfNetworkLeaseTest {
    private class RecordingAlarm : XmsfLeaseAlarm {
        val armedAt = mutableListOf<Long>()
        var cancels = 0

        override fun arm(atElapsedMs: Long) {
            armedAt += atElapsedMs
        }

        override fun cancel() {
            cancels++
        }
    }

    private val alarm = RecordingAlarm()
    private val lease = XmsfNetworkLease(durationMs = 60_000L, alarm = alarm)

    @Test
    fun `first renewal arms the alarm one lease after expiry`() {
        lease.renew(nowElapsedMs = 1_000L)

        assertEquals(listOf(121_000L), alarm.armedAt)
        assertTrue(lease.isLive(60_999L))
        assertFalse(lease.isLive(61_000L))
    }

    @Test
    fun `frequent renewals only re-arm once the expiry passes the armed alarm`() {
        lease.renew(0L)
        (1..60).forEach { second -> lease.renew(second * 1_000L) }
        assertEquals("lyric ticks must not set an alarm each time", listOf(120_000L), alarm.armedAt)

        lease.renew(60_001L)
        assertEquals(listOf(120_000L, 180_001L), alarm.armedAt)
    }

    @Test
    fun `the alarm is always at or after the current expiry`() {
        var now = 0L
        repeat(500) {
            now += 7_919L
            lease.renew(now)
            assertTrue(alarm.armedAt.last() >= now + 60_000L)
        }
    }

    @Test
    fun `a live lease pushes the alarm instead of restoring`() {
        lease.renew(0L)

        assertTrue(lease.rearmIfLive(30_000L))
        assertEquals(listOf(120_000L, 120_000L), alarm.armedAt)
        assertFalse(lease.rearmIfLive(60_000L))
    }

    @Test
    fun `release cancels the armed alarm once`() {
        lease.renew(0L)
        lease.release()
        lease.release()

        assertEquals(1, alarm.cancels)
        assertFalse(lease.isLive(1L))
    }

    @Test
    fun `releasing an unarmed lease does not touch the alarm`() {
        lease.release()

        assertEquals(0, alarm.cancels)
        assertTrue(alarm.armedAt.isEmpty())
    }
}
