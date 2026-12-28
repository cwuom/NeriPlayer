package moe.ouom.neriplayer.core.player.policy.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderStarvationDetectorTest {
    private val detector = DecoderStarvationDetector()

    private fun gap(atMs: Long, positionMs: Long, bufferedMs: Long = 60_000L) =
        detector.onGap(atMs, positionMs, bufferedMs)

    private fun starved(atMs: Long, positionMs: Long, speed: Float = 1f) =
        detector.isStarved(atMs, positionMs, speed)

    @Test
    fun `sound that keeps breaking and falls behind is starvation`() {
        listOf(0L, 500L, 1_000L).forEach { assertTrue(gap(it, it / 2)) }

        assertTrue(starved(1_000L, 500L))
    }

    @Test
    fun `two gaps are not enough`() {
        gap(0L, 0L)
        gap(1_000L, 0L)

        assertFalse(starved(1_500L, 0L))
    }

    @Test
    fun `reports of the same gap count once`() {
        listOf(0L, 40L, 90L, 160L, 299L, 700L, 740L, 990L).forEach { gap(it, 0L) }

        assertFalse(starved(1_200L, 0L))
    }

    @Test
    fun `gaps that never stop are still counted`() {
        repeat(11) { gap(it * 100L, 0L) }

        assertTrue(starved(1_000L, 0L))
    }

    @Test
    fun `a burst within a second is not starvation`() {
        listOf(0L, 300L, 600L).forEach { gap(it, 0L) }

        assertFalse(starved(999L, 0L))
        assertTrue(starved(1_000L, 0L))
    }

    @Test
    fun `small gaps that do not slow playback down are left alone`() {
        repeat(20) {
            gap(it * 400L, it * 380L)
            assertFalse(starved(it * 400L, it * 380L))
        }
    }

    @Test
    fun `progress is compared with the playback speed`() {
        listOf(0L, 500L, 1_000L).forEach { gap(it, it) }

        assertFalse(starved(1_000L, 1_000L, speed = 1f))
        assertTrue(starved(1_000L, 1_000L, speed = 1.5f))
        assertFalse(starved(1_000L, 500L, speed = 0.5f))
    }

    @Test
    fun `gaps far apart never add up`() {
        repeat(20) {
            gap(it * 2_600L, 0L)
            assertFalse(starved(it * 2_600L, 0L))
        }
    }

    @Test
    fun `a slow network is not blamed on the decoder and starts the count again`() {
        gap(0L, 0L)
        gap(600L, 0L)
        assertFalse(gap(900L, 0L, bufferedMs = 4_999L))
        gap(1_500L, 0L)

        assertFalse(starved(1_500L, 0L))
    }

    @Test
    fun `gaps before playback has settled are ignored`() {
        gap(0L, 0L)
        gap(900L, 0L)
        detector.settle(1_000L)

        listOf(1_100L, 2_000L, 3_999L).forEach { assertFalse(gap(it, 0L)) }
        assertFalse(starved(3_999L, 0L))
        assertTrue(gap(4_000L, 0L))
        assertFalse(starved(4_000L, 0L))
    }

    @Test
    fun `starting over forgets earlier gaps`() {
        gap(0L, 0L)
        gap(900L, 0L)
        detector.reset()
        gap(1_800L, 0L)

        assertFalse(starved(1_800L, 0L))
    }

    @Test
    fun `five buffered seconds are enough to blame the decoder`() {
        assertTrue(gap(0L, 0L, bufferedMs = 5_000L))
        assertFalse(gap(500L, 0L, bufferedMs = 4_999L))
    }
}
