package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.lyrics.offset.MAX_LYRIC_DEFAULT_OFFSET_MS
import moe.ouom.neriplayer.lyrics.offset.MIN_LYRIC_DEFAULT_OFFSET_MS
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricOffsetRulerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val offset = LyricBehaviorSheetState(0L)
    private val commits = ArrayList<Long>()
    private lateinit var view: View

    @Test
    fun `dragging the scale left shows the lyrics earlier and stops on a mark`() {
        showControls()
        ruler().performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(-5f, 0f), delayMillis = 40) }
            // 停一下再松手，没有惯性
            repeat(5) { moveBy(Offset.Zero, delayMillis = 60) }
            up()
        }
        composeRule.waitForIdle()

        val stopped = offset.currentOffset
        assertTrue("$stopped", stopped in 400L..600L)
        assertEquals(0L, stopped % 50)
        assertEquals(listOf(stopped), commits)
        composeRule.onNodeWithText(formatLyricOffset(stopped)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.lyrics_offset_ahead)).assertIsDisplayed()
    }

    @Test
    fun `a flick keeps going after the finger has left`() {
        showControls()
        ruler().performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(12f, 0f), delayMillis = 10) }
            up()
        }
        composeRule.waitForIdle()

        assertTrue("${offset.currentOffset}", offset.currentOffset < -600L)
        assertEquals(0L, offset.currentOffset % 50)
        assertEquals(listOf(offset.currentOffset), commits)
        composeRule.onNodeWithText(text(CoreCommonR.string.lyrics_offset_behind)).assertIsDisplayed()
    }

    @Test
    fun `tapping a mark selects it and reset goes back to zero`() {
        showControls()
        composeRule.onNodeWithText(text(CoreCommonR.string.lyrics_offset_hint)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_reset)).assertDoesNotExist()

        ruler().performTouchInput { down(center + Offset(45f, 0f)); up() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("+250 ms").assertIsDisplayed()

        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_reset)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("0 ms").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_reset)).assertDoesNotExist()
        assertEquals(listOf(250L, 0L), commits)
    }

    @Test
    fun `screen readers hear the value and cannot leave the range`() {
        showControls()
        ruler().performSemanticsAction(SemanticsActions.SetProgress) { it(99_999f) }
        composeRule.waitForIdle()

        assertEquals(MAX_LYRIC_DEFAULT_OFFSET_MS, offset.currentOffset)
        assertEquals("+5000 ms", ruler().fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @Test
    fun `an offset outside the usual range can be left and reached again`() {
        val saved = MIN_LYRIC_DEFAULT_OFFSET_MS - 1_000
        val state = LyricBehaviorSheetState(saved)
        val ruler = LyricOffsetRulerState(state)
        lateinit var scope: CoroutineScope
        composeRule.setContent { scope = rememberCoroutineScope() }

        ruler.drag(2_000f)
        assertEquals(saved + 2_000, state.currentOffset)
        ruler.drag(-9_000f)
        assertEquals(saved, state.currentOffset)
        composeRule.runOnIdle { scope.launch { ruler.release(20f) } }
        composeRule.waitForIdle()
        assertEquals(saved, state.currentOffset)
        assertEquals(saved.toFloat(), ruler.positionMs, 0.5f)
    }

    @Test
    fun `touching the scale catches it while it is still gliding`() {
        showControls()
        composeRule.mainClock.autoAdvance = false
        ruler().performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(-12f, 0f), delayMillis = 10) }
            up()
        }
        composeRule.mainClock.advanceTimeBy(150)
        val caught = offset.currentOffset
        assertTrue(commits.isEmpty())

        ruler().performTouchInput {
            down(center)
            moveBy(Offset(-30f, 0f), delayMillis = 100)
            repeat(5) { moveBy(Offset.Zero, delayMillis = 60) }
            up()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue("$caught -> ${offset.currentOffset}", offset.currentOffset - caught in 0L..300L)
        assertEquals(listOf(offset.currentOffset), commits)
    }

    @Test
    fun `reset while the scale is gliding stays at zero`() {
        showControls()
        composeRule.mainClock.autoAdvance = false
        ruler().performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(-12f, 0f), delayMillis = 10) }
            up()
        }
        composeRule.mainClock.advanceTimeBy(150)
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_reset)).performClick()
        assertEquals(0L, offset.currentOffset)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(0L, offset.currentOffset)
        assertEquals(listOf(0L), commits)
    }

    @Test
    fun `fast passes do not buzz but zero is always felt`() {
        var time = 0L
        val felt = ArrayList<HapticFeedbackEffect>()
        val haptics = LyricOffsetHaptics(last = 100L, now = { time }) { felt += it }

        haptics.onOffset(100L)
        assertTrue(felt.isEmpty())
        haptics.onOffset(150L)
        time += 10
        haptics.onOffset(200L)
        assertEquals(listOf(HapticFeedbackEffect.Tick), felt)
        time += 1
        haptics.onOffset(0L)
        assertEquals(listOf(HapticFeedbackEffect.Tick, HapticFeedbackEffect.Click), felt)
        time += 40
        haptics.onOffset(-50L)
        assertEquals(3, felt.size)
    }

    @Test
    fun `the way from zero to the needle is drawn in the accent color`() {
        showControls()
        assertEquals(listOf(false, false), listOf(-1, 1).map(::markIsAccented))

        ruler().performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        composeRule.waitForIdle()
        assertEquals(listOf(true, false), listOf(-1, 1).map(::markIsAccented))

        ruler().performSemanticsAction(SemanticsActions.SetProgress) { it(-150f) }
        composeRule.waitForIdle()
        assertEquals(listOf(false, true), listOf(-1, 1).map(::markIsAccented))
    }

    @Test
    fun `marks between zero and the needle are highlighted on both sides`() {
        assertEquals(listOf(1L, 2L), (-4L..4L).filter { isBetweenZeroAnd(2.4f, it) })
        assertEquals(listOf(-3L, -2L, -1L), (-4L..4L).filter { isBetweenZeroAnd(-3f, it) })
        assertFalse(isBetweenZeroAnd(0f, 0L))
        assertEquals(listOf("+", "\u2212", ""), listOf(50L, -50L, 0L).map(::lyricOffsetSign))
    }

    /** 指针左边或右边第几格的颜色，一格 9 像素；强调色偏橙，普通刻度是灰的 */
    private fun markIsAccented(steps: Int): Boolean {
        val bounds = ruler().fetchSemanticsNode().boundsInRoot
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        composeRule.runOnIdle { view.draw(Canvas(bitmap)) }
        val pixel = bitmap.getPixel((bounds.center.x + steps * 9).toInt(), bounds.center.y.toInt())
        assertTrue("no mark: ${Integer.toHexString(pixel)}", Color.red(pixel) > 60)
        return Color.red(pixel) - Color.blue(pixel) > 60
    }

    private fun ruler() = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))

    private fun showControls() {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = true, dynamicColor = false, seedColorHex = "885522",
                uiStyle = UiStyle.Clean, animateColors = false
            ) {
                view = LocalView.current
                LyricOffsetControls(offset, onCommit = { commits += offset.currentOffset })
            }
        }
    }

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)
}
