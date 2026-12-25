package moe.ouom.neriplayer.ui.component.focus

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class KeyScrollPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val page = ScrollState(0)
    private lateinit var scope: CoroutineScope
    private lateinit var input: InputModeManager

    @Before
    fun showLongText() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            scope = rememberCoroutineScope()
            Column(Modifier.fillMaxSize().keyScrollPastEnds(page).verticalScroll(page)) {
                Box(Modifier.fillMaxWidth().height(40.dp).testTag("button").focusable())
                Box(Modifier.fillMaxWidth().height(4_000.dp))
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("button").requestFocus()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun down() = rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }

    @Test
    fun aPressWhileThePageMovesByItselfNeverJumpsBack() {
        rule.runOnUiThread { scope.launch { page.animateScrollTo(page.maxValue, tween(1_000, easing = LinearEasing)) } }
        rule.mainClock.advanceTimeBy(700)
        val before = page.value
        assertTrue(before > page.viewportSize)
        down()
        rule.mainClock.advanceTimeBy(3_000)
        assertTrue("$before -> ${page.value}", page.value > before)
    }

    @Test
    fun quickPressesAddUp() {
        repeat(3) {
            down()
            rule.mainClock.advanceTimeBy(32)
        }
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals(page.viewportSize * 1.2f, page.value.toFloat(), 3f)
    }
}
