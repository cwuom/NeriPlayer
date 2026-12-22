package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/* 12px window margin, 6px anchor gap, no caller offset; a 200x100 menu in a 400x800 window */
class EnhancedMenuGeometryTest {
    private val window = IntSize(400, 800)
    private val menu = IntSize(200, 100)
    private val spacing = MenuSpacing(margin = 12, gap = 6, offsetX = 0, offsetY = 0)

    private fun place(anchor: IntRect, size: IntSize = menu, ltr: Boolean = true) =
        placeEnhancedMenu(anchor, window, size, ltr, spacing)

    @Test
    fun opensBelowAndStartAlignedWithTheAnchor() {
        assertEquals(IntRect(20, 154, 220, 254), place(IntRect(20, 100, 68, 148)))
    }

    @Test
    fun flipsToEndAlignedNearTheTrailingEdge() {
        assertEquals(188, place(IntRect(340, 100, 388, 148)).left)
    }

    @Test
    fun opensAboveWhenTheAnchorSitsNearTheBottom() {
        assertEquals(634, place(IntRect(20, 740, 68, 788)).top)
    }

    @Test
    fun mirrorsAlignmentForRightToLeftLayouts() {
        assertEquals(180, place(IntRect(332, 100, 380, 148), ltr = false).left)
    }

    @Test
    fun clampsAnOversizedMenuIntoTheWindowMargin() {
        assertEquals(12, place(IntRect(20, 100, 68, 148), size = IntSize(200, 900)).top)
    }

    @Test
    fun growsFromTheMiddleOfTheControlThatOpenedIt() {
        val origin = menuGrowthOrigin(anchor = IntRect(332, 100, 380, 148), slot = IntRect(180, 154, 380, 254))

        assertEquals(0.88f, origin.pivotFractionX, 0.001f)
        // 按钮在卡片上方，原点落在卡片外面，卡片看起来是从按钮底下伸出来的
        assertEquals(-0.25f, origin.pivotFractionY, 0.001f)
    }

    @Test
    fun keepsTheOriginInsideTheCardForAWideRow() {
        val origin = menuGrowthOrigin(anchor = IntRect(0, 700, 400, 760), slot = IntRect(12, 594, 212, 694))

        assertEquals(0.94f, origin.pivotFractionX, 0.001f)
        assertEquals(1.25f, origin.pivotFractionY, 0.001f)
    }

    @Test
    fun unrollsAwayFromTheAnchoredEdgeAndEndsAtTheFullCard() {
        val card = Size(200f, 100f)

        val opening = menuUnrollBounds(card, unroll = 0.5f, fromTop = true, radius = 20f)
        assertEquals(0f, opening.top, 0.001f)
        assertEquals(70f, opening.bottom, 0.001f)
        val upwards = menuUnrollBounds(card, unroll = 0.5f, fromTop = false, radius = 20f)
        assertEquals(30f, upwards.top, 0.001f)
        assertEquals(100f, upwards.bottom, 0.001f)
        val open = menuUnrollBounds(card, unroll = 1f, fromTop = true, radius = 20f)
        assertEquals(100f, open.height, 0.001f)
    }

    @Test
    fun rowsAppearInOrderAndAllOfThemEndUpVisible() {
        val card = 400f
        val rows = List(8) { index -> menuRowReveal(0.5f, distance = index * 46f, rowHeight = 46f, cardHeight = card) }

        assertEquals(rows.sortedDescending(), rows)
        assertEquals(1f, rows.first(), 0f)
        assertEquals(0f, rows.last(), 0f)
        // 超出可视高度、要滚动才看得到的行，展开结束后也必须完全可见
        assertEquals(1f, menuRowReveal(1f, distance = 900f, rowHeight = 46f, cardHeight = card), 0f)
    }

    @Test
    fun noRowJumpsWhenTheCardComesToRest() {
        // 真机上的菜单：四行，上下各留一点边；向上展开时离按钮最远的一行紧贴卡片边缘
        val row = 126f
        val card = row * 4 + 32f
        listOf(0f, 32f, card - row).forEach { distance ->
            var previous = 0f
            for (step in 0..1_000) {
                val shown = menuRowReveal(step / 1_000f, distance, rowHeight = row, cardHeight = card)
                assertTrue("distance=$distance step=$step", shown >= previous && shown - previous < 0.01f)
                previous = shown
            }
            assertEquals(1f, previous, 0f)
        }
    }

    @Test
    fun rowsAreNotLostBeforeTheCardIsMeasured() {
        assertEquals(1f, menuRowReveal(1f, distance = 0f, rowHeight = 46f, cardHeight = 0f), 0f)
    }
}
