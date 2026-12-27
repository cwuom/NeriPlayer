package moe.ouom.neriplayer.ui.component.focus

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onKeyEvent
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
    private var linkShown by mutableStateOf(false)
    private lateinit var scope: CoroutineScope
    private lateinit var input: InputModeManager

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun show(first: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent {
            input = LocalInputModeManager.current
            scope = rememberCoroutineScope()
            Column(Modifier.fillMaxSize().keyScrollPastEnds(page, first).verticalScroll(page)) {
                Box(Modifier.fillMaxWidth().height(40.dp).testTag("button").focusable())
                content()
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("button").requestFocus()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun showLongText() = show { Box(Modifier.fillMaxWidth().height(4_000.dp)) }

    private fun settle() = rule.mainClock.advanceTimeBy(5_000)

    private fun down() = rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }

    @Test
    fun aPressWhileThePageMovesByItselfNeverJumpsBack() {
        showLongText()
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
        showLongText()
        repeat(3) {
            down()
            rule.mainClock.advanceTimeBy(32)
        }
        rule.mainClock.advanceTimeBy(5_000)
        assertEquals(page.viewportSize * 1.2f, page.value.toFloat(), 3f)
    }

    /** 一项比整屏还长时一屏屏看完，看完了才走到下一项 */
    @Test
    fun aPieceTallerThanTheScreenIsReadToItsEndFirst() {
        show {
            Box(Modifier.fillMaxWidth().height(1_400.dp).testTag("article").focusable())
            Box(Modifier.fillMaxWidth().height(40.dp).testTag("next").focusable())
        }
        down()
        settle()
        rule.onNodeWithTag("article").assertIsFocused()
        val seen = arrayListOf(page.value)
        repeat(12) {
            if (seen.last() < page.maxValue) {
                down()
                settle()
                seen += page.value
            }
        }
        val step = page.viewportSize * 0.4f
        assertTrue("$seen", seen.zipWithNext().all { (from, to) -> to > from && to - from <= step + 3f })
        down()
        settle()
        rule.onNodeWithTag("next").assertIsFocused()
    }

    /** 滑条自己会吃掉上下键，不抢在它前面处理就走不出来 */
    @Test
    fun aControlThatEatsTheArrowKeysCanStillBeLeft() {
        show(first = true) {
            Box(Modifier.fillMaxWidth().height(40.dp).testTag("slider").onKeyEvent { true }.focusable())
            Box(Modifier.fillMaxWidth().height(40.dp).testTag("next").focusable())
        }
        down()
        settle()
        rule.onNodeWithTag("slider").assertIsFocused()
        down()
        settle()
        rule.onNodeWithTag("next").assertIsFocused()
    }

    /** 夹在两个按钮中间的长说明也停得住，短的照旧跳过去 */
    @Test
    fun longNotesBetweenButtonsCanBeStoppedAt() {
        show {
            Box(Modifier.fillMaxWidth().testTag("short").readingStop().height(40.dp))
            Box(Modifier.fillMaxWidth().testTag("long").readingStop().height(300.dp))
            Box(Modifier.fillMaxWidth().height(40.dp).testTag("next").focusable())
        }
        down()
        settle()
        rule.onNodeWithTag("long").assertIsFocused()
        down()
        settle()
        rule.onNodeWithTag("next").assertIsFocused()
    }

    /** 页面里只有字，焦点停在上面的按钮上，也要能一路看到底，再回到开头 */
    @Test
    fun aPageWithOnlyWordsScrollsFromTheButtonAboveIt() {
        rule.setContent {
            input = LocalInputModeManager.current
            val body = remember { FocusRequester() }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(40.dp).keyScrollBelow(page, body)) { Box(Modifier.fillMaxSize().testTag("refresh").focusable()) }
                Column(Modifier.fillMaxSize().focusRequester(body).focusGroup().verticalScroll(page)) {
                    if (linkShown) Box(Modifier.fillMaxWidth().height(40.dp).testTag("link").focusable())
                    Box(Modifier.fillMaxWidth().height(1_600.dp))
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("refresh").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionDown, times = 12)
        assertTrue(page.maxValue > 0)
        assertEquals(page.maxValue, page.value)
        rule.onNodeWithTag("refresh").assertIsFocused()
        press(Key.DirectionUp, times = 12)
        assertEquals(0, page.value)
        linkShown = true
        press(Key.DirectionDown)
        rule.onNodeWithTag("link").assertIsFocused()
    }

    private fun press(key: Key, times: Int = 1) = repeat(times) {
        rule.waitForIdle()
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** 加载失败时只有一个重试按钮，按下去的几下不能攒着，等列表出来再滚走 */
    @Test
    fun pressesBeforeTheListExistsAreNotKeptForIt() {
        val list = LazyListState()
        var loaded by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            Box(Modifier.fillMaxSize().keyScrollPastEnds(list, first = true)) {
                if (loaded) LazyColumn(state = list) { items(50) { Box(Modifier.fillMaxWidth().height(100.dp)) } }
                Box(Modifier.fillMaxWidth().height(40.dp).testTag("button").focusable())
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("button").requestFocus()
        repeat(3) { down() }
        rule.waitForIdle()
        rule.runOnIdle { loaded = true }
        rule.waitForIdle()
        assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        down()
        rule.waitForIdle()
        assertTrue(list.firstVisibleItemIndex > 0)
    }
}
