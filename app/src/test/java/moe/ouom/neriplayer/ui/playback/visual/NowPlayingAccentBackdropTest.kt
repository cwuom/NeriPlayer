package moe.ouom.neriplayer.ui.playback.visual

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h480dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingAccentBackdropTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `the backdrop keeps drawing intermediate colors without recomposing on every frame`() {
        val previous = Recomposer.runningRecomposers.value
        var dark by mutableStateOf(false)
        lateinit var host: View
        composeRule.setContent {
            host = LocalView.current
            NowPlayingAccentBackdrop(
                request = backdropAccentRequest(null, null, dark, 0, true),
                modifier = Modifier.fillMaxSize()
            )
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        val recomposer = composeRule.runOnIdle {
            val running = Recomposer.runningRecomposers.value
            (running - previous).singleOrNull() ?: running.single()
        }

        val start = centerRed(host)
        composeRule.runOnIdle { dark = true }
        // 主题提交本身需要重组，等画面已经连续变色再观察动画帧
        val deadline = composeRule.mainClock.currentTime + 240L
        val samples = mutableSetOf<Int>()
        while (samples.size < 3 && composeRule.mainClock.currentTime < deadline) {
            composeRule.mainClock.advanceTimeByFrame()
            samples += centerRed(host)
        }
        assertEquals(3, samples.size)
        val count = recomposer.changeCount
        val frames = List(10) {
            composeRule.mainClock.advanceTimeByFrame()
            centerRed(host)
        }
        val changes = recomposer.changeCount - count
        composeRule.mainClock.advanceTimeBy(400L)
        val end = centerRed(host)
        assertTrue(start > end)
        assertTrue(frames.distinct().size >= 5)
        assertTrue(frames.all { it in (end + 1) until start })
        assertEquals(0L, changes)
    }

    private fun centerRed(host: View): Int = composeRule.runOnIdle {
        val frame = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        try {
            host.draw(Canvas(frame))
            Color.red(frame.getPixel(frame.width / 2, frame.height / 2))
        } finally {
            frame.recycle()
        }
    }
}
