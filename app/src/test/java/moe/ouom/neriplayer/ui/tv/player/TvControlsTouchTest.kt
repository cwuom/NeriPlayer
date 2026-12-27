package moe.ouom.neriplayer.ui.tv.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class TvControlsTouchTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var time = 1_000L
    private val controls = TvControlsVisibility { time }
    private var listClicks = 0
    private var buttonClicks = 0

    @Before
    fun showPlayerOverAList() {
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { listClicks++ })
                Box(Modifier.fillMaxSize().testTag("player").wakesOnTouch(controls), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.size(80.dp).testTag("next").clickable { buttonClicks++ })
                }
            }
        }
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performTouchInput { click() }
        rule.waitForIdle()
    }

    @Test
    fun theBackgroundOfThePlayerDoesNotReachTheListBelow() {
        tap("player")
        assertEquals(0, listClicks)
    }

    @Test
    fun aTouchOnAHiddenButtonOnlyBringsTheButtonsBack() {
        controls.shown = false
        tap("next")
        assertEquals(0, buttonClicks)
        assertEquals(1_000L, controls.lastUsedAt)
        controls.shown = true
        tap("next")
        assertEquals(1, buttonClicks)
        assertEquals(0, listClicks)
    }

    private fun moveMouse(by: Offset, at: Long) {
        time = at
        rule.onNodeWithTag("player").performMouseInput { moveBy(by) }
        rule.waitForIdle()
    }

    @Test
    fun movingTheMouseKeepsTheButtonsWithoutRecordingEveryStep() {
        rule.onNodeWithTag("player").performMouseInput { moveTo(center) }
        moveMouse(Offset(5f, 0f), at = 1_000L)
        assertEquals(1_000L, controls.lastUsedAt)
        moveMouse(Offset(5f, 0f), at = 1_200L)
        assertEquals(1_000L, controls.lastUsedAt)
        moveMouse(Offset(5f, 0f), at = 1_600L)
        assertEquals(1_600L, controls.lastUsedAt)
    }

    /** 歌词滚动时鼠标下面的内容变了，系统会按原来的位置再报一次 */
    @Test
    fun aMouseThatRestsLetsTheButtonsGoAway() {
        rule.onNodeWithTag("player").performMouseInput { moveTo(center) }
        moveMouse(Offset(5f, 0f), at = 1_000L)
        controls.shown = false
        moveMouse(Offset.Zero, at = 9_000L)
        assertEquals(1_000L, controls.lastUsedAt)
    }
}
