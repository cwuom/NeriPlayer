package moe.ouom.neriplayer.ui.component.focus

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.ui.component.common.blockUnderlyingTouches
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class CoveredFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var playerShown by mutableStateOf(false)
    private lateinit var input: InputModeManager

    @Before
    fun useKeys() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    @Composable
    private fun Target(tag: String) = Box(Modifier.size(80.dp).testTag(tag).clickable {})

    private fun showApp() {
        rule.setContent {
            input = LocalInputModeManager.current
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().focusUnderlay { playerShown }) {
                    Target("rail")
                    Target("song")
                }
                Box(Modifier.fillMaxSize().focusOverlay(playerShown).blockUnderlyingTouches()) {
                    Column {
                        Target("back")
                        Target("play")
                    }
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("song").requestFocus()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    private fun press(keys: List<Key>) = rule.onRoot().performKeyInput { keys.forEach { pressKey(it) } }

    @Test
    fun openingThePlayerMovesTheFocusIntoItAndClosingBringsItBack() {
        showApp()
        rule.runOnIdle { playerShown = true }
        rule.waitForIdle()
        rule.onNodeWithTag("back").assertIsFocused()
        press(listOf(Key.DirectionDown))
        rule.onNodeWithTag("play").assertIsFocused()

        rule.runOnIdle { playerShown = false }
        rule.waitForIdle()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun theArrowKeysCannotReachThePagesBelowThePlayer() {
        showApp()
        rule.runOnIdle { playerShown = true }
        rule.waitForIdle()
        press(listOf(Key.DirectionUp, Key.DirectionLeft, Key.DirectionRight))
        rule.onNodeWithTag("back").assertIsFocused()
    }

    @Test
    fun aPlayerPreparedInAdvanceIsNotReachableWhileHidden() {
        showApp()
        press(listOf(Key.DirectionUp, Key.DirectionUp, Key.DirectionDown, Key.DirectionDown))
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun aHiddenPageKeptInMemoryDoesNotCatchTheFocus() {
        rule.setContent {
            input = LocalInputModeManager.current
            Row(Modifier.fillMaxSize()) {
                Target("rail")
                Box(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalInputModeManager provides rememberPageInputMode { true }) { Target("hidden") }
                    Box(Modifier.padding(start = 200.dp)) { Target("song") }
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("song").requestFocus()
        press(listOf(Key.DirectionLeft))
        rule.onNodeWithTag("rail").assertIsFocused()
    }

    @Test
    fun goingUpFromTheFloatingBarReturnsToThePageBelowIt() {
        val focus = FloatingBarFocus()
        rule.setContent {
            input = LocalInputModeManager.current
            Box(Modifier.fillMaxSize()) {
                Column(focus.page.fillMaxSize()) {
                    Target("back")
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Target("row1")
                        Target("row2")
                        Box(Modifier.height(400.dp))
                    }
                }
                Box(focus.bar.align(Alignment.BottomStart)) { Target("bar") }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("row2").requestFocus()
        press(listOf(Key.DirectionDown))
        rule.onNodeWithTag("bar").assertIsFocused()
        press(listOf(Key.DirectionUp))
        rule.onNodeWithTag("row2").assertIsFocused()
    }

    @Test
    fun theArrowKeysLeaveASearchField() {
        rule.setContent {
            input = LocalInputModeManager.current
            Column(Modifier.fillMaxSize()) {
                Target("tab")
                BasicTextField("query", onValueChange = {}, singleLine = true, modifier = Modifier.testTag("search").singleLineFieldFocus())
                Target("result")
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("search").requestFocus()
        press(listOf(Key.DirectionDown))
        rule.onNodeWithTag("result").assertIsFocused()
        press(listOf(Key.DirectionUp, Key.DirectionUp))
        rule.onNodeWithTag("tab").assertIsFocused()
    }

    @Test
    fun theArrowKeysScrollToTextBeyondTheLastButton() {
        val page = ScrollState(300)
        rule.setContent {
            input = LocalInputModeManager.current
            Column(Modifier.fillMaxSize().keyScrollPastEnds(page).verticalScroll(page)) {
                Box(Modifier.height(400.dp))
                Target("button")
                Box(Modifier.height(900.dp))
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("button").requestFocus()
        press(List(4) { Key.DirectionUp })
        rule.runOnIdle { assertEquals(0, page.value) }
        press(List(6) { Key.DirectionDown })
        rule.runOnIdle { assertEquals(page.maxValue, page.value) }
        rule.onNodeWithTag("button").assertIsFocused()
    }
}
