package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChartKind
import moe.ouom.neriplayer.mod.page.ChartSeries
import moe.ouom.neriplayer.mod.page.ChartSlice
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.mod.page.PageGradient
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.PageSpan
import moe.ouom.neriplayer.mod.page.PageSwipe
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewJustify
import moe.ouom.neriplayer.mod.page.ViewStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 不用画出来就能说清楚的那些：滑到哪一页、放得下几列、颜色和坐标 */
class BlockLogicTest {
    private val scheme = lightColorScheme()

    private fun button(title: String, run: Long? = 1L) = ModPageButton(title, action = run?.let { ModPageAction(run = it) })

    @Test
    fun aPageTurnsWhenItWasMovedFarOrFast() {
        fun turn(x: Float, velocity: Float = 0f, index: Int = 1) = turnedTo(index, 3, x, velocity, 300f)
        assertEquals("not far enough", 1, turn(-90f))
        assertEquals(2, turn(-110f))
        assertEquals(0, turn(110f))
        assertEquals("a flick is enough", 2, turn(-20f, -1_200f))
        assertEquals("thrown back again", 1, turn(-150f, 1_200f))
        assertEquals("no page after the last", 2, turn(-200f, index = 2))
        assertEquals("no page before the first", 0, turn(200f, index = 0))
        assertEquals(0, turnedTo(0, 0, -200f, 0f, 300f))
    }

    @Test
    fun aRowOnlyMovesToTheSideThatHasSomething() {
        val remove = PageSwipe(end = button("移除"))
        assertEquals(-40f, swiped(0f, -40f, remove, 100f), 0f)
        assertEquals("nothing on that side", 0f, swiped(0f, 40f, remove, 100f), 0f)
        assertEquals("heavier once it is far enough", -83f, swiped(-80f, -10f, remove, 100f), 0.01f)
        assertEquals("light on the way back", -70f, swiped(-80f, 10f, remove, 100f), 0f)
        assertEquals(-100f, swiped(-99f, -50f, remove, 100f), 0f)
        assertEquals("a button without an action", 0f, swiped(0f, 40f, PageSwipe(start = button("收藏", null)), 100f), 0f)
        assertEquals("a button that is off for now", 0f, swiped(0f, -40f, PageSwipe(end = button("移除").copy(enabled = false)), 100f), 0f)
        val both = PageSwipe(button("收藏"), button("移除"))
        assertEquals(listOf("收藏", null, "移除"), listOf(5f, 0f, -5f).map { chosen(both, it)?.title })
    }

    @Test
    fun cellsAndShelvesFollowTheWidth() {
        assertEquals(listOf(1, 2, 2, 4), listOf(200, 340, 411, 840).map { gridColumns(GridBlock("g"), it.dp) })
        assertEquals("the mod says how many", 3, gridColumns(GridBlock("g", columns = 3), 200.dp))
        assertEquals("never more than eight", 8, gridColumns(GridBlock("g", minWidth = 48f), 2_000.dp))
        assertEquals(listOf(0, 1, 1, 2), listOf(0, 1, 3, 4).map { linesOf(it, 3) })
        assertEquals(360 * 0.88f, shelfWidth(360.dp).value, 0.01f)
        assertEquals("two columns on a tablet", 420 * 0.96f, shelfWidth(840.dp).value, 0.01f)
    }

    @Test
    fun chartValuesBecomePoints() {
        val size = Size(300f, 100f)
        assertEquals(listOf(Offset(0f, 100f), Offset(150f, 50f), Offset(300f, 0f)), chartPoints(listOf(0f, 5f, 10f), 0f..10f, size, 1f))
        assertEquals("one value stands in the middle", listOf(Offset(150f, 50f)), chartPoints(listOf(5f), 0f..10f, size, 1f))
        assertEquals("out of range stays inside", listOf(Offset(0f, 100f), Offset(300f, 0f)), chartPoints(listOf(-9f, 99f), 0f..10f, size, 1f))
        assertEquals("the line rises from the ground", listOf(Offset(150f, 100f)), chartPoints(listOf(5f), 0f..10f, size, 0f))
        assertEquals("seven days fit", 1, labelStep(7, 40, 300))
        assertEquals("a month is written every few days", 4, labelStep(30, 40, 300))
        assertEquals("one name is always there", 1, labelStep(1, 400, 300))
        assertEquals(listOf("3", "2.5", "-4"), listOf(3f, 2.5f, -4f).map(::chartNumber))
    }

    @Test
    fun aChartCanBeReadAloud() {
        val line = ChartBlock("c", series = listOf(ChartSeries("本周", listOf(20f, 48f, 32f), null), ChartSeries("空", emptyList(), null)), unit = " 分钟")
        assertEquals("本周 20–48 分钟, 空 – 分钟", chartWords(line))
        val donut = ChartBlock("c", ChartKind.Donut, slices = listOf(ChartSlice("流行", 60f, "", null), ChartSlice("摇滚", 40f, "四成", null)), unit = "%")
        assertEquals("流行 60%, 摇滚 四成", chartWords(donut))
    }

    @Test
    fun colorsComeFromTheThemeOrTheMod() = with(scheme) {
        assertEquals(primary, inkOf(PageColor(role = "primary")))
        assertEquals(primary.copy(alpha = 0.4f), inkOf(PageColor(role = "primary", alpha = 0.4f)))
        assertEquals(Color(0xFF4F6BED), inkOf(PageColor(argb = 0xFF4F6BED.toInt())))
        assertEquals("a name from a later version", onSurface, inkOf(PageColor(role = "later")))
        assertEquals(onPrimary, inkOn(primary))
        assertEquals("a color of the mod", listOf(Color.Black, Color.White), listOf(Color(0xFFFFEE88), Color(0xFF102040)).map(::inkOn))
        assertNull("the page still shows through", inkOn(primary.copy(alpha = 0.2f)))
        val gradient = PageGradient(listOf("primary", "error", "tertiary").map { PageColor(role = it) })
        assertEquals("the middle of a gradient", error, fillOf(ViewStyle(gradient = gradient, color = PageColor(role = "surface"))))
        assertEquals(surface, fillOf(ViewStyle(color = PageColor(role = "surface"))))
        assertNull(fillOf(ViewStyle.Plain))
    }

    @Test
    fun cornersAndArrangements() {
        assertSame(CircleShape, shapeOf(List(4) { ViewStyle.FULL_CORNER }))
        assertNotEquals(shapeOf(listOf(1f, 2f, 3f, 4f)), shapeOf(listOf(4f, 3f, 2f, 1f)))
        assertEquals(shapeOf(emptyList()), shapeOf(List(4) { 0f }))
        assertEquals(Arrangement.SpaceBetween, across(ViewStyle(justify = ViewJustify.Between, gap = 8f)))
        assertEquals(Arrangement.SpaceAround, down(ViewStyle(justify = ViewJustify.Around)))
        assertEquals(Arrangement.SpaceEvenly, across(ViewStyle(justify = ViewJustify.Evenly)))
        for (justify in listOf(ViewJustify.Start, ViewJustify.Center, ViewJustify.End)) {
            assertEquals("the gap counts here", 8.dp, across(ViewStyle(justify = justify, gap = 8f)).spacing)
            assertEquals(8.dp, down(ViewStyle(justify = justify, gap = 8f)).spacing)
        }
    }

    @Test
    fun controlsNextToEachOtherStayOneCard() {
        val groups = joinedSlots(listOf(TextBlock("t", "a"), SwitchBlock("s"), ListBlock("l", listOf(PageRow("1"))), TextBlock("u", "b")))
        assertEquals(listOf(listOf("t"), listOf("s", "l"), listOf("u")), groups.map { group -> group.map { it.block.key } })
        assertEquals(emptyList<List<PageSlot>>(), joinedSlots(emptyList()))
    }

    @Test
    fun aPartOfATextLooksTheWayItIsWritten() {
        val plain = spanLook(PageSpan("a"), scheme, linked = false)
        assertEquals(listOf(Color.Unspecified, null, null, null, null), listOf(plain.color, plain.fontWeight, plain.fontStyle, plain.fontFamily, plain.textDecoration))
        val all = spanLook(PageSpan("a", bold = true, italic = true, underline = true, strike = true, code = true, color = PageColor(role = "error"), size = 22f), scheme, true)
        assertEquals(listOf(FontWeight.SemiBold, FontStyle.Italic, FontFamily.Monospace, 22.sp), listOf(all.fontWeight, all.fontStyle, all.fontFamily, all.fontSize))
        assertEquals("its own color wins over the one of links", scheme.error, all.color)
        assertEquals(TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough)), all.textDecoration)
        assertEquals(scheme.primary, spanLook(PageSpan("a"), scheme, linked = true).color)
    }

    /** 遥控器滑不了一行，滑出来的两件事进三个点里；已经在里面的不重复，没有动作的不放 */
    @Test
    fun whatASwipeDoesMovesIntoTheMenuForARemote() {
        fun button(title: String, run: Long? = 1L) = ModPageButton(title, action = run?.let { ModPageAction(run = it) })
        val row = PageRow("1", "Song", menu = listOf(button("Share")), swipe = PageSwipe(start = button("Like"), end = button("Remove")))
        val shown = row.withSwipeInMenu()
        assertNull(shown.swipe)
        assertEquals(listOf("Share", "Like", "Remove"), shown.menu.map { it.title })
        val repeated = row.copy(swipe = PageSwipe(start = button("Share"), end = button("Nothing", run = null)))
        assertEquals(listOf("Share"), repeated.withSwipeInMenu().menu.map { it.title })
        assertEquals(row.copy(swipe = null), row.copy(swipe = null).withSwipeInMenu())
    }
}
