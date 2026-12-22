package moe.ouom.neriplayer.ui.animation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PreparedContentHostTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var shown by mutableStateOf(false)
    private var prepares by mutableStateOf(true)
    private var title by mutableStateOf("first")
    private var tone by mutableStateOf("light")
    private var quiet = true
    private var built = 0
    private var started = 0
    private var stopped = 0

    @Test
    fun `content is built ahead but starts nothing until it appears`() {
        show()
        idleFor(2_000L)
        assertEquals("空闲时就该搭好", 1, built)
        assertEquals("没出现之前不能运行副作用", 0, started)
        composeRule.onNodeWithTag(BODY).assertDoesNotExist()

        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithTag(BODY).assertIsDisplayed()
        assertEquals("出现时应当接手搭好的那一份", 1, built)
        assertEquals(1, started)
    }

    @Test
    fun `changes made while it waits are there when it appears`() {
        show()
        idleFor(2_000L)
        composeRule.runOnIdle {
            title = "second"
            tone = "dark"
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithTag(TEXT).assertTextEquals("second dark")
        assertEquals(1, built)
    }

    @Test
    fun `nothing is built while the user is busy and opening still works`() {
        quiet = false
        show()
        idleFor(4_000L)
        assertEquals(0, built)

        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithTag(BODY).assertIsDisplayed()
        assertEquals(1, built)
    }

    @Test
    fun `closing stops the content and prepares a fresh one`() {
        show()
        idleFor(2_000L)
        composeRule.runOnIdle { shown = true }
        composeRule.waitForIdle()
        composeRule.runOnIdle { shown = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BODY).assertDoesNotExist()
        assertEquals(1, stopped)

        idleFor(2_000L)
        assertEquals("关掉以后要为下一次再搭一份", 2, built)
        assertEquals(1, started)

        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithTag(BODY).assertIsDisplayed()
        assertEquals(2, built)
        assertEquals(2, started)
    }

    @Test
    fun `turning preparation off drops what was built`() {
        show()
        idleFor(2_000L)
        composeRule.runOnIdle { prepares = false }
        idleFor(2_000L)

        composeRule.runOnIdle { shown = true }
        composeRule.onNodeWithTag(BODY).assertIsDisplayed()
        assertEquals(2, built)
        assertEquals("丢掉的那份从来没有启动过", 1, started)
    }

    private fun show() {
        composeRule.setContent {
            CompositionLocalProvider(LocalTone provides tone) {
                PreparedContentHost(
                    shown = { shown },
                    prepares = prepares,
                    prepareKey = null,
                    isQuiet = { quiet },
                    startDelayMillis = 500L
                ) { Body() }
            }
        }
        composeRule.waitForIdle()
    }

    private fun idleFor(millis: Long) {
        repeat((millis / STEP_MS).toInt()) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            composeRule.waitForIdle()
        }
    }

    @Composable
    private fun Body() {
        remember { built++ }
        DisposableEffect(Unit) {
            started++
            onDispose { stopped++ }
        }
        Box(Modifier.fillMaxSize().testTag(BODY)) {
            Text("$title ${LocalTone.current}", Modifier.testTag(TEXT))
        }
    }

    private companion object {
        const val BODY = "body"
        const val TEXT = "text"
        const val STEP_MS = 250L
        val LocalTone = staticCompositionLocalOf { "none" }
    }
}
