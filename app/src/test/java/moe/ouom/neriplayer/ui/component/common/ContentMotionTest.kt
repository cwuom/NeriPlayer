package moe.ouom.neriplayer.ui.component.common

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ContentMotionTest {
    @get:Rule val rule = createComposeRule()

    private var song by mutableStateOf("a")

    /** 时钟停着时，测试里改的值要先交给界面，下一帧才会重画 */
    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
    }

    private fun top() = rule.onNodeWithTag("title").getUnclippedBoundsInRoot().top

    @Test
    fun `new content settles in and the first one just stands there`() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Box(Modifier.settleOnChange(song)) { Box(Modifier.size(10.dp).testTag("title")) } }
        rule.mainClock.advanceTimeByFrame()
        assertEquals(0.dp, top())
        listOf("b", "a").forEach {
            song = it
            frames(2)
            assertTrue(it, top() > 4.dp)
            rule.mainClock.advanceTimeBy(1_000)
            assertEquals(it, 0f, top().value, 0.1f)
        }
    }

    /** 连着切歌时接着现在的样子走，字不会每按一下就从头闪一次 */
    @Test
    fun `changing again before it settled goes on from where it is`() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Box(Modifier.settleOnChange(song)) { Box(Modifier.size(10.dp).testTag("title")) } }
        rule.mainClock.advanceTimeByFrame()
        song = "b"
        frames(5)
        val halfway = top()
        assertTrue("$halfway", halfway > 1.dp && halfway < 9.dp)
        song = "c"
        frames(1)
        assertTrue("$halfway -> ${top()}", top() <= halfway + 0.5.dp)
    }

    /** 歌词还在读的那一会儿不写“暂无歌词”，换一首歌重新等 */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a late notice stays invisible for a while and waits again for the next song`() {
        lateinit var view: View
        rule.mainClock.autoAdvance = false
        rule.setContent {
            view = LocalView.current
            Box(Modifier.background(Color.White).appearLate(song)) { Box(Modifier.size(20.dp).background(Color.Red)) }
        }
        fun visible(): Boolean = rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            bitmap.getPixel(5, 5) == android.graphics.Color.RED
        }
        listOf("a", "b").forEach {
            song = it
            frames(3)
            rule.mainClock.advanceTimeBy(900)
            assertFalse(it, visible())
            rule.mainClock.advanceTimeBy(900)
            assertTrue(it, visible())
        }
    }

    @Test
    fun `an icon on its way out is no longer read aloud`() {
        var playing by mutableStateOf(false)
        rule.mainClock.autoAdvance = false
        rule.setContent { MorphIcon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, 24.dp, if (playing) "Pause" else "Play") }
        rule.mainClock.advanceTimeByFrame()
        playing = true
        frames(2)
        rule.onAllNodesWithContentDescription("Play").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Pause").assertCountEquals(1)
    }

    /** 同一首歌只是换了张更清楚的图时不该再闪一次 */
    @Test
    fun `a cover only fades when its song changes`() {
        var cover by mutableStateOf("a" to 1)
        rule.mainClock.autoAdvance = false
        rule.setContent { CoverSwap(cover, key = { it.first }) { Text("${it.first}${it.second}") } }
        rule.mainClock.advanceTimeByFrame()
        cover = "a" to 2
        frames(2)
        rule.onAllNodesWithText("a1").assertCountEquals(0)
        cover = "b" to 1
        frames(3)
        rule.onAllNodesWithText("a2").assertCountEquals(1)
        rule.onAllNodesWithText("b1").assertCountEquals(1)
        rule.mainClock.advanceTimeBy(2_000)
        rule.onAllNodesWithText("a2").assertCountEquals(0)
    }
}
