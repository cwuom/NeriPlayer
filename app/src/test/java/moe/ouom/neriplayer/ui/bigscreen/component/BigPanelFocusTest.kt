package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigPanelFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val panels = BigPanelState()
    private var covered by mutableStateOf(false)
    private lateinit var inputMode: InputModeManager

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun showPage() {
        rule.setContent {
            inputMode = LocalInputModeManager.current
            BigFocusLayer(covered) {
                BigPanelHost(panels) {
                    Row {
                        BigButton("Rail", {}, modifier = Modifier.testTag("rail"))
                        BigSurface(
                            onClick = {},
                            shape = BigPanelShape,
                            onLongClick = { panels.show("Song") { BigButton("Play", {}, modifier = Modifier.testTag("play")) } },
                            modifier = Modifier.testTag("song")
                        ) { }
                    }
                }
            }
        }
        rule.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("song").requestFocus()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun menuKeyOpensThePanelAndClosingItReturnsToTheSong() {
        showPage()
        rule.onRoot().performKeyInput { pressKey(Key.Menu) }
        rule.waitForIdle()
        rule.onNodeWithTag("play").assertIsFocused()

        rule.runOnIdle(panels::close)
        rule.waitForIdle()
        assertNull(panels.content)
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun theArrowKeysStayInsideThePanel() {
        showPage()
        rule.runOnIdle { panels.show("Song") { BigButton("Play", {}, modifier = Modifier.testTag("play")) } }
        rule.waitForIdle()
        rule.onRoot().performKeyInput {
            listOf(Key.DirectionLeft, Key.DirectionUp, Key.DirectionDown, Key.DirectionRight).forEach { pressKey(it) }
        }
        rule.onNodeWithTag("play").assertIsFocused()
    }

    @Test
    fun theNextStepInThePanelTakesTheFocus() {
        showPage()
        var step by mutableStateOf(1)
        rule.runOnIdle { panels.show("Sync") { if (step == 1) BigButton("Token", {}, modifier = Modifier.testTag("first")) else BigButton("Repository", {}, modifier = Modifier.testTag("second")) } }
        rule.waitForIdle()
        rule.onNodeWithTag("first").assertIsFocused()
        rule.runOnIdle { step = 2 }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.onNodeWithTag("second").assertIsFocused()
    }

    @Test
    fun aPageUncoveredByThePlayerKeepsItsPlace() {
        showPage()
        rule.runOnIdle { covered = true }
        rule.waitForIdle()
        rule.runOnIdle { covered = false }
        rule.waitForIdle()
        rule.onNodeWithTag("song").assertIsFocused()
        assertEquals(InputMode.Keyboard, rule.runOnIdle { inputMode.inputMode })
    }
}
