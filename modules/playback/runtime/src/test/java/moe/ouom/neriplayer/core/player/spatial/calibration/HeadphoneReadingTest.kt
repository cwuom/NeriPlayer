package moe.ouom.neriplayer.core.player.spatial.calibration

import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadphoneReadingTest {
    private fun levelOf(step: CalibrationStep): Double {
        val gains = if (step.spatial) listOf(0.5, 0.15, 0.4, 0.0, 0.25, 0.1) else listOf(0.5, 0.01)
        return step.channels.sumOf { gains[it] }
    }

    /** 每个频段一样响，[noise] 说哪里的杂音比平常大多少倍 */
    private fun heard(noise: (CalibrationStep, Double) -> Double): HeadphoneReading {
        val takes = CalibrationTakes()
        for (step in CalibrationStep.entries) {
            val sound = DoubleArray(HEADPHONE_BANDS) { levelOf(step) * levelOf(step) }
            takes.add(step, HeardStep(sound, DoubleArray(HEADPHONE_BANDS) { QUIET * noise(step, CalibrationBands.middle(it)) }))
        }
        return HeadphoneReading(takes)
    }

    @Test
    fun `a clear recording has no problem`() {
        val reading = heard { _, _ -> 1.0 }
        assertNull(reading.problem)
        assertEquals(HEADPHONE_BANDS * HEADPHONE_PARTS, reading.ears().size)
    }

    @Test
    fun `missing treble or missing middle is too quiet`() {
        assertEquals(CalibrationProblem.TOO_QUIET, heard { _, hz -> if (hz > 9_000) LOUD else 1.0 }.problem)
        assertEquals(CalibrationProblem.TOO_QUIET, heard { _, hz -> if (hz < 2_000) LOUD else 1.0 }.problem)
    }

    @Test
    fun `a few disturbed steps are fine, more are not`() {
        fun disturbed(vararg steps: CalibrationStep) = heard { step, hz -> if (step in steps && hz in 2_000.0..5_000.0) KNOCK else 1.0 }
        assertNull(disturbed(CalibrationStep.NEAR_NEAR, CalibrationStep.NEAR_FAR).problem)
        assertEquals(CalibrationProblem.TOO_NOISY, disturbed(CalibrationStep.NEAR_NEAR, CalibrationStep.NEAR_FAR, CalibrationStep.CENTRE_NEAR).problem)
    }

    /** 缺的那几个频段拿两边的补上，不会留空 */
    @Test
    fun `narrow gaps are bridged`() {
        val whole = heard { _, _ -> 1.0 }.ears()
        val reading = heard { step, hz -> if (step == CalibrationStep.CENTRE && hz in 3_000.0..3_300.0) LOUD else 1.0 }
        assertNull(reading.problem)
        reading.ears().zip(whole).forEachIndexed { at, (bridged, want) -> assertEquals("value $at", want, bridged, 0.01f) }
    }

    private companion object {
        const val QUIET = 1e-7
        const val LOUD = 1e8

        /** 比声音只低十几分贝 */
        const val KNOCK = 1e5
    }
}
