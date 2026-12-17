package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import android.graphics.Color as AndroidColor

/** 逐帧渲染真实的按钮，用图标最亮处的亮度代表透明度 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KaraokeToolbarButtonPulseTest {
    private val motion = object : MotionDurationScale {
        override var scaleFactor = 1f
    }

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>(effectContext = motion)

    private var status by mutableStateOf(KaraokeEngineStatus.ACTIVE)
    private lateinit var buttonBounds: Rect
    private var fullBrightness = 0

    @Before
    fun showActiveButton() {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                KaraokeButtonFace(
                    state = KaraokeUiState(enabled = true, runtime = KaraokeRuntimeStats(status = status)),
                    iconSize = 24.dp,
                    activeColor = Color.White,
                    normalColor = Color.White,
                    modifier = Modifier,
                    enabled = true,
                    onClick = {},
                    onLongClick = {}
                )
            }
        }
        buttonBounds = composeRule.onNodeWithTag("karaokeToolbarButton").fetchSemanticsNode().boundsInRoot
        composeRule.mainClock.autoAdvance = false
        fullBrightness = iconBrightness()
        assertTrue("the icon has to be visible: $fullBrightness", fullBrightness > 200)
    }

    @Test
    fun `finishing the preparation brings the icon back without a jump`() {
        status = KaraokeEngineStatus.PREPARING
        val entering = framesUntil { it < fullBrightness * DIMMED }
        status = KaraokeEngineStatus.ACTIVE
        val leaving = frames(SETTLED_MILLIS)

        assertContinuous(listOf(fullBrightness) + entering + leaving)
        assertEquals(fullBrightness, leaving.last())
    }

    @Test
    fun `preparing again while the icon is coming back stays continuous`() {
        status = KaraokeEngineStatus.PREPARING
        val entering = framesUntil { it < fullBrightness * DIMMED }
        status = KaraokeEngineStatus.ACTIVE
        val leaving = frames(100)
        status = KaraokeEngineStatus.CATCHING_UP
        val again = frames(SETTLED_MILLIS) + framesUntil { it < fullBrightness * DIMMED }

        assertContinuous(listOf(fullBrightness) + entering + leaving + again)
        assertTrue("the icon has to recover before it dims again", fullBrightness in again)
    }

    @Test
    fun `a short wait does not touch the icon`() {
        status = KaraokeEngineStatus.CATCHING_UP
        val waiting = frames(SHORT_WAIT_MILLIS)
        status = KaraokeEngineStatus.ACTIVE
        val after = frames(SETTLED_MILLIS)

        assertEquals(setOf(fullBrightness), (waiting + after).toSet())
    }

    @Test
    fun `without system animations the icon dims once and stays still`() {
        motion.scaleFactor = 0f
        status = KaraokeEngineStatus.PREPARING
        val waiting = frames(SHORT_WAIT_MILLIS)
        framesUntil { it < fullBrightness * DIMMED }
        val preparing = frames(SETTLED_MILLIS)
        status = KaraokeEngineStatus.ACTIVE
        val after = frames(100)

        assertEquals(setOf(fullBrightness), waiting.toSet())
        assertEquals("a still icon must not flash", 1, preparing.toSet().size)
        assertEquals(fullBrightness, after.last())
    }

    private fun assertContinuous(brightness: List<Int>) {
        val largestStep = brightness.zipWithNext { before, after -> abs(after - before) }.max()
        assertTrue(
            "one frame changed the icon by $largestStep of $fullBrightness: $brightness",
            largestStep < fullBrightness * LARGEST_STEP
        )
    }

    private fun framesUntil(reached: (Int) -> Boolean): List<Int> {
        val seen = mutableListOf<Int>()
        while (seen.lastOrNull()?.let(reached) != true) {
            assertTrue("the icon never got there: $seen", seen.size * FRAME_MILLIS < LONGEST_WAIT_MILLIS)
            seen += nextFrame()
        }
        return seen
    }

    private fun frames(millis: Int): List<Int> = List(millis / FRAME_MILLIS) { nextFrame() }

    private fun nextFrame(): Int {
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        return iconBrightness()
    }

    private fun iconBrightness(): Int = composeRule.runOnUiThread {
        val content = composeRule.activity.findViewById<android.view.View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        content.draw(Canvas(bitmap))
        var brightest = 0
        for (x in buttonBounds.left.toInt() until buttonBounds.right.toInt()) {
            for (y in buttonBounds.top.toInt() until buttonBounds.bottom.toInt()) {
                brightest = maxOf(brightest, AndroidColor.red(bitmap.getPixel(x, y)))
            }
        }
        bitmap.recycle()
        brightest
    }

    private companion object {
        const val FRAME_MILLIS = 16
        const val SHORT_WAIT_MILLIS = 600
        const val SETTLED_MILLIS = 600
        const val LONGEST_WAIT_MILLIS = 3_000
        const val DIMMED = 0.6f
        const val LARGEST_STEP = 0.1f
    }
}
