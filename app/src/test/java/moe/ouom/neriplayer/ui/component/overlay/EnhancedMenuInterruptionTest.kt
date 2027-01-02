package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 菜单展开到一半又被关掉，应当接着当前的样子淡出，不能先消失一帧再整个冒出来 */
@RunWith(AndroidJUnit4::class)
class EnhancedMenuInterruptionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var expanded by mutableStateOf(false)
    private var cardsCreated = 0

    @Test
    fun `closing a menu in any frame of its opening never brings it back`() {
        (1..12).forEach { framesBeforeClosing ->
            showClosedMenu()
            expanded = true
            advanceFrames(framesBeforeClosing)

            expanded = false
            val shown = List(FRAMES_TO_SETTLE) { advanceFrames(1); menuIsShown() }

            val message = "closed after $framesBeforeClosing frames: $shown"
            assertFalse(message, shown.last())
            assertFalse("$message came back", shown.zipWithNext().any { (before, after) -> !before && after })
            // 第一帧就关闭时卡片还没建出来
            assertTrue("$message, $cardsCreated cards", cardsCreated <= 1)
        }
    }

    @Test
    fun `a card interrupted while opening stays until its fade is over`() {
        showClosedMenu()
        expanded = true
        advanceFrames(6)
        assertTrue(menuIsShown())

        expanded = false
        repeat(5) { frame ->
            advanceFrames(1)
            assertTrue("gone in frame $frame of the fade", menuIsShown())
        }
        advanceFrames(FRAMES_TO_SETTLE)
        assertFalse(menuIsShown())
    }

    @Test
    fun `opening again during the fade keeps the card`() {
        showClosedMenu()
        expanded = true
        advanceFrames(6)
        expanded = false
        advanceFrames(4)

        expanded = true
        repeat(FRAMES_TO_SETTLE) { frame ->
            advanceFrames(1)
            assertTrue("gone in frame $frame after opening again", menuIsShown())
        }
        assertEquals(1, cardsCreated)
    }

    @Test
    fun `a fully opened menu still closes and can be opened again`() {
        showClosedMenu()
        repeat(2) { round ->
            expanded = true
            advanceFrames(FRAMES_TO_SETTLE)
            assertTrue(menuIsShown())

            expanded = false
            advanceFrames(FRAMES_TO_SETTLE)
            assertFalse(menuIsShown())
            assertEquals(round + 1, cardsCreated)
        }
    }

    private var contentSet = false

    private fun showClosedMenu() {
        composeRule.mainClock.autoAdvance = false
        expanded = false
        if (!contentSet) {
            contentSet = true
            composeRule.setContent {
                Box(Modifier.size(48.dp)) {
                    EnhancedDropdownMenu(expanded, { expanded = false }, Modifier, DpOffset.Zero, frosted = false) {
                        remember { ++cardsCreated }
                        Text(ROW)
                    }
                }
            }
        }
        advanceFrames(FRAMES_TO_SETTLE)
        assertFalse(menuIsShown())
        cardsCreated = 0
    }

    private fun advanceFrames(count: Int) = repeat(count) {
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
    }

    private fun menuIsShown() = composeRule.onAllNodesWithText(ROW).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val ROW = "接下来播放"
        // 展开的弹簧和收起的淡出都在一秒内结束
        const val FRAMES_TO_SETTLE = 120
    }
}
