package moe.ouom.neriplayer.ui.component.playback

import android.app.Application
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                    actions = SleepTimerActions(
                        onStartCountdown = { calls += "start $it" },
                        onStopAfterSong = { calls += "song" },
                        onStopAfterPlaylist = { calls += "list" },
                        onCancelTimer = { calls += "cancel" }
                    )
                )
            }
        }
    }

    private val running = SleepTimerState(true, SleepTimerMode.COUNTDOWN, remainingMillis = 754_000L, totalMillis = 1_200_000L)

    /** 整个面板跑一遍：按下 [button] 后定时器真的会变，看面板是不是一路往下收完才消失。 */
    private fun assertClosesSmoothly(before: SleepTimerState, after: SleepTimerState, button: Int) {
        var timer by mutableStateOf(before)
        var open by mutableStateOf(true)
        val change = { timer = after }
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                if (open) SleepTimerSheet(timer, "12:34", false, {}, SleepTimerActions({ change() }, change, change, change)) { open = false }
            }
        }
        rule.waitForIdle()
        val title = text(CoreCommonR.string.sleep_timer_title)
        val height = title.fetchSemanticsNode().root!!.semanticsOwner.rootSemanticsNode.size.height
        rule.mainClock.autoAdvance = false
        text(button).performClick()
        val tops = mutableListOf<Float>()
        while (open && tops.size < 200) {
            tops += title.fetchSemanticsNode().positionOnScreen.y
            rule.mainClock.advanceTimeByFrame()
        }
        assertFalse("面板没有收掉：$tops", open)
        val steps = tops.zipWithNext { first, second -> second - first }.dropWhile { it == 0f }
        assertTrue("往回弹了：$tops", steps.all { it >= 0f })
        // 收到底以后还会停一两帧才移除，途中不能停
        val moving = steps.dropLastWhile { it < 1f }
        assertTrue("半路停住了：$tops", moving.none { it == 0f })
        assertTrue("还没收完就消失了：$tops", tops.last() > height * 0.9f)
    }

    @Test
    fun `starting a countdown closes the sheet in one movement`() =
        assertClosesSmoothly(SleepTimerState(), running, CoreCommonR.string.sleep_timer_start_countdown)

    @Test
    fun `stopping after the song closes the sheet in one movement`() = assertClosesSmoothly(
        SleepTimerState(), SleepTimerState(true, SleepTimerMode.FINISH_CURRENT), CoreCommonR.string.sleep_timer_finish_current
    )

    @Test
    fun `cancelling closes the sheet in one movement`() =
        assertClosesSmoothly(running, SleepTimerState(), CoreCommonR.string.sleep_timer_cancel)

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
    fun `a throw glides on without stops and ends on a whole minute`() {
        lateinit var state: MinuteRulerState
        rule.setContent {
            state = rememberMinuteRulerState(30)
            MinuteRuler(state, "")
        }
        rule.mainClock.autoAdvance = false
        ruler().performTouchInput { swipeLeft(startX = centerX + 80f, endX = centerX - 80f, durationMillis = 80) }
        val steps = generateSequence {
            val before = state.list.position()
            rule.mainClock.advanceTimeByFrame()
            state.list.position() - before
        }.take(400).toList().dropWhile { it == 0 }.dropLastWhile { it == 0 }

        assertTrue("$steps", steps.size > 20)
        // 只会越滑越慢，最后不会再往前弹或往回拉
        assertTrue("$steps", steps.drop(2).zipWithNext().all { (first, second) -> second in 0..first + 1 })
        assertEquals(0, state.list.firstVisibleItemScrollOffset)
        assertTrue("${state.minutes}", state.minutes > 40)
    }

    private fun LazyListState.position() = firstVisibleItemIndex * 10 + firstVisibleItemScrollOffset

    @Test
    fun `every ten minutes is felt even when the ruler moves several minutes at once`() {
        fun heavy(from: Int, to: Int) = rulerHaptic(from, to) == HapticFeedbackEffect.Heavy
        assertTrue(heavy(29, 30) && heavy(31, 30) && heavy(27, 33) && heavy(33, 27) && heavy(8, 41))
        assertFalse(heavy(30, 31) || heavy(30, 29) || heavy(21, 29) || heavy(39, 31) || heavy(1, 2))
    }

    @Test
    fun `the glide can be aimed at an exact distance in both directions`() {
        val decay = splineBasedDecay<Float>(Density(3f))
        listOf(31f, -270f, 1_800f, -5_010f).forEach { distance ->
            assertEquals(distance, decay.calculateTargetValue(0f, decay.velocityToTravel(distance)), 0.5f)
        }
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
