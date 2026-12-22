package moe.ouom.neriplayer.ui.component.playback

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h900dp")
class SleepTimerSheetTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()
    private val finishSong = mutableStateOf(false)

    private fun show(state: SleepTimerState) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                SleepTimerContent(
                    state = state,
                    remaining = "12:34",
                    finishSong = finishSong.value,
                    onFinishSongChange = { finishSong.value = it },
                    onStartCountdown = { calls += "start $it" },
                    onStopAfterSong = { calls += "song" },
                    onStopAfterPlaylist = { calls += "list" },
                    onCancelTimer = { calls += "cancel" }
                )
            }
        }
    }

    private fun text(label: Int) = rule.onNodeWithText(context.getString(label))
    private fun minutes(count: Int) = context.resources.getQuantityString(AppR.plurals.sleep_timer_minutes, count, count)
    private fun ruler() = rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_countdown))
    private fun start() {
        text(CoreCommonR.string.sleep_timer_start_countdown).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `an idle timer starts with the minutes under the pointer`() {
        show(SleepTimerState())
        text(CoreCommonR.string.sleep_timer_cancel).assertDoesNotExist()
        start()
        rule.onNodeWithContentDescription(minutes(45)).performClick().assertIsSelected()
        start()
        ruler().performSemanticsAction(SemanticsActions.SetProgress) { it(52f) }
        rule.onNodeWithText(minutes(52)).assertExists()
        start()
        ruler().performSemanticsAction(SemanticsActions.SetProgress) { it(900f) }
        start()
        assertEquals(listOf("start 30", "start 45", "start 52", "start $RulerMaxMinutes"), calls)
    }

    @Test
    fun `dragging the ruler to the left picks a longer time and stops on a whole minute`() {
        show(SleepTimerState())
        ruler().performTouchInput { swipeLeft(startX = centerX + 60f, endX = centerX - 60f, durationMillis = 600) }
        start()
        assertTrue(calls.single(), calls.single().removePrefix("start ").toInt() in 31..RulerMaxMinutes)
    }

    @Test
    fun `stopping by song starts at once and the end rule is saved from here`() {
        show(SleepTimerState())
        text(CoreCommonR.string.sleep_timer_finish_current).performScrollTo().performClick()
        text(CoreCommonR.string.sleep_timer_finish_playlist).performScrollTo().performClick()
        assertEquals(listOf("song", "list"), calls)
        rule.onNode(isToggleable()).performScrollTo().assertIsOff().performClick()
        rule.runOnIdle { assertTrue(finishSong.value) }
    }

    @Test
    fun `a running countdown shows what is left and can be changed or cancelled`() {
        show(SleepTimerState(true, SleepTimerMode.COUNTDOWN, remainingMillis = 754_000L, totalMillis = 1_200_000L))
        rule.onNodeWithText("12:34").assertExists()
        text(CoreCommonR.string.sleep_timer_cancel).performClick()
        text(CoreCommonR.string.sleep_timer_change).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("12:34").assertDoesNotExist()
        start()
        assertEquals("应从原来设定的时长开始改", listOf("cancel", "start 20"), calls)
    }

    @Test
    fun `a timer that waits for a song names the rule instead of a time`() {
        show(SleepTimerState(isActive = true, mode = SleepTimerMode.FINISH_PLAYLIST))
        rule.onNodeWithText("12:34").assertDoesNotExist()
        text(CoreCommonR.string.sleep_timer_finish_playlist).assertExists()
        text(CoreCommonR.string.sleep_timer_change).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_running), useUnmergedTree = true)
            .assertExists()
    }
}
