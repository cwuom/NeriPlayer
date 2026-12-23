package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoverDragTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val mod = GestureFixture()
    private var songKey by mutableStateOf("a")

    private fun show() = composeRule.setContent {
        CompositionLocalProvider(LocalModGestures provides mod.gestures(GestureArea.Cover to GestureKind.Drag)) {
            Box(Modifier.size(300.dp).testTag("frame")) {
                Box(Modifier.fillMaxSize().modCoverDrag(songKey).testTag("cover"))
            }
        }
    }

    private fun touch(action: TouchInjectionScope.() -> Unit) = composeRule.onNodeWithTag("frame").performTouchInput(action)

    /** 封面离开原位多远。整张移出去以后看不见，边界就量不到了 */
    private fun shift(): Float = composeRule.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.x

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()
    }

    @Test
    fun `the cover follows the finger and says which way it went`() {
        show()
        touch {
            down(center)
            moveBy(Offset(-80f, 0f))
            moveBy(Offset(-60f, 0f))
        }
        composeRule.waitForIdle()
        assertTrue("moved by ${shift()}", shift() < -60f)
        assertTrue("nothing is said on the way", mod.told.isEmpty())
        touch {
            advanceEventTime(300L)
            up()
        }
        assertEquals(listOf("cover.drag next"), mod.told)
        settle()
        assertEquals("a mod that keeps the song gets the cover back", 0f, shift(), 0.5f)

        touch { swipe(center, center + Offset(200f, 0f), durationMillis = 1_000) }
        songKey = "b"
        settle()
        assertEquals(listOf("cover.drag next", "cover.drag previous"), mod.told)
        assertEquals(0f, shift(), 0.5f)
    }

    @Test
    fun `a short drag springs back`() {
        show()
        touch { swipe(center, center + Offset(-60f, 0f), durationMillis = 1_000) }
        settle()
        assertTrue(mod.told.isEmpty())
        assertEquals(0f, shift(), 0.5f)
    }

    @Test
    fun `a drag that was taken away changes nothing however far it went`() {
        show()
        touch {
            down(center)
            repeat(3) { moveBy(Offset(-60f, 0f)) }
        }
        composeRule.waitForIdle()
        assertTrue("moved by ${shift()}", shift() < -100f)
        touch { cancel() }
        settle()
        assertTrue(mod.told.isEmpty())
        assertEquals(0f, shift(), 0.5f)
    }

    @Test
    fun `there is nothing to drag to without a song on that side`() {
        mod.canStep = false
        show()
        touch {
            down(center)
            repeat(4) { moveBy(Offset(-50f, 0f)) }
        }
        composeRule.waitForIdle()
        assertTrue("it holds back: ${shift()}", shift() in -60f..-10f)
        touch {
            advanceEventTime(300L)
            up()
        }
        settle()
        assertTrue(mod.told.isEmpty())
        assertEquals(0f, shift(), 0.5f)
    }

    @Test
    fun `the cover fades on the way out`() {
        assertEquals(1f, coverDragAlpha(0f, 300f), 0f)
        assertEquals(1f, coverDragAlpha(50f, 0f), 0f)
        assertEquals(coverDragAlpha(-150f, 300f), coverDragAlpha(150f, 300f), 0f)
        assertTrue(coverDragAlpha(300f, 300f) < 0.2f)
        assertEquals(0f, coverDragAlpha(900f, 300f), 0f)
    }
}
