package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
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

    private fun setIndicator(
        immediate: Boolean = false,
        modifier: Modifier = Modifier,
        iconSize: Dp = 24.dp,
        progressIndicatorSize: Dp = 24.dp
    ) {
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
                modifier = modifier.testTag(SLOT_TAG),
                isAudioRouteMuted = isMuted,
                restoreVolumeContentDescription = "Restore volume",
                progressIndicatorSize = progressIndicatorSize,
                iconSize = iconSize
            )
        }
    }

    /** 正在播放页和歌词页把字形尺寸作为固定槽位传进来, 等待圈有自己更小的设计尺寸 */
    private fun setGlyphSlotIndicator(immediate: Boolean) {
        setIndicator(
            immediate = immediate,
            modifier = Modifier.size(GLYPH_SIZE),
            iconSize = GLYPH_SIZE,
            progressIndicatorSize = SPINNER_SIZE
        )
    }

    private fun requestWaiting() {
        composeRule.runOnIdle {
            isWaiting = true
            Snapshot.sendApplyNotifications()
        }
    }

    private fun assertSpinnerKeepsDesignedSizeCentredInSlot() {
        val spinner = composeRule.onNode(waitingSpinner)
            .assertWidthIsEqualTo(SPINNER_SIZE)
            .assertHeightIsEqualTo(SPINNER_SIZE)
            .getUnclippedBoundsInRoot()
        val slot = composeRule.onNodeWithTag(SLOT_TAG).getUnclippedBoundsInRoot()
        val inset = (GLYPH_SIZE - SPINNER_SIZE) / 2
        assertEquals((slot.left + inset).value, spinner.left.value, DP_TOLERANCE)
        assertEquals((slot.top + inset).value, spinner.top.value, DP_TOLERANCE)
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

    @Test
    fun `delayed spinner keeps its designed size centred in a glyph sized slot`() {
        composeRule.mainClock.autoAdvance = false
        setGlyphSlotIndicator(immediate = false)

        requestWaiting()
        composeRule.mainClock.advanceTimeBy(3_000L)

        assertSpinnerKeepsDesignedSizeCentredInSlot()
    }

    @Test
    fun `immediate spinner matches the delayed spinner geometry`() {
        composeRule.mainClock.autoAdvance = false
        setGlyphSlotIndicator(immediate = true)

        requestWaiting()
        composeRule.mainClock.advanceTimeBy(500L)

        assertSpinnerKeepsDesignedSizeCentredInSlot()
    }

    @Test
    fun `spinner stays centred while the control shrinks from the glyph size`() {
        composeRule.mainClock.autoAdvance = false
        setIndicator(iconSize = GLYPH_SIZE, progressIndicatorSize = SPINNER_SIZE)

        requestWaiting()
        composeRule.mainClock.advanceTimeBy(900L)

        val shrinkingSlotWidthPx = with(composeRule.density) { (SPINNER_SIZE + 8.dp).toPx() }
        var sampledWhileShrinking = false
        repeat(60) {
            composeRule.mainClock.advanceTimeByFrame()
            val spinner = composeRule.onAllNodes(waitingSpinner).fetchSemanticsNodes().singleOrNull()
                ?: return@repeat
            val slot = composeRule.onNodeWithTag(SLOT_TAG).fetchSemanticsNode().boundsInRoot
            // 入场缩放以中心为原点, 把布局中心映射到根节点后比较, 缩到 0 时也不会丢样本
            val spinnerCentre = spinner.layoutInfo.coordinates.let {
                it.localToRoot(Offset(it.size.width / 2f, it.size.height / 2f))
            }
            assertEquals(slot.center.x, spinnerCentre.x, PX_TOLERANCE)
            assertEquals(slot.center.y, spinnerCentre.y, PX_TOLERANCE)
            if (slot.width > shrinkingSlotWidthPx) sampledWhileShrinking = true
        }
        assertTrue("the size transition must be sampled before it settles", sampledWhileShrinking)
    }

    @Test
    fun `play pause swap keeps the indicator footprint`() {
        composeRule.mainClock.autoAdvance = false
        setIndicator()
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnIdle {
            isPlaying = true
            Snapshot.sendApplyNotifications()
        }
        repeat(30) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag(SLOT_TAG)
                .assertWidthIsEqualTo(24.dp)
                .assertHeightIsEqualTo(24.dp)
        }
        composeRule.onNodeWithContentDescription("Pause").assertExists()
    }

    private companion object {
        const val SLOT_TAG = "playback-control-slot"
        val GLYPH_SIZE = 40.dp
        val SPINNER_SIZE = 20.dp
        const val DP_TOLERANCE = 0.5f
        const val PX_TOLERANCE = 1.5f
    }
}
