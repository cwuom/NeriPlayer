package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.dp
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTrayPolicyTest {
    private fun steps(widths: IntProgression, short: Boolean = false) = widths.map { planSelectionTray(it.dp, 170.dp, tools = 4, short) }
        .map { listOf(it.stacked, it.showCovers, it.showIcons, it.labelScale == 1f) }.distinct()

    @Test
    fun `a tray that gets narrower goes to two rows, drops the icons, then the covers, and shrinks the text last`() {
        assertEquals(
            listOf(
                listOf(false, true, true, true),
                listOf(true, true, true, true),
                listOf(true, true, false, true),
                listOf(true, false, false, true),
                listOf(true, false, false, false)
            ),
            steps(900 downTo 120)
        )
        val scales = (900 downTo 120).map { planSelectionTray(it.dp, 170.dp, tools = 4).labelScale }
        assertTrue(scales.zipWithNext().all { (wider, narrower) -> narrower <= wider })
        assertTrue(scales.last() > 0f)
    }

    @Test
    fun `text the system made larger may shrink further but not below the smallest normal text`() {
        fun smallest(fontScale: Float) = planSelectionTray(200.dp, 170.dp * fontScale, tools = 4, fontScale = fontScale).labelScale * fontScale

        assertEquals(smallest(1f), smallest(1.5f), 0.01f)
        assertEquals("small system text is left alone", 0.7f, planSelectionTray(200.dp, 170.dp, tools = 4, fontScale = 0.85f).labelScale, 0.01f)
    }

    @Test
    fun `a low window gives up covers and icons before it takes a second row`() {
        assertEquals(
            listOf(listOf(false, true, true, true), listOf(false, true, false, true), listOf(false, false, false, true), listOf(true, true, true, true)),
            steps(900 downTo 420, short = true)
        )
    }

    @Test
    fun `the tray is only as wide as what it holds`() {
        for (short in listOf(false, true)) for (tools in 1..4) {
            val plans = (1400 downTo 120).map { it.dp to planSelectionTray(it.dp, 170.dp, tools, short) }
            assertTrue(plans.all { (available, plan) -> plan.width <= available })
            val widest = plans.first().second
            assertEquals("more room changes nothing", widest, plans.first { (available, _) -> available == widest.width }.second)
            assertTrue("$widest", widest.width < 600.dp)
        }
        val fewer = planSelectionTray(1400.dp, 170.dp, tools = 2).width
        assertEquals(SelectionToolSize * 2, planSelectionTray(1400.dp, 170.dp, tools = 4).width - fewer)
    }

    @Test
    fun `the songs ticked last are in front and unticking brings an earlier one back`() {
        val order = SelectionTickOrder<String>()
        fun latest(vararg selected: String) = order.latest(selected.toList()) { it }

        assertEquals(listOf("c"), latest("c"))
        // 页面总是按列表里的先后给出选中的歌，托盘要记得谁是后选的
        assertEquals(listOf("c", "a"), latest("a", "c"))
        assertEquals(listOf("a", "b", "d"), latest("a", "b", "c", "d"))
        assertEquals("c was hidden behind the last three", listOf("c", "a", "b"), latest("a", "b", "c"))
        assertEquals(emptyList<String>(), latest())
        assertEquals(listOf("x", "y", "z"), latest("v", "w", "x", "y", "z"))
    }

    @Test
    fun `a song held twice counts once and the newest copy is shown`() {
        val order = SelectionTickOrder<Pair<String, Int>>()
        fun latest(vararg selected: Pair<String, Int>) = order.latest(selected.toList()) { it.first }

        assertEquals(listOf("a" to 2, "b" to 1), latest("a" to 1, "b" to 1, "a" to 2))
        assertEquals("one copy is still selected", listOf("a" to 1, "b" to 1), latest("a" to 1, "b" to 1))
        assertEquals(listOf("b" to 3, "a" to 4), run { latest("b" to 3); latest("a" to 4, "b" to 3) })
    }

    @Test
    fun `ticking one more song after selecting thousands does not build a new table`() {
        val songs = List(5_000) { "song $it" }
        val order = SelectionTickOrder<String>()
        // 三处用同一个函数：每个写法第一次执行时虚拟机要为它准备几万字节，单独跑这个类时会算到这一勾头上
        val key: (String) -> String = { it }
        // 先跑热，类加载和首次扩容不算在里面
        repeat(20) { order.latest(songs, keyOf = key) }
        order.latest(songs.drop(1), keyOf = key)

        val before = allocatedBytes()
        val latest = order.latest(songs, keyOf = key)
        val used = allocatedBytes() - before

        assertEquals(listOf("song 4998", "song 4999", "song 0"), latest)
        assertTrue("$used bytes for one tick", used < songs.size * 4)
    }

    private fun allocatedBytes(): Long =
        (ManagementFactory.getThreadMXBean() as ThreadMXBean).currentThreadAllocatedBytes
}
