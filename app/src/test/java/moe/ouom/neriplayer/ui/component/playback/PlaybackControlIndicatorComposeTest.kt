package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackControlIndicatorComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val waitingSpinner = hasStateDescription("Waiting")

    private var isPlaying by mutableStateOf(false)
    private var isWaiting by mutableStateOf(false)
    private var isMuted by mutableStateOf(false)
    private var renderedWaiting = false

    private fun setIndicator(immediate: Boolean = false) {
        composeRule.setContent {
            val waiting = isWaiting
            SideEffect { renderedWaiting = waiting }
            PlaybackControlIndicator(
                isPlaying = isPlaying,
                isPlaybackWaiting = waiting,
                immediateWaiting = immediate,
                playContentDescription = "Play",
                pauseContentDescription = "Pause",
                waitingContentDescription = "Waiting",
                isAudioRouteMuted = isMuted,
                restoreVolumeContentDescription = "Restore volume"
            )
        }
    }

    @Test
    fun `indicator follows play pause and muted route states`() {
        setIndicator()
        composeRule.onNodeWithContentDescription("Play").assertExists()

        composeRule.runOnIdle { isPlaying = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Pause").assertExists()
        composeRule.onNodeWithContentDescription("Play").assertDoesNotExist()

        composeRule.runOnIdle { isMuted = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Restore volume").assertExists()
    }

    @Test
    fun `waiting spinner appears only after the buffering grace delay`() {
        composeRule.mainClock.autoAdvance = false
        setIndicator()

        composeRule.runOnIdle { isWaiting = true }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.onNodeWithContentDescription("Play").assertExists()
        composeRule.onNode(waitingSpinner).assertDoesNotExist()

        composeRule.mainClock.advanceTimeBy(1_500L)
        composeRule.onNode(waitingSpinner).assertExists()

        composeRule.runOnIdle { isWaiting = false }
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.onNode(waitingSpinner).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Play").assertExists()
    }

    @Test
    fun `short buffering never shows the spinner`() {
        composeRule.mainClock.autoAdvance = false
        setIndicator()

        composeRule.runOnIdle { isWaiting = true }
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.runOnIdle { isWaiting = false }
        composeRule.mainClock.advanceTimeBy(2_000L)

        composeRule.onNode(waitingSpinner).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Play").assertExists()
    }

    @Test
    fun `a local room play request shows feedback within the first hundred milliseconds`() {
        composeRule.mainClock.autoAdvance = false
        setIndicator(immediate = true)

        composeRule.runOnIdle {
            isWaiting = true
            Snapshot.sendApplyNotifications()
        }
        repeat(4) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }

        assertTrue("the request must reach the same composition that renders the indicator", renderedWaiting)
        composeRule.onNode(waitingSpinner).assertExists(composeRule.onRoot(useUnmergedTree = true).printToString())
        composeRule.runOnIdle {
            isWaiting = false
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.onNode(waitingSpinner).assertDoesNotExist()
    }
}
