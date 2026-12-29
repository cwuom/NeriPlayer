package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTrayPolicyTest {
    /** 两个按钮的文字原本一共宽 [labels] */
    private fun plan(available: Dp, labels: Dp, tools: Int, short: Boolean = false, fontScale: Float = 1f) =
        planSelectionTray(available, tools, short, fontScale) { labels * it }

    private fun steps(widths: IntProgression, short: Boolean = false, tools: Int = 4) = widths.map { plan(it.dp, 170.dp, tools, short) }
        .map { listOf(it.stacked, it.showCovers, it.showIcons, it.labelScale == 1f) }.distinct()

    @Test
    fun `a tray that gets narrower goes to two rows, drops the icons on the buttons and shrinks their text last`() {
        assertEquals(
            listOf(
                listOf(false, true, true, true),
                listOf(true, true, true, true),
                listOf(true, true, false, true),
                listOf(true, true, false, false),
                listOf(true, false, false, false)
            ),
            steps(900 downTo 120)
        )
        val scales = (900 downTo 120).map { plan(it.dp, 170.dp, tools = 4).labelScale }
        assertTrue(scales.zipWithNext().all { (wider, narrower) -> narrower <= wider })
        assertTrue(scales.last() > 0f)
    }

    @Test
    fun `text the system made larger may shrink further but not below the smallest normal text`() {
        fun smallest(fontScale: Float) = plan(200.dp, 170.dp * fontScale, tools = 4, fontScale = fontScale).labelScale * fontScale

        assertEquals(smallest(1f), smallest(1.5f), 0.01f)
        assertEquals("small system text is left alone", 0.7f, plan(200.dp, 170.dp, tools = 4, fontScale = 0.85f).labelScale, 0.01f)
    }

    @Test
    fun `large system text is measured at every size because it does not shrink evenly`() {
        // 系统把大字放大得少一些，字缩小以后仍比等比算出来的宽
        val uneven = { scale: Float -> if (scale > 0.8f) 250.dp + 50.dp * scale else 330.dp * scale }
        for (available in 700 downTo 420) for (short in listOf(true, false)) {
            val plan = planSelectionTray(available.dp, tools = 6, short, fontScale = 2f, uneven)
            val buttons = SelectionTrayEdge * 2 + plan.buttonWidth(uneven(plan.labelScale)) + plan.buttonWidth(0.dp) + SelectionTrayButtonGap
            val inTheSameRow = if (plan.stacked) 0.dp else plan.toolSize * 6 + SelectionTrayButtonGap
            assertTrue("$available dp: $plan", buttons + inTheSameRow <= plan.width)
        }
    }

    @Test
    fun `buttons give up their own space when the text cannot get any smaller`() {
        val roomy = plan(260.dp, 170.dp, tools = 6)
        assertEquals(SelectionTrayButtonPadding, roomy.buttonPadding)
        for (available in 259 downTo 172) {
            val cramped = plan(available.dp, 170.dp, tools = 6)
            val buttons = cramped.buttonWidth(170.dp * cramped.labelScale) + cramped.buttonWidth(0.dp) + SelectionTrayButtonGap
            assertTrue("$available dp: $cramped", SelectionTrayEdge * 2 + buttons <= cramped.width)
        }
    }

    @Test
    fun `a low window gives up covers and icons and shrinks the text before it takes a second row`() {
        for (tools in listOf(4, 6)) assertEquals(
            listOf(
                listOf(false, true, true, true), listOf(false, true, false, true), listOf(false, false, false, true),
                listOf(false, false, false, false), listOf(true, true, true, true)
            ),
            steps(900 downTo 338 + (tools - 4) * 36, short = true, tools = tools)
        )
        val besideTheCoverOfAPhoneOnItsSide = plan(478.dp, 170.dp, tools = 6, short = true)
        assertEquals(false, besideTheCoverOfAPhoneOnItsSide.stacked)
        assertTrue("$besideTheCoverOfAPhoneOnItsSide", besideTheCoverOfAPhoneOnItsSide.labelScale > 0.9f)
    }

    @Test
    fun `more icons push the covers out one after the other`() {
        // 361 dp 是常见的 393 dp 手机减去两边的空隙
        assertEquals(listOf(3, 3, 2, 0), listOf(4, 5, 6, 7).map { plan(361.dp, 130.dp, tools = it).covers })
        assertEquals(listOf(3, 3, 0), listOf(4, 5, 6).map { plan(328.dp, 130.dp, tools = it).covers })
        for (tools in 1..7) for (width in 1400 downTo 180) {
            val plan = plan(width.dp, 130.dp, tools)
            assertTrue("$tools icons stick out of $plan", SelectionTrayEdge * 2 + plan.toolSize * tools <= plan.width + 0.01.dp)
        }
    }

    @Test
    fun `the tray is only as wide as what it holds`() {
        for (short in listOf(false, true)) for (tools in 1..6) {
            val plans = (1400 downTo 120).map { it.dp to plan(it.dp, 170.dp, tools, short) }
            assertTrue(plans.all { (available, plan) -> plan.width <= available })
            val widest = plans.first().second
            assertEquals("more room changes nothing", widest, plans.first { (available, _) -> available == widest.width }.second)
            assertTrue("$widest", widest.width < 700.dp)
        }
        val fewer = plan(1400.dp, 170.dp, tools = 2).width
        assertEquals(SelectionToolSize * 2, plan(1400.dp, 170.dp, tools = 4).width - fewer)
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
        // 三处用同一个函数：每个写法第一次执行时虚拟机要为它准备近一万字节，不该算到这一勾头上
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
