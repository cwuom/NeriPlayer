package moe.ouom.neriplayer.ui.screen.calibration

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CalibrationMotionTest {
    @get:Rule
    val rule = createComposeRule()

    private val measurement = SampleMeasurement()
    private var state by mutableStateOf(HeadphoneCalibrationState())
    private var progress by mutableStateOf(CalibrationProgress())
    private lateinit var motion: CalibrationMotion

    private fun rowsAfter(phase: CalibrationPhase, next: CalibrationProgress): Float {
        state = HeadphoneCalibrationState(phase)
        progress = next
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        return motion.rows.value
    }

    /** 点“重新校准”以后，上一次量到的曲线曾经盖在圆环上 */
    @Test
    fun `curves of the last measurement are only on the screen while there is one`() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            motion = rememberCalibrationMotion(state, actOf(state.phase, progress), isDrawing(state.phase, progress), measurement.position, measurement.near, progress.curves.size)
        }
        val measured = CalibrationProgress(List(3, ::sampleCurve))
        assertEquals("the last result is still there when the page opens", 0f, rowsAfter(CalibrationPhase.READY, measured), 0f)
        assertEquals(0f, rowsAfter(CalibrationPhase.MEASURING, CalibrationProgress(round = CalibrationRound.TRY, hint = CalibrationHint.LOOP)), 0f)
        assertEquals(1f, rowsAfter(CalibrationPhase.MEASURING, measured), 0f)
        assertEquals("they come together in the result", 1f, rowsAfter(CalibrationPhase.DONE, measured), 0f)
        assertEquals(0f, rowsAfter(CalibrationPhase.READY, measured), 0f)
    }
}
