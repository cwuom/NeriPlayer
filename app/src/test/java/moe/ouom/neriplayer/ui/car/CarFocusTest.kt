package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageEntry
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageHost
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class CarFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var retryShown by mutableStateOf(true)
    private lateinit var input: InputModeManager

    @Before
    fun showPageNextToAPlayer() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            val entry = remember { BigPageEntry() }
            val bar = remember { FocusRequester() }
            val play = remember { FocusRequester() }
            val navigator = remember { BigNavigator(mutableStateOf(BigSection.Home)) }
            val content = remember { FocusRequester() }
            Row(Modifier.contentFirst(content).fillMaxSize()) {
                Column(Modifier.onFocusChanged { entry.outside = it.hasFocus }.playFirst(play)) {
                    BigButton("Progress", {}, modifier = Modifier.testTag("progress"))
                    BigButton("Play", {}, modifier = Modifier.testTag("play").focusRequester(play))
                }
                BigPageHost(navigator, bar, entry, 0, { false }, Modifier.weight(1f).focusRequester(content).onPreviewKeyEvent(entry::onKey)) {
                    Row {
                        if (retryShown) BigButton("Retry", {}, modifier = Modifier.testTag("retry"))
                        BigButton("Album", {}, modifier = Modifier.testTag("album"))
                    }
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("retry").requestFocus()
    }

    private fun settle() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    @Test
    fun walkingToThePlayerLandsOnPlayAndStaysThere() {
        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        settle()
        rule.onNodeWithTag("play").assertIsFocused()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        settle()
        rule.onNodeWithTag("progress").assertIsFocused()
    }

    @Test
    fun aButtonThatDisappearsHandsTheFocusToThePage() {
        rule.runOnIdle { retryShown = false }
        settle()
        rule.onNodeWithTag("album").assertIsFocused()
    }
}
