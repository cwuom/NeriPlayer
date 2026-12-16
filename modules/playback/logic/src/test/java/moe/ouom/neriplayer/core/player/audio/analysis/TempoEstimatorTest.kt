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
    fun singleHitIsNotABeat() {
        val onset = FloatArray(2_000).also { it[700] = 1f }
        val tempo = TempoEstimator.estimate(onset, rate)
        assertEquals(0f, tempo.bpm, 0f)
        assertTrue(tempo.onsetsPerSecond > 0f)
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
