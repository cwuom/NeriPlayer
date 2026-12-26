package moe.ouom.neriplayer.ui.bigscreen.search

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigSearchHistoryFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var input: InputModeManager

    @Before
    fun showHistory() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            Column {
                Row {
                    Spacer(Modifier.width(260.dp))
                    BigButton("Source", {}, modifier = Modifier.testTag("source"))
                    Spacer(Modifier.width(200.dp))
                    BigButton("Speak", {}, modifier = Modifier.testTag("speak"))
                }
                BigSearchHistory(listOf("rain", "night"), onPick = {}, onClear = {})
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("source").requestFocus()
    }

    private fun press(vararg names: String) = rule.onRoot().performKeyInput {
        names.forEach { pressKey(if (it == "down") Key.DirectionDown else Key.DirectionRight) }
    }

    @Test
    fun goingDownStartsAtTheNewestWord() {
        press("down")
        rule.onNodeWithText("rain").assertIsFocused()
    }

    @Test
    fun theEndOfTheRowDoesNotJumpToTheMicrophone() {
        press("down", "right", "right", "right", "right")
        rule.onNodeWithContentDescription(rule.activity.getString(AppR.string.tv_search_clear)).assertIsFocused()
    }
}
