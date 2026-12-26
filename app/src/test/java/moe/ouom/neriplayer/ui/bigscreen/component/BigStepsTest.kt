package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigStepsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val panels = BigPanelState()
    private val steps = BigSteps()

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun showPanel(note: String? = null) {
        rule.setContent { BigPanelHost(panels) { BigButton("Page", {}, modifier = Modifier.testTag("page")) } }
        rule.runOnIdle {
            panels.show("Mod") {
                BigStepped(steps) {
                    BigOptionRow("Use", onClick = {}, modifier = Modifier.testTag("use"))
                    BigOptionRow("Permissions", modifier = steps.mark("permissions").testTag("permissions"), onClick = {
                        steps.open("permissions") { BigButton("Network", {}, modifier = Modifier.testTag("network")) }
                    })
                    if (note != null) {
                        Text(note)
                        Text("The end", Modifier.testTag("end"))
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    private fun press(vararg keys: Key) {
        rule.onRoot().performKeyInput { keys.forEach { pressKey(it) } }
        settle()
    }

    /** 走进一步再退回来，还停在刚才那一行，不用从头再往下按一遍 */
    @Test
    fun backReturnsToTheRowThatOpenedTheStep() {
        showPanel()
        rule.onNodeWithTag("use").assertIsFocused()
        press(Key.DirectionDown, Key.DirectionCenter)
        rule.onNodeWithTag("network").assertIsFocused()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        rule.onNodeWithTag("permissions").assertIsFocused()
        assertNotNull("the panel stays open", panels.content)
    }

    @Test
    fun backOnTheFirstStepClosesThePanel() {
        showPanel()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertNull(panels.content)
        rule.onNodeWithTag("page").assertIsFocused()
    }

    /** 权限说明、联网地址可以很长，上面没有能停的控件，方向键也要翻得到底，再翻得回来 */
    @Test
    fun theArrowKeysReachTextBelowTheLastRow() {
        showPanel(note = "A line of the notes\n".repeat(60))
        rule.onNodeWithTag("end").assertIsNotDisplayed()
        repeat(12) { press(Key.DirectionDown) }
        rule.onNodeWithTag("end").assertIsDisplayed()
        repeat(12) { press(Key.DirectionUp) }
        rule.onNodeWithTag("use").assertIsDisplayed().assertIsFocused()
    }
}
