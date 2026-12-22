package moe.ouom.neriplayer.ui.component.control

import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.moreOptionsPanelMaxHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanControlMotionTest {

    @Test
    fun `the indeterminate bar never leaves its track and starts and ends empty`() {
        var longest = 0f
        for (step in 0..200) {
            val segment = indeterminateBarSegment(step / 200f)
            assertTrue(segment.start >= 0f && segment.endInclusive <= 1f)
            longest = maxOf(longest, segment.endInclusive - segment.start)
        }
        assertTrue("bar should visibly stretch", longest > 0.3f)
        assertEquals(0f, indeterminateBarSegment(0f).let { it.endInclusive - it.start }, 0.001f)
        assertTrue(indeterminateBarSegment(1f).let { it.endInclusive - it.start } <= 0.001f)
    }

    @Test
    fun `a pulled page follows the finger up to the gap and then resists`() {
        assertEquals(0f, cleanPullOffset(-0.4f), 0f)
        assertEquals(0.5f, cleanPullOffset(0.5f), 0f)
        assertEquals(1f, cleanPullOffset(1f), 0f)
        assertTrue(cleanPullOffset(2f) in 1.01f..1.5f)
    }

    @Test
    fun `the more panel leaves the cover in view on a phone and fits a landscape one`() {
        assertTrue(moreOptionsPanelMaxHeight(900.dp) in 600.dp..660.dp)
        val landscape = moreOptionsPanelMaxHeight(400.dp)
        assertTrue(landscape > 300.dp && landscape < 400.dp)
    }
}
