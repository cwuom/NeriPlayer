package moe.ouom.neriplayer.core.player.audio.analysis.mood

import moe.ouom.neriplayer.core.player.audio.analysis.IntensityAnalyzer
import moe.ouom.neriplayer.core.player.audio.analysis.MoodCueReader
import moe.ouom.neriplayer.core.player.audio.analysis.SongSection
import moe.ouom.neriplayer.core.player.audio.analysis.SyntheticSong
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodNetworkTest {
    /** 四段真实音乐的输入，和训练脚本算出的答案：最低落、最明快、最沉静、最亢奋 */
    @Test
    fun theNetworkGivesTheAnswersItWasTrainedToGive() {
        for (case in Trained) {
            val heard = MoodNetwork.listen(case.inputs)
            assertEquals(case.valence, heard[0], 1e-3f)
            assertEquals(case.arousal, heard[1], 1e-3f)
        }
    }

    @Test
    fun everyWeightIsUsed() {
        assertEquals(MoodNetwork.INPUTS * MoodNetwork.HIDDEN, MoodWeights.HIDDEN.size)
        assertEquals(MoodNetwork.HIDDEN, MoodWeights.HIDDEN_BIAS.size)
        assertEquals(2 * MoodNetwork.HIDDEN, MoodWeights.OUTPUT.size)
        assertEquals(2, MoodWeights.OUTPUT_BIAS.size)
        assertEquals(MoodNetwork.INPUTS, inputsOf(song()).size)
    }

    @Test
    fun neitherVolumeNorTheNameOfTheKeyMatters() {
        val original = song()
        val expected = inputsOf(original)
        val louder = original.with(loudness = original.loudness.plus(9f), bands = original.bands.plus(9f))
        assertArrayEquals(expected, inputsOf(louder), 2e-3f)
        val higher = original.with(fineChroma = FloatArray(original.fineChroma.size) { index ->
            val cell = index / TrackFeatures.FINE_CHROMA * TrackFeatures.FINE_CHROMA
            original.fineChroma[cell + (index - cell - 9).mod(TrackFeatures.FINE_CHROMA)]
        })
        assertArrayEquals(expected, inputsOf(higher), 1e-4f)
    }

    @Test
    fun aSongIsHeardInPartsOfAboutThirtySeconds() {
        val features = song()
        val parts = MoodListener.parts(features)
        assertTrue("$parts", parts.size >= 2)
        parts.forEach { assertEquals(30f, (it.last - it.first + 1) * features.cellSeconds, 10f) }
        parts.zipWithNext().forEach { (first, second) -> assertEquals(first.last + 1, second.first) }
        val audible = IntensityAnalyzer.audibleRange(features)
        assertEquals(audible, parts.first().first..parts.last().last)
    }

    @Test
    fun aPartKeepsItsOwnStretchOfEveryMeasurement() {
        val features = song()
        val part = features.part(10..29)
        assertEquals(20, part.cellCount)
        assertEquals(features.loudness[10], part.loudness[0], 0f)
        assertEquals(features.centroid[29], part.centroid[19], 0f)
        assertEquals(features.bands[29 * TrackFeatures.BAND_COUNT + 3], part.bands[19 * TrackFeatures.BAND_COUNT + 3], 0f)
        assertEquals(features.fineChroma[10 * TrackFeatures.FINE_CHROMA + 7], part.fineChroma[7], 0f)
        val onsets = (features.cellSeconds * features.onsetRate).toInt()
        assertEquals(20 * onsets, part.moodOnset.size)
        assertEquals(features.moodOnset[10 * onsets], part.moodOnset[0], 0f)
    }

    @Test
    fun aSilentStretchDoesNotChangeTheMood() {
        val features = song()
        val silent = features.with(loudness = features.loudness.copyOf().also { it.fill(TrackFeatures.SILENCE_DB, 0, 90) })
        val quiet = MoodListener.parts(features).first()
        assertNotNull(MoodListener.listen(features.part(quiet)))
        assertNull(MoodListener.listen(silent.part(0..80)))
        assertNotNull(MoodListener.read(silent))
    }

    @Test
    fun theRulesDecideAloneWhenMeasurementsAreMissing() {
        val features = song()
        val broken = features.with(moodOnset = features.moodOnset.copyOf().also { onsets ->
            MoodListener.parts(features).forEach { onsets[(it.first * features.cellSeconds * features.onsetRate).toInt() + 1] = Float.NaN }
        })
        MoodListener.parts(broken).forEach { assertNull(MoodListener.listen(broken.part(it))) }
        val alone = requireNotNull(MoodCueReader.read(broken))
        assertTrue("$alone", alone.valence.isFinite() && alone.arousal.isFinite())
        assertEquals(alone, MoodListener.read(broken))
    }

    @Test
    fun theRulesAndTheNetworkEachDecideHalf() {
        val features = song()
        val rules = requireNotNull(MoodCueReader.read(features))
        val heard = MoodListener.parts(features).map { requireNotNull(MoodListener.listen(features.part(it))) }
        val both = requireNotNull(MoodListener.read(features))
        assertEquals((rules.valence + heard.map { it[0] }.average().toFloat()) / 2f, both.valence, 1e-4f)
        assertEquals((rules.arousal + heard.map { it[1] }.average().toFloat()) / 2f, both.arousal, 1e-4f)
        assertEquals(rules.bpm, both.bpm)
    }

    private fun song(): TrackFeatures {
        val roots = listOf(0, 5, 7, 0)
        val quiet = SongSection(8, roots, listOf(0, 4, 7, 4), 0.2f, drums = false)
        val loud = SongSection(8, roots, listOf(7, 9, 7, 4), 0.5f, drums = true)
        return SyntheticSong(104f, listOf(quiet, loud, quiet, loud)).features()
    }

    private fun inputsOf(features: TrackFeatures): FloatArray {
        val measured = requireNotNull(MoodCueReader.measure(features))
        return MoodNetwork.inputs(features, measured, requireNotNull(MoodCueReader.judge(measured)))
    }

    private fun FloatArray.plus(decibels: Float) = FloatArray(size) { this[it] + decibels }

    private fun TrackFeatures.with(
        loudness: FloatArray = this.loudness,
        bands: FloatArray = this.bands,
        fineChroma: FloatArray = this.fineChroma,
        moodOnset: FloatArray = this.moodOnset
    ) = TrackFeatures(cellSeconds, loudness, bands, fineChroma, centroid, centerRatio, harmonicity, onset, onsetRate, moodOnset)

    private class Case(val valence: Float, val arousal: Float, val inputs: FloatArray)

    private companion object {
        val Trained = listOf(
            Case(
                valence = -0.0099f,
                arousal = 0.5908f,
                inputs = floatArrayOf(
                2.21009f, 1.33413f, 1.60459f, 1.24243f, 1.50864f, 1.61929f, 1.64713f, 1.67128f, 1.68275f, 1.86148f,
                1.97694f, 2.07194f, 0.501218f, 0.501888f, 0.269557f, 0.00203421f, 6.32538f, 0.197645f, 1425.58f,
                498.853f, 0.923514f, 5.07018f, 0.00382578f, 0.0579738f, 0.0236414f, 0.0462956f, 0.0616768f,
                0.0656124f, 0.0721999f, 0.0621171f, 0.0581192f, 0.0493808f, 0.0467031f, 0.0349477f, 0.0207922f,
                0.00628923f, 0.00832371f, 0.0175223f, -0.00920053f, -0.0469543f, -0.0794025f, -0.109263f,
                -0.139749f, -0.189052f
                )
            ),
            Case(
                valence = 1.0151f,
                arousal = 0.7677f,
                inputs = floatArrayOf(
                1.19621f, 1.05735f, 0.497839f, 0.636054f, 0.34331f, 1.14057f, 0.445916f, 0.527713f, 0.979668f,
                0.609066f, 0.948011f, 0.601936f, 0.894332f, 0.80379f, 73.9276f, 0.52529f, 4.77768f, 0.873189f,
                2746.62f, 959.099f, 0.909f, 2.05292f, 0.0420852f, 0.196733f, -0.0305417f, -0.00125805f, 0.02632f,
                0.0171652f, 0.0231382f, 0.0460425f, 0.0383428f, 0.0187962f, 0.0553721f, 0.0472607f, 0.00902067f,
                0.0145509f, -0.00453785f, -0.00478206f, -0.0173176f, -0.0355942f, -0.0443716f, -0.027176f,
                -0.0445243f, -0.0859059f
                )
            ),
            Case(
                valence = 0.3298f,
                arousal = 0.0262f,
                inputs = floatArrayOf(
                1.31464f, 0.393854f, 0.459319f, 0.183041f, 0.556958f, 0.39409f, 0.194445f, 0.628217f, 0.487012f,
                0.379701f, 0.495963f, 0.427432f, 0.113592f, 0.0477354f, 5.35211f, 0.0896036f, 1.53275f, 0.0438969f,
                591.273f, 961.367f, 0.972621f, 13.3645f, -0.00210264f, 0.0628032f, -0.165918f, -0.103105f,
                0.0425613f, 0.188865f, 0.13781f, 0.160606f, 0.234047f, 0.144928f, 0.127097f, -0.0275816f,
                -0.00926663f, -0.0115462f, 0.0297268f, 0.00864796f, -0.0581334f, -0.0732924f, -0.0948502f,
                -0.146273f, -0.171189f, -0.213134f
                )
            ),
            Case(
                valence = 0.4284f,
                arousal = 0.9755f,
                inputs = floatArrayOf(
                2.04123f, 1.18695f, 1.17257f, 1.09052f, 1.27628f, 1.46276f, 1.29337f, 1.28242f, 1.47407f, 1.50847f,
                1.74063f, 1.85311f, 0.621506f, 0.78318f, 35.5218f, 0.311443f, 4.81133f, 0.370626f, 2955.21f,
                279.745f, 0.892901f, 1.54895f, 0.00370366f, 0.0954739f, -0.0845634f, -0.00302823f, 0.0441957f,
                0.053394f, 0.0301835f, 0.0333388f, 0.0331529f, -0.0436157f, -0.0527181f, -0.0402929f, 0.0170248f,
                -0.00736089f, 0.00866068f, 0.000392333f, 0.0388168f, 0.0305652f, 0.0568301f, 0.0267432f,
                -0.0350818f, -0.106637f
                )
            )
        )
    }
}
