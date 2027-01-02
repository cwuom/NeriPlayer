package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.component.focus.createRemoteControlRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigKeyboardTest {
    @get:Rule
    val rule = createRemoteControlRule()

    private val finished = mutableStateListOf<String>()
    private var typing by mutableStateOf(true)
    private var bar by mutableStateOf(40.dp)
    private var covered by mutableStateOf(false)
    private lateinit var back: OnBackPressedDispatcher
    private lateinit var view: View

    /** 系统是不是还记着要显示键盘 */
    private val keyboardWanted: Boolean get() = shadowOf(view.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible
    private val wantedWhenDone = ArrayList<Boolean>()

    @Composable
    private fun Field() {
        view = LocalView.current
        BigTextInput(
            "old",
            onDone = {
                wantedWhenDone += keyboardWanted
                finished += it
                typing = false
            },
            modifier = Modifier.testTag("field")
        )
    }

    private fun showField() {
        rule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            BigKeyboardHost { BigFocusLayer(covered) { if (typing) Field() } }
        }
        rule.onNodeWithTag("field").assertIsFocused()
        rule.onNodeWithTag("field").performTextReplacement("new")
    }

    @Test
    fun theDoneKeyHandsOverTheText() {
        showField()
        rule.onNodeWithTag("field").performImeAction()
        rule.runOnIdle { assertEquals(listOf("new"), finished.toList()) }
    }

    @Test
    fun theArrowKeysLeaveTheField() {
        showField()
        rule.onNodeWithTag("field").performKeyInput { pressKey(Key.DirectionDown) }
        rule.runOnIdle { assertEquals(listOf("new"), finished.toList()) }
    }

    @Test
    fun backKeepsWhatWasTyped() {
        showField()
        rule.runOnUiThread { back.onBackPressed() }
        rule.runOnIdle { assertEquals(listOf("new"), finished.toList()) }
    }

    /** 有的电视键盘自己收起时不告诉系统。等焦点走了再说就晚了，键盘会在别的页面上又弹出来 */
    @Test
    fun theKeyboardIsDismissedBeforeTheTextIsHandedOver() {
        showField()
        rule.runOnIdle { assertTrue(keyboardWanted) }
        rule.onNodeWithTag("field").performKeyInput { pressKey(Key.DirectionDown) }
        rule.runOnIdle { assertEquals(listOf(false), wantedWhenDone) }
    }

    @Test
    fun aPlayerThatCoversThePageEndsTheInput() {
        showField()
        rule.runOnIdle { covered = true }
        rule.runOnIdle {
            assertEquals(listOf("new"), finished.toList())
            assertEquals(listOf(false), wantedWhenDone)
        }
    }

    @Test
    fun theLeftAndRightKeysStillMoveTheCursor() {
        showField()
        rule.onNodeWithTag("field").performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionRight)
        }
        rule.runOnIdle { assertEquals(emptyList<String>(), finished.toList()) }
    }

    @Test
    fun nothingMovesWhileTheSystemBarsComeAndGo() {
        typing = false
        rule.setContent {
            BigKeyboardHost {
                BigSteadyFrame(Modifier.fillMaxSize().padding(top = 40.dp, bottom = bar)) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).testTag("page"))
                        if (typing) Field()
                    }
                    Box(Modifier.fillMaxSize().testTag("player"))
                }
            }
        }
        val before = rule.onNodeWithTag("player").getUnclippedBoundsInRoot()
        rule.runOnIdle { typing = true }
        rule.waitForIdle()
        rule.runOnIdle { bar = 0.dp }
        assertEquals(before, rule.onNodeWithTag("player").getUnclippedBoundsInRoot())
        rule.runOnIdle { typing = false }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(before.height + 40.dp, rule.onNodeWithTag("player").getUnclippedBoundsInRoot().height)
    }
}

class BigKeyboardOverlapTest {
    @Test
    fun `without a keyboard nothing is given up`() = assertEquals(0, keyboardOverlap(1000, Int.MAX_VALUE, 1080, 0))

    @Test
    fun `a keyboard at the bottom covers only what it reaches`() = assertEquals(320, keyboardOverlap(1000, 1080, 1080, 400))

    @Test
    fun `a page that ends above the keyboard stays whole`() = assertEquals(0, keyboardOverlap(600, 1080, 1080, 400))

    @Test
    fun `a window the system has already shortened is not counted twice`() = assertEquals(320, keyboardOverlap(1000, 680, 1080, 400))
}
