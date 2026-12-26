package moe.ouom.neriplayer.ui.bigscreen.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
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
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigPageReturnTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val panels = BigPanelState()
    private val mods = mutableStateListOf("first", "second")

    @Before
    fun showAListWithAPanel() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            val bar = remember { FocusRequester() }
            val entry = remember { BigPageEntry() }
            val navigator = remember { BigNavigator(mutableStateOf(BigSection.Settings)) }
            BigPanelHost(panels) {
                Column {
                    BigButton("Settings", {}, modifier = Modifier.testTag("bar"))
                    BigPageHost(navigator, bar, entry, 0, { panels.content != null }, Modifier) {
                        Column {
                            BigButton("Install", {}, modifier = Modifier.testTag("install"))
                            mods.forEach { mod -> BigButton(mod, { panels.show(mod) { Uninstall(mod) } }, modifier = Modifier.testTag(mod)) }
                        }
                    }
                }
            }
        }
        settle()
    }

    @Composable
    private fun Uninstall(mod: String) = BigButton("Uninstall", {
        mods -= mod
        panels.close()
    }, modifier = Modifier.testTag("uninstall"))

    private fun settle() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
    }

    private fun confirm() {
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        settle()
    }

    /** 从面板里卸载一个模组，它那一行没了，焦点留在这一页，不跳到导航栏 */
    @Test
    fun theFocusStaysOnThePageWhenItsRowIsGone() {
        rule.onNodeWithTag("second").requestFocus()
        confirm()
        rule.onNodeWithTag("uninstall").assertIsFocused()
        confirm()
        rule.onNodeWithTag("install").assertIsFocused()
    }

    @Test
    fun closingThePanelReturnsToTheRowThatOpenedIt() {
        rule.onNodeWithTag("second").requestFocus()
        confirm()
        rule.runOnIdle { panels.close() }
        settle()
        rule.onNodeWithTag("second").assertIsFocused()
    }
}
