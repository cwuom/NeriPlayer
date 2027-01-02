package moe.ouom.neriplayer.ui.screen.calibration

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationCurve
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationEffect
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProblem
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningFocus
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationState
import moe.ouom.neriplayer.ui.viewmodel.calibration.TuningEnd
import moe.ouom.neriplayer.ui.viewmodel.calibration.TuningState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h900dp")
class HeadphoneCalibrationContentTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(HeadphoneCalibrationState())
    private var headphones by mutableStateOf<HeadphoneStatus?>(sampleHeadphones())
    private val measurement = SampleMeasurement()
    private var anySaved by mutableStateOf(false)
    private val done = mutableListOf<String>()

    private fun show() = rule.setContent { Page() }

    @Composable
    private fun Page() = MaterialTheme {
        HeadphoneCalibrationContent(
            state, headphones, measurement.progress, measurement.position, measurement.near, MicrophonePlace(), anySaved,
            HeadphoneCalibrationActions(
                onBack = { done += "back" }, onStart = { done += "start" }, onCancel = { done += "cancel" },
                onSkip = { done += "skip" }, onAgain = { done += "again" }, onCompare = { done += "compare $it" }, onSaved = { done += "saved" },
                tuning = TuningActions({ done += "tune" }, { done += "hear $it" }, { done += "answer $it" }, { done += "stop" })
            )
        )
    }

    private fun text(id: Int, vararg with: Any): String = rule.activity.getString(id, *with)
    private fun see(id: Int, vararg with: Any) = rule.onNodeWithText(text(id, *with)).performScrollTo().assertIsDisplayed()
    private fun tap(id: Int) = rule.onNodeWithText(text(id)).performScrollTo().performClick()

    /** 开始之前必须看得到先摘耳机的提醒 */
    @Test
    fun `it warns before anything is played`() {
        show()
        see(CoreCommonR.string.calibration_take_off)
        see(CoreCommonR.string.calibration_loop)
        tap(CoreCommonR.string.calibration_start)
        tap(CoreCommonR.string.calibration_never)
        assertEquals(listOf("start", "skip"), done)
        headphones = sampleHeadphones().copy(skipped = true)
        rule.onNodeWithText(text(CoreCommonR.string.calibration_never)).assertDoesNotExist()
    }

    @Test
    fun `it needs headphones`() {
        headphones = null
        show()
        see(CoreCommonR.string.calibration_connect)
        rule.onNodeWithText(text(CoreCommonR.string.calibration_start)).assertIsNotEnabled()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_never)).assertDoesNotExist()
        headphones = sampleHeadphones(calibrated = true)
        rule.onNodeWithText(text(CoreCommonR.string.calibration_start)).assertIsEnabled()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_never)).assertDoesNotExist()
    }

    /** 没连耳机也能看以前校准过的；正在量的时候不打断 */
    @Test
    fun `earlier results can be opened without headphones`() {
        headphones = null
        show()
        val list = rule.onNodeWithContentDescription(text(CoreCommonR.string.calibration_saved))
        list.assertDoesNotExist()
        anySaved = true
        list.performClick()
        assertEquals(listOf("saved"), done)
        state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        list.assertDoesNotExist()
    }

    @Test
    fun `it counts down and can be stopped`() {
        state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        show()
        see(CoreCommonR.string.calibration_keep_still, 26)
        measurement.at(9f)
        see(CoreCommonR.string.calibration_keep_still, 15)
        tap(CoreCommonR.string.action_cancel)
        assertEquals(listOf("cancel"), done)
    }

    @Test
    fun `the result can be compared and repeated`() {
        state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect)
        show()
        see(CoreCommonR.string.calibration_done, "OPPO Enco X3")
        tap(CoreCommonR.string.calibration_before)
        state = state.copy(comparing = true)
        tap(CoreCommonR.string.calibration_after)
        tap(CoreCommonR.string.calibration_again)
        tap(CoreCommonR.string.action_done)
        assertEquals(listOf("compare true", "compare false", "again", "back"), done)
    }

    /** 两种都听过了才能选；不想听了随时跳过 */
    @Test
    fun `sounds can be compared by ear or skipped`() {
        state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect)
        anySaved = true
        show()
        tap(CoreCommonR.string.calibration_tune)
        state = state.copy(tuning = TuningState(number = 2, all = 17, playing = TuningSound.FIRST, heard = setOf(TuningSound.FIRST), focus = TuningFocus.BASS))
        see(CoreCommonR.string.calibration_tune_round, 2, 17)
        rule.onNodeWithContentDescription(text(CoreCommonR.string.calibration_saved)).assertDoesNotExist()
        val picks = listOf("A", "B").map { rule.onNodeWithText(text(CoreCommonR.string.calibration_tune_pick, it)) } + rule.onNodeWithText(text(CoreCommonR.string.calibration_tune_same))
        picks.forEach { it.assertIsNotEnabled() }
        rule.onNodeWithText("B").performScrollTo().performClick()
        tap(CoreCommonR.string.calibration_tune_original)
        state = state.copy(tuning = TuningState(number = 2, all = 17, playing = TuningSound.ORIGINAL, heard = TuningSound.entries.toSet(), focus = TuningFocus.BASS))
        picks.forEach { it.performScrollTo().performClick() }
        tap(CoreCommonR.string.calibration_tune_skip)
        assertEquals(listOf("tune", "hear SECOND", "hear ORIGINAL", "answer FIRST", "answer SECOND", "answer SAME", "stop"), done)
    }

    /** 只问“哪个更好”没人知道该听什么，每一组都要说清楚留意哪种声音 */
    @Test
    fun `every pair says what to listen for`() {
        show()
        for ((focus, words) in mapOf(
            TuningFocus.BASS to (CoreCommonR.string.calibration_tune_bass to CoreCommonR.string.calibration_tune_bass_text),
            TuningFocus.HARSH to (CoreCommonR.string.calibration_tune_harsh to CoreCommonR.string.calibration_tune_harsh_text),
            TuningFocus.HISS to (CoreCommonR.string.calibration_tune_hiss to CoreCommonR.string.calibration_tune_hiss_text),
            TuningFocus.LAST to (CoreCommonR.string.calibration_tune_last to CoreCommonR.string.calibration_tune_last_text)
        )) {
            state = HeadphoneCalibrationState(CalibrationPhase.DONE, tuning = TuningState(1, 17, TuningSound.FIRST, emptySet(), focus))
            see(words.first)
            see(words.second)
        }
    }

    /** 刚量完，最显眼的按钮是接着微调；不想做可以跳过 */
    @Test
    fun `tuning by ear is the next step after measuring`() {
        state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect, next = true)
        show()
        see(CoreCommonR.string.calibration_done, "OPPO Enco X3")
        see(CoreCommonR.string.calibration_tune_next_text)
        rule.onNodeWithText(text(CoreCommonR.string.action_done)).assertDoesNotExist()
        tap(CoreCommonR.string.calibration_tune_next)
        tap(CoreCommonR.string.calibration_tune_skip)
        tap(CoreCommonR.string.calibration_again)
        assertEquals(listOf("tune", "stop", "again"), done)
        state = state.copy(tuned = TuningEnd.UNSURE)
        see(CoreCommonR.string.calibration_tune_unsure)
        state = state.copy(next = false, tuned = null)
        see(CoreCommonR.string.action_done)
    }

    @Test
    fun `it says how comparing by ear ended`() {
        show()
        for ((end, words) in mapOf(
            null to CoreCommonR.string.calibration_done_text, TuningEnd.TUNED to CoreCommonR.string.calibration_tune_done,
            TuningEnd.SAME to CoreCommonR.string.calibration_tune_kept, TuningEnd.UNSURE to CoreCommonR.string.calibration_tune_unsure,
            TuningEnd.STOPPED to CoreCommonR.string.calibration_tune_stopped
        )) {
            state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect, tuned = end)
            see(words)
        }
    }

    /** 底下有迷你播放器时，以前“完成”要往上滑才点得到 */
    @Test
    @Config(qualifiers = "w411dp-h890dp")
    fun `the result and its buttons fit above the mini player`() {
        state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = CalibrationEffect(sampleEars(), List(CalibrationCurve.POINTS) { 0.5f }))
        val mini = 170.dp
        rule.setContent { CompositionLocalProvider(LocalMiniPlayerHeight provides mini) { Page() } }
        val last = rule.onNodeWithText(text(CoreCommonR.string.calibration_again)).assertIsDisplayed().getUnclippedBoundsInRoot()
        val page = rule.onRoot().getUnclippedBoundsInRoot()
        assertTrue("${last.top}..${last.bottom} is above ${page.bottom - mini} of ${page.bottom}", last.bottom <= page.bottom - mini)
    }

    @Test
    fun `it says how much better the sound got`() {
        val measured = CalibrationEffect(sampleEars(), List(CalibrationCurve.POINTS) { if (it % 2 == 0) 0.5f else -0.5f })
        state = HeadphoneCalibrationState(CalibrationPhase.DONE, effect = measured)
        show()
        val (before, after) = requireNotNull(measured.apart)
        assertEquals(0.5f, after, 0.001f)
        see(CoreCommonR.string.calibration_apart, before, after)
    }

    @Test
    fun `it says why measuring takes longer`() {
        show()
        state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        for ((round, title) in listOf(
            CalibrationRound.FIRST to CoreCommonR.string.calibration_measuring, CalibrationRound.LOUDER to CoreCommonR.string.calibration_louder,
            CalibrationRound.AGAIN to CoreCommonR.string.calibration_repeating, CalibrationRound.CHECK to CoreCommonR.string.calibration_checking
        )) {
            measurement.progress.value = CalibrationProgress(round = round)
            see(title)
        }
    }

    /** 找麦克风和试音时照着提示做就会自动继续，所以每一种都要看得到 */
    @Test
    fun `it says what to do while trying the sound`() {
        show()
        state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        for ((hint, words) in mapOf(
            CalibrationHint.LOOP to (CoreCommonR.string.calibration_find to CoreCommonR.string.calibration_loop),
            CalibrationHint.BACK to (CoreCommonR.string.calibration_back to CoreCommonR.string.calibration_back_text),
            CalibrationHint.HOLD to (CoreCommonR.string.calibration_hold to CoreCommonR.string.calibration_hold_text),
            CalibrationHint.CLOSER to (CoreCommonR.string.calibration_closer to CoreCommonR.string.calibration_closer_text),
            CalibrationHint.FOUND to (CoreCommonR.string.calibration_found to CoreCommonR.string.calibration_hold_text),
            CalibrationHint.TRYING to (CoreCommonR.string.calibration_trying to CoreCommonR.string.calibration_listening_text),
            CalibrationHint.NOT_HEARD to (CoreCommonR.string.calibration_not_heard to CoreCommonR.string.calibration_place),
            CalibrationHint.WRONG_SIDE to (CoreCommonR.string.calibration_wrong_side to CoreCommonR.string.calibration_wrong_side_text),
            CalibrationHint.ONE_CHANNEL to (CoreCommonR.string.calibration_one_channel to CoreCommonR.string.calibration_one_channel_text)
        )) {
            measurement.progress.value = CalibrationProgress(round = CalibrationRound.TRY, hint = hint)
            see(words.first)
            see(words.second)
        }
    }

    @Test
    fun `headphones that borrow a result say whose it is`() {
        headphones = sampleHeadphones(title = "AirPods Pro", borrowed = sampleProfile())
        show()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_keep_borrowed, "OPPO Enco X3")).performScrollTo().performClick()
        headphones = sampleHeadphones(title = "AirPods Pro", borrowed = sampleProfile("wired"))
        see(CoreCommonR.string.calibration_keep_borrowed, text(CoreCommonR.string.device_wired_headset))
        assertEquals(listOf("skip"), done)
    }

    @Test
    fun `every problem is explained`() {
        show()
        for (problem in CalibrationProblem.entries) {
            state = HeadphoneCalibrationState(problem = problem)
            rule.onNodeWithText(text(CoreCommonR.string.calibration_take_off)).assertDoesNotExist()
            rule.onNodeWithText(text(CoreCommonR.string.spatial_model_retry)).performScrollTo().assertIsEnabled()
        }
        see(CoreCommonR.string.calibration_not_found)
        see(CoreCommonR.string.calibration_loop)
    }

    /** 横屏、小窗和特大字体下，按钮都够得着 */
    @Test
    @Config(qualifiers = "w820dp-h380dp-land")
    fun `it fits beside the picture on a wide screen`() {
        show()
        see(CoreCommonR.string.calibration_take_off)
        tap(CoreCommonR.string.calibration_start)
        assertEquals(listOf("start"), done)
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun `it can be scrolled on a small screen`() {
        show()
        tap(CoreCommonR.string.calibration_start)
        assertEquals(listOf("start"), done)
    }

    @Test
    fun `the prompt warns, can wait and can be turned off`() {
        rule.setContent {
            MaterialTheme {
                HeadphoneCalibrationPromptDialog(sampleHeadphones(title = null), { done += "calibrate" }, { done += "never" }, { done += "later" })
            }
        }
        val wired = text(CoreCommonR.string.device_wired_headset)
        rule.onNodeWithText(text(CoreCommonR.string.calibration_prompt_title, wired)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_prompt_text)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_now)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_skip)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_never)).performClick()
        assertEquals(listOf("calibrate", "later", "never"), done)
    }

    @Test
    fun `the prompt says when another result is already in use`() {
        rule.setContent {
            MaterialTheme { HeadphoneCalibrationPromptDialog(sampleHeadphones(title = "AirPods Pro", borrowed = sampleProfile()), {}, { done += "never" }, {}) }
        }
        rule.onNodeWithText(text(CoreCommonR.string.calibration_prompt_borrowed)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_never)).performClick()
        assertEquals(listOf("never"), done)
    }
}
