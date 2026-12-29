package moe.ouom.neriplayer.ui.banner

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class ManagedLibraryProcessingBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var processed by mutableIntStateOf(2)
    private val collapseRequests = ArrayList<Boolean>()
    private var expansions = 0
    private var pageClicks = 0

    @Test
    fun `a slow push upwards hides the notice once`() {
        showBanner(interactive = true)
        // 单步远小于阈值，只有累计距离才能收起；短推一下不算
        composeRule.onNodeWithTag("banner").performTouchInput { drag(center, step = (-4).dp, steps = 5) }
        composeRule.runOnIdle { assertEquals(emptyList<Boolean>(), collapseRequests) }

        composeRule.onNodeWithTag("banner").performTouchInput { drag(center, step = (-4).dp, steps = 20) }
        composeRule.runOnIdle { assertEquals(listOf(true), collapseRequests) }
    }

    @Test
    fun `the arrow hides the notice`() {
        showBanner(interactive = true)
        collapseButton().performClick()
        composeRule.runOnIdle { assertEquals(listOf(true), collapseRequests) }
    }

    @Test
    fun `a notice that is already leaving reacts to nothing`() {
        showBanner(interactive = false)
        collapseButton().assertIsNotEnabled()
        composeRule.onNodeWithTag("banner").performTouchInput { drag(center, step = (-4).dp, steps = 20) }
        composeRule.runOnIdle { assertEquals(emptyList<Boolean>(), collapseRequests) }
    }

    @Test
    fun `the progress bar glides to the next count instead of jumping`() {
        showBanner(interactive = true)
        assertEquals(0.2f, shownProgress(), 0.001f)

        composeRule.mainClock.autoAdvance = false
        processed = 8
        advance(110)
        val onTheWay = shownProgress()
        assertTrue("shown $onTheWay", onTheWay > 0.21f && onTheWay < 0.79f)
        advance(320)
        assertEquals(0.8f, shownProgress(), 0.001f)
    }

    @Test
    fun `pulling down from the top edge brings the notice back without pressing the page`() {
        showPageUnderHiddenNotice()
        composeRule.onNodeWithTag("page").performTouchInput {
            drag(Offset(centerX, 20.dp.toPx()), step = 8.dp, steps = 6)
        }
        composeRule.runOnIdle {
            assertEquals(1, expansions)
            assertEquals(0, pageClicks)
        }
    }

    @Test
    fun `tapping the top edge or pulling further down leaves the notice hidden`() {
        showPageUnderHiddenNotice()
        composeRule.onNodeWithTag("page").performTouchInput { click(Offset(centerX, 20.dp.toPx())) }
        composeRule.runOnIdle {
            assertEquals(0, expansions)
            assertEquals("the tap belongs to the page", 1, pageClicks)
        }

        composeRule.onNodeWithTag("page").performTouchInput {
            drag(Offset(centerX, 120.dp.toPx()), step = 8.dp, steps = 6)
        }
        composeRule.runOnIdle { assertEquals(0, expansions) }
    }

    private fun TouchInjectionScope.drag(from: Offset, step: Dp, steps: Int) {
        down(from)
        repeat(steps) { moveBy(Offset(0f, step.toPx())) }
        up()
    }

    private fun showBanner(interactive: Boolean) {
        composeRule.setContent {
            MaterialTheme {
                ManagedLibraryProcessingBanner(
                    state = ManagedLibraryProcessingState.Running(
                        operationId = "upgrade",
                        reason = ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE,
                        phase = ManagedLibraryProcessingPhase.UPGRADING_DATABASE,
                        processed = processed,
                        total = 10
                    ),
                    migrationProgress = null,
                    onCollapsedChange = collapseRequests::add,
                    modifier = Modifier.testTag("banner"),
                    interactive = interactive
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun showPageUnderHiddenNotice() {
        composeRule.setContent {
            val (edgePx, thresholdPx) = with(LocalDensity.current) {
                MANAGED_LIBRARY_PROCESSING_REVEAL_EDGE.toPx() to MANAGED_LIBRARY_PROCESSING_DRAG_THRESHOLD.toPx()
            }
            Box(
                Modifier.fillMaxSize().testTag("page").managedProcessingRevealGesture(
                    collapsed = true,
                    edgePx = edgePx,
                    thresholdPx = thresholdPx,
                    onExpand = { expansions++ }
                )
            ) {
                Box(Modifier.fillMaxSize().clickable { pageClicks++ })
            }
        }
    }

    private fun shownProgress() = composeRule
        .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun collapseButton() =
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_collapse))

    private fun advance(milliseconds: Long) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(milliseconds)
        composeRule.waitForIdle()
    }

    private fun text(@StringRes id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)
}
