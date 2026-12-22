package moe.ouom.neriplayer.core.player.dlna.session.trackend

import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DlnaTrackEndClockTest {
    private val clock = DlnaTrackEndClock()

    @Test
    fun `whole second reports are aligned to the moment the second changed`() {
        observe(178_000L, now = 1_000L)
        observe(178_000L, now = 1_200L)
        observe(179_000L, now = 1_400L)
        // 秒数在 1200 与 1400 之间跳变，按 1300 起算
        assertEquals(1_000L, remaining(now = 1_300L))
        observe(179_000L, now = 1_600L)
        assertEquals(200L, remaining(now = 2_100L))
        assertEquals(-100L, remaining(now = 2_400L))
    }

    @Test
    fun `a new track or seek starts over instead of interpolating`() {
        observe(10_000L, now = 1_000L)
        observe(11_000L, now = 2_000L, trackGen = 2L)
        assertNull(remaining(now = 2_000L))
        assertEquals(169_000L, remaining(now = 2_000L, trackGen = 2L))
        observe(12_000L, now = 3_000L, trackGen = 2L, seekSequence = 1L)
        assertNull(remaining(now = 3_000L, trackGen = 2L))
        assertEquals(168_000L, remaining(now = 3_000L, trackGen = 2L, seekSequence = 1L))
    }

    @Test
    fun `jumps in either direction are taken at face value`() {
        observe(10_000L, now = 1_000L)
        observe(90_000L, now = 2_000L)
        assertEquals(90_000L, remaining(now = 2_000L))
        observe(5_000L, now = 3_000L)
        assertEquals(175_000L, remaining(now = 3_000L))
    }

    @Test
    fun `nothing is predicted without a moving reported position`() {
        assertNull(remaining(now = 0L))
        observe(0L, now = 1_000L)
        assertNull(remaining(now = 1_000L))
        observe(179_000L, now = 2_000L)
        assertNull(remaining(now = 5_000L))

        observe(179_000L, now = 5_000L, transport = DlnaTransportState.PAUSED_PLAYBACK)
        observe(170_000L, now = 5_100L, reported = false)
        assertNull(remaining(now = 5_100L))
        clock.observe(1L, 0L, DlnaTransportState.PLAYING, null, 5_200L)
        assertNull(remaining(now = 5_200L))
    }

    @Test
    fun `a duration that drops out keeps its last reported value`() {
        observe(178_000L, now = 1_000L, durationMs = 185_000L)
        observe(179_000L, now = 2_000L, durationMs = 0L)
        assertEquals(6_000L, clock.remainingMs(1L, 0L, 180_000L, 1_500L))

        // 换歌后不沿用上一首的时长
        observe(1_000L, now = 3_000L, trackGen = 2L, durationMs = 0L)
        assertEquals(179_000L, remaining(now = 3_000L, trackGen = 2L))
        assertNull(clock.remainingMs(2L, 0L, 0L, 3_000L))
    }

    private fun observe(
        positionMs: Long,
        now: Long,
        trackGen: Long = 1L,
        seekSequence: Long = 0L,
        transport: DlnaTransportState = DlnaTransportState.PLAYING,
        reported: Boolean = true,
        durationMs: Long = 180_000L
    ) = clock.observe(
        trackGen, seekSequence, transport,
        UpnpControlClient.PositionInfo(positionMs, durationMs, positionReported = reported), now
    )

    private fun remaining(now: Long, trackGen: Long = 1L, seekSequence: Long = 0L) =
        clock.remainingMs(trackGen, seekSequence, 180_000L, now)
}
