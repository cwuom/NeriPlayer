package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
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
    private var touched by mutableStateOf(false)
    private lateinit var inputMode: InputModeManager
    private lateinit var focus: FocusManager

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun showPage() {
        rule.setContent {
            val system = LocalInputModeManager.current
            inputMode = system
            focus = LocalFocusManager.current
            CompositionLocalProvider(LocalInputModeManager provides remember(system) { TouchableInput(system) { touched } }) {
                BigFocusLayer(covered) { BigPanelHost(panels) { Songs() } }
            }
        }
        rule.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("song").requestFocus()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Composable
    private fun Songs() = Row {
        BigButton("Rail", {}, modifier = Modifier.testTag("rail"))
        BigSurface(
            onClick = {},
            shape = BigPanelShape,
            onLongClick = { panels.show("Song") { BigButton("Play", {}, modifier = Modifier.testTag("play")) } },
            modifier = Modifier.testTag("song")
        ) { }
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

    /** 用空中鼠标点开面板时没有哪一项拿着焦点，过了很久再按遥控器也要接得上 */
    @Test
    fun theRemoteTakesOverAPanelOpenedByTouch() {
        showPage()
        rule.runOnIdle {
            touched = true
            focus.clearFocus()
            panels.show("Song") { BigButton("Play", {}, modifier = Modifier.testTag("play")) }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(20_000)
        rule.onNodeWithTag("play").assertIsNotFocused()
        rule.runOnIdle { touched = false }
        rule.waitForIdle()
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

    /** 面板滑出去的那一小会儿还看得见，点上去、按下去都不能再算数 */
    @Test
    fun aPanelOnItsWayOutTakesNoInput() {
        showPage()
        val pressed = ArrayList<String>()
        rule.runOnIdle { panels.show("Song") { BigButton("Play", { pressed += "play" }, modifier = Modifier.testTag("play")) } }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle(panels::close)
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithTag("play").assertExists()
        rule.onNodeWithTag("play").performTouchInput { click() }
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals(emptyList<String>(), pressed)
        rule.onNodeWithTag("play").assertDoesNotExist()
    }
}

/** 测试环境切不进系统的触摸模式，由 [touched] 代替 */
private class TouchableInput(private val system: InputModeManager, private val touched: () -> Boolean) : InputModeManager {
    override val inputMode: InputMode get() = if (touched()) InputMode.Touch else system.inputMode

    override fun requestInputMode(inputMode: InputMode): Boolean = system.requestInputMode(inputMode)
}
