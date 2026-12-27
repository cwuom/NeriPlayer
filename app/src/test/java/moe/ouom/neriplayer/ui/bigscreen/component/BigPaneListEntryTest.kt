package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 分类多到一屏放不下时，选中靠后的那一项，再从导航栏走下来 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigPaneListEntryTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var input: InputModeManager
    private var selected by mutableStateOf("p19")

    @Before
    fun showPage() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val panes = List(20) { BigPane("p$it", "Pane $it", Icons.Rounded.MusicNote) }
        rule.setContent {
            input = LocalInputModeManager.current
            Column {
                BigButton("Top", {}, modifier = Modifier.testTag("bar"))
                BigSplitPage(panes, selected, onSelect = { selected = it }) { BigOptionRow("Row", onClick = {}) }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("bar").requestFocus()
    }

    @Test
    fun walkingDownStopsAtTheChosenCategoryAndKeepsIt() {
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.onNode(isFocusable() and (hasText("Pane 19") or hasAnyDescendant(hasText("Pane 19")))).assertIsFocused()
        assertEquals("p19", selected)
    }
}
