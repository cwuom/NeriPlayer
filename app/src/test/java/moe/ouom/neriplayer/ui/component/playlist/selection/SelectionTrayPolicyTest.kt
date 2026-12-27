package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTrayPolicyTest {
    @Test
    fun `a tray that gets narrower drops the icons, then the covers, and shrinks the text last`() {
        val plans = (440 downTo 120).map { planSelectionTray(it.dp, 170.dp) }
        val steps = plans.map { listOf(it.showCovers, it.showIcons, it.labelScale == 1f) }.distinct()

        assertEquals(
            listOf(
                listOf(true, true, true),
                listOf(true, false, true),
                listOf(false, true, true),
                listOf(false, false, true),
                listOf(false, false, false)
            ),
            steps
        )
        assertTrue(plans.zipWithNext().all { (wider, narrower) -> narrower.labelScale <= wider.labelScale })
        assertTrue(plans.last().labelScale > 0f)
    }

    @Test
    fun `the songs ticked last are in front and unticking brings an earlier one back`() {
        val order = SelectionTickOrder()
        fun latest(vararg selected: String) = order.latest(selected.toList()) { it }

        assertEquals(listOf("c"), latest("c"))
        // 页面总是按列表里的先后给出选中的歌，托盘要记得谁是后选的
        assertEquals(listOf("c", "a"), latest("a", "c"))
        assertEquals(listOf("a", "b", "d"), latest("a", "b", "c", "d"))
        assertEquals("c was hidden behind the last three", listOf("c", "a", "b"), latest("a", "b", "c"))
        assertEquals(emptyList<String>(), latest())
        assertEquals(listOf("x", "y", "z"), latest("v", "w", "x", "y", "z"))
    }
}
