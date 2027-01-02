package moe.ouom.neriplayer.ui.screen.calibration

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.sin
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationCurve
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.PhoneEdge
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningFocus
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationState
import moe.ouom.neriplayer.ui.viewmodel.calibration.TuningState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** 两种外观各留一组图：准备、找麦克风、试音时的提示、正在量、量完；另外看看麦克风在别的边上时怎么画 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-w400dp-h860dp-port-xhdpi")
class HeadphoneCalibrationPicturesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(HeadphoneCalibrationState())
    private val measurement = SampleMeasurement()
    private var microphone by mutableStateOf(MicrophonePlace())

    @Test
    fun `the page in the clean look is drawn for comparison`() = draw("clean", UiStyle.Clean, dark = false)

    @Test
    fun `the page in the material look is drawn for comparison`() = draw("material", UiStyle.Material, dark = true)

    /** 耳机要从麦克风真正所在的那条边贴过来，字和对勾都还是正的 */
    @Test
    fun `the earbud comes to the edge where the microphone is`() {
        show(UiStyle.Clean, dark = false)
        for ((name, place) in listOf("top" to MicrophonePlace(PhoneEdge.TOP, 0.2f), "left" to MicrophonePlace(PhoneEdge.LEFT), "right" to MicrophonePlace(PhoneEdge.RIGHT, 0.8f))) {
            microphone = place
            turnTo(HeadphoneCalibrationState(), 1_200)
            save("$name-ready", CoreCommonR.string.calibration_take_off)
            state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
            hint("$name-loop", CalibrationHint.LOOP, 0.35f, CoreCommonR.string.calibration_find, after = 2_400)
            hint("$name-found", CalibrationHint.FOUND, 1f, CoreCommonR.string.calibration_found)
            measurement.at(9.6f)
            rule.mainClock.advanceTimeBy(1_500)
            save("$name-measuring", CoreCommonR.string.calibration_measuring)
            turnTo(HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect), 4_000)
            save("$name-done", CoreCommonR.string.calibration_after)
        }
    }

    /** 页面停着不动时不会自己去看状态变没变，要先等它收到，再往前走 */
    private fun turnTo(next: HeadphoneCalibrationState, after: Long) {
        state = next
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(after)
    }

    @Test
    fun `the prompt is drawn for comparison`() = prompt("clean", UiStyle.Clean, dark = false)

    /** 三个按钮的字都长时也要放得下 */
    @Test
    @Config(qualifiers = "de-w360dp-h760dp-port-xhdpi")
    fun `the prompt with long words is drawn for comparison`() = prompt("material-long", UiStyle.Material, dark = true)

    /** 以前校准过的列表，和点开其中一副 */
    @Test
    fun `the saved results are drawn for comparison`() {
        val checked = List(CalibrationCurve.POINTS) { 0.7f * sin(it * 0.5f) }
        val saved = listOf(sampleProfile().copy(checked = checked), sampleProfile("AirPods Pro").copy(checked = checked), sampleProfile("wired"))
        rule.setContent {
            Themed(UiStyle.Clean, dark = false) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { SavedCalibrations(saved, SavedCalibrationActions({ _, _ -> }, {})) }
            }
        }
        save("saved-list", CoreCommonR.string.calibration_saved)
        rule.onNodeWithText("AirPods Pro").performClick()
        rule.mainClock.advanceTimeBy(3_000)
        saveDialog("saved-one")
    }

    @Composable
    private fun Themed(style: UiStyle, dark: Boolean, content: @Composable () -> Unit) = NeriTheme(
        followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false, content = content
    )

    private fun saveDialog(name: String) {
        rule.waitForIdle()
        val window = checkNotNull(ShadowDialog.getLatestDialog().window)
        rule.runOnUiThread { PagePictures.save("headphone-calibration-$name", window.decorView) }
    }

    private fun prompt(name: String, style: UiStyle, dark: Boolean) {
        rule.setContent { Themed(style, dark) { HeadphoneCalibrationPromptDialog(sampleHeadphones(), {}, {}, {}) } }
        rule.waitForIdle()
        for (button in listOf(CoreCommonR.string.calibration_now, CoreCommonR.string.calibration_skip, CoreCommonR.string.calibration_never)) {
            rule.onNodeWithText(rule.activity.getString(button)).assertIsDisplayed()
        }
        saveDialog("prompt-$name")
    }

    private fun hint(name: String, hint: CalibrationHint, near: Float, shown: Int, after: Long = 1_500) {
        measurement.near.value = near
        measurement.progress.value = CalibrationProgress(round = CalibrationRound.TRY, hint = hint)
        rule.mainClock.advanceTimeBy(after)
        save(name, shown)
    }

    private fun show(style: UiStyle, dark: Boolean) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Themed(style, dark) {
                Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                    HeadphoneCalibrationContent(
                        state, sampleHeadphones(), measurement.progress, measurement.position, measurement.near, microphone, anySaved = true, HeadphoneCalibrationActions({}, {}, {}, {}, {}, {}, {}, TuningActions({}, {}, {}, {}))
                    )
                }
            }
        }
    }

    private fun draw(name: String, style: UiStyle, dark: Boolean) {
        show(style, dark)
        rule.mainClock.advanceTimeBy(1_200)
        save("$name-ready", CoreCommonR.string.calibration_take_off)
        state = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        hint("$name-loop", CalibrationHint.LOOP, 0.35f, CoreCommonR.string.calibration_find, after = 2_400)
        hint("$name-hold", CalibrationHint.HOLD, 0.9f, CoreCommonR.string.calibration_hold)
        hint("$name-closer", CalibrationHint.CLOSER, 0.45f, CoreCommonR.string.calibration_closer)
        hint("$name-found", CalibrationHint.FOUND, 1f, CoreCommonR.string.calibration_found)
        hint("$name-hint", CalibrationHint.ONE_CHANNEL, 0f, CoreCommonR.string.calibration_one_channel)
        measurement.at(9.6f)
        rule.mainClock.advanceTimeBy(1_500)
        save("$name-measuring", CoreCommonR.string.calibration_measuring)
        turnTo(HeadphoneCalibrationState(CalibrationPhase.DONE, effect = sampleEffect), 4_000)
        save("$name-done", CoreCommonR.string.calibration_after)
        turnTo(state.copy(next = true), 1_200)
        save("$name-next", CoreCommonR.string.calibration_tune_next)
        val tuning = TuningState(number = 2, all = 17, playing = TuningSound.FIRST, heard = setOf(TuningSound.FIRST), focus = TuningFocus.BASS)
        turnTo(state.copy(tuning = tuning), 1_200)
        save("$name-tuning", CoreCommonR.string.calibration_tune_bass)
        turnTo(state.copy(tuning = tuning.copy(number = 3, playing = TuningSound.SECOND, heard = setOf(TuningSound.FIRST, TuningSound.SECOND), focus = TuningFocus.HARSH)), 1_200)
        save("$name-tuning-other", CoreCommonR.string.calibration_tune_harsh)
    }

    private fun save(name: String, shown: Int) {
        rule.runOnUiThread { PagePictures.save("headphone-calibration-$name", rule.activity.window.decorView) }
        rule.onNodeWithText(rule.activity.getString(shown)).assertIsDisplayed()
    }
}
