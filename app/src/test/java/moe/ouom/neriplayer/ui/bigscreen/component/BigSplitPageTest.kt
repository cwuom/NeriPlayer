package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigSplitPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var input: InputModeManager
    private var selected by mutableStateOf("p6")

    @Before
    fun showPage() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val panes = List(7) { BigPane("p$it", "Pane $it", Icons.Rounded.MusicNote) }
        rule.setContent {
            input = LocalInputModeManager.current
            BigSplitPage(panes, selected, onSelect = { selected = it }) {
                key(selected) {
                    Column {
                        repeat(8) { BigOptionRow("Row $it", onClick = {}, modifier = Modifier.testTag("$selected/$it")) }
                    }
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithText("Pane 6").requestFocus()
    }

    private fun press(keys: List<Key>) = rule.onRoot().performKeyInput { keys.forEach { pressKey(it) } }

    @Test
    fun theLastCategoryStillOpensAtTheFirstRow() {
        press(listOf(Key.DirectionRight))
        rule.onNodeWithTag("p6/0").assertIsFocused()
    }

    @Test
    fun comingBackReturnsToTheRowThatWasLeft() {
        press(listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight))
        rule.onNodeWithTag("p6/2").assertIsFocused()
    }

    @Test
    fun anotherCategoryStartsAtItsFirstRow() {
        press(listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionLeft, Key.DirectionUp))
        rule.waitForIdle()
        press(listOf(Key.DirectionRight))
        rule.onNodeWithTag("p5/0").assertIsFocused()
    }
}
