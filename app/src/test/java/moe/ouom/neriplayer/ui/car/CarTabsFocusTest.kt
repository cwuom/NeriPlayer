package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.bigSections
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class CarTabsFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val navigator = BigNavigator(mutableStateOf(BigSection.Home))
    private val requester = FocusRequester()
    private lateinit var input: InputModeManager

    @Before
    fun walkToTheSettings() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            CarTabs(navigator.sections, navigator.section, canGoBack = false, requester, onBack = {}, navigator::select, onDrive = {}, movedByUser = { true })
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        tab(BigSection.Home).requestFocus()
        repeat(3) {
            rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            settle()
        }
        assertEquals(BigSection.Settings, navigator.section)
    }

    private fun tab(section: BigSection) = rule.onNodeWithText(rule.activity.getString(section.labelRes), useUnmergedTree = false)

    private fun settle() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    /** 焦点要是还留在设置上，过一会儿又会把设置选回来 */
    @Test
    fun goingBackToTheFirstSectionTakesTheFocusAlong() {
        rule.runOnIdle { navigator.select(navigator.start) }
        settle()
        assertEquals(BigSection.Home, navigator.section)
        tab(BigSection.Home).assertIsFocused()
    }

    @Test
    fun theFocusedSectionStaysPutWhenOthersAreHidden() {
        rule.runOnIdle { navigator.show(bigSections(localOnly = true)) }
        settle()
        assertEquals(BigSection.Settings, navigator.section)
        tab(BigSection.Settings).assertIsFocused()
        rule.runOnIdle { navigator.show(bigSections(localOnly = false)) }
        settle()
        assertEquals(BigSection.Settings, navigator.section)
        tab(BigSection.Settings).assertIsFocused()
    }
}
