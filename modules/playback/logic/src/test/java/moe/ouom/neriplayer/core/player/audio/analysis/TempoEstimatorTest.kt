package moe.ouom.neriplayer.core.player.audio.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TempoEstimatorTest {
    private val rate = 43f

    @Test
    fun tooShortOrSilentOnsetsHaveNoTempo() {
        val none = Tempo(0f, 0f, 0f)
        assertEquals(none, TempoEstimator.estimate(FloatArray(0), rate))
        assertEquals(none, TempoEstimator.estimate(FloatArray(100) { 1f }, rate))
        assertEquals(none, TempoEstimator.estimate(FloatArray(2_000), rate))
    }

    @Test
    fun flatOrInvalidEnvelopesHaveNoTempo() {
        val flat = FloatArray(2_000) { 0.25f }
        for (input in listOf(flat, flat.copyOf().also { it[10] = Float.NaN })) {
            assertEquals(Tempo(0f, 0f, 0f), TempoEstimator.estimate(input, rate))
        }
    }

    @Test
    fun invalidSamplingRatesCannotTurnPulsesIntoABeat() {
        val pulses = FloatArray(2_000) { if (it % 20 == 0) 1f else 0f }
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f)) {
            assertEquals(Tempo(0f, 0f, 0f), TempoEstimator.estimate(pulses, invalid))
        }
    }

    @Test
    fun singleHitIsNotABeat() {
        val onset = FloatArray(2_000).also { it[700] = 1f }
        val tempo = TempoEstimator.estimate(onset, rate)
        assertEquals(0f, tempo.bpm, 0f)
        assertTrue(tempo.onsetsPerSecond > 0f)
    }

    /** 起音包络每秒只有几个点时，最短的拍长只剩一个点，它的一半已经到了数组开头。 */
    @Test
    fun coarseEnvelopesStayInBounds() {
        listOf(0.5f, 2f, 3.9f, 8f).forEach { slow ->
            val onset = FloatArray(800) { if (it % 3 == 0) 1f else 0.1f }
            assertTrue("$slow", TempoEstimator.estimate(onset, slow).bpm.isFinite())
        }
    }

    @Test
    fun evenPulsesGiveTheirOwnTempo() {
        val beat = rate * 60f / 96f
        val onset = FloatArray(4_000)
        var at = 0f
        while (at < onset.size) { onset[at.toInt()] = 1f; at += beat / 2 }
        assertEquals(96f, TempoEstimator.estimate(onset, rate).bpm, 3f)
    }
}
