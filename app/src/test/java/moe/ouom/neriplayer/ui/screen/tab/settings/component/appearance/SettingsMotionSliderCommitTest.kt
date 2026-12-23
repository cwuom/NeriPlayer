package moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance

import android.app.Application
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.LyricBlurSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.LyricLineSpacingSetting
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsMotionSliderCommitTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun releasedSliderKeepsItsPreviewUntilTheSavedValueArrives() {
        val savedAmount = mutableFloatStateOf(1f)
        var committedAmount: Float? = null
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "885522",
                uiStyle = UiStyle.Material,
                animateColors = false
            ) {
                LyricBlurSettings(
                    enabled = true,
                    onEnabledChange = {},
                    amount = savedAmount.floatValue,
                    onAmountChange = { committedAmount = it }
                )
            }
        }
        composeRule.waitForIdle()

        val slider = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        )
        slider.performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.75f, centerY), delayMillis = 300L)
        }
        composeRule.waitForIdle()
        val previewAmount = slider.fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue("the gesture must move the slider away from its saved value", previewAmount > 4f)

        slider.performTouchInput { up() }
        composeRule.waitForIdle()

        assertNotNull("releasing the pointer must commit the preview", committedAmount)
        assertEquals(previewAmount, checkNotNull(committedAmount), 0.01f)
        assertEquals(
            "the slider must not jump to the old value while persistence is pending",
            previewAmount,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.01f
        )

        composeRule.runOnIdle { savedAmount.floatValue = checkNotNull(committedAmount) }
        composeRule.waitForIdle()
        assertEquals(
            previewAmount,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.01f
        )
    }

    @Test
    fun lineSpacingSliderCommitsTenPercentStepsInsideItsRange() {
        val saved = mutableFloatStateOf(1f)
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "885522",
                uiStyle = UiStyle.Material,
                animateColors = false
            ) {
                LyricLineSpacingSetting(saved.floatValue) { saved.floatValue = it }
            }
        }
        val slider = composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        )

        for ((requested, stored) in listOf(1.32f to 1.3f, 5f to 2f, 0f to 0.5f)) {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { it(requested) }
            composeRule.waitForIdle()
            assertEquals(stored, saved.floatValue, 0.001f)
        }
    }
}
