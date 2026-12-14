package moe.ouom.neriplayer.ui.component.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabReorderStateTest {
    private val settled = mutableListOf<List<Any>>()

    // 三个 100px 宽、间距 10px 的标签：a[0,100] b[110,210] c[220,320]
    private fun state(source: List<Any> = listOf("a", "b", "c")) = TabReorderState().apply {
        this.source = source
        onSettle = { settled += it }
        source.forEachIndexed { index, key -> place(key, index * 110f, 100f) }
    }

    @Test
    fun `dragging past the neighbour centre swaps once and settles the new order`() {
        val state = state()
        state.start("a")

        assertFalse(state.dragBy(100f))
        assertTrue(state.dragBy(20f))
        assertEquals(listOf("b", "a", "c"), state.order)

        state.end()
        assertEquals(listOf(listOf("b", "a", "c")), settled)
        assertNull(state.draggingKey)
    }

    @Test
    fun `a fast drag across several tabs swaps all of them in one move`() {
        val state = state()
        state.start("a")

        assertTrue(state.dragBy(260f))

        assertEquals(listOf("b", "c", "a"), state.order)
    }

    @Test
    fun `dragging back before release does not save anything`() {
        val state = state()
        state.start("b")
        state.dragBy(-120f)
        assertEquals(listOf("b", "a", "c"), state.order)
        state.dragBy(120f)

        state.end()

        assertEquals(listOf("a", "b", "c"), state.order)
        assertTrue(settled.isEmpty())
    }

    @Test
    fun `preview order is kept until the saved order arrives from the source`() {
        val state = state()
        state.start("c")
        state.dragBy(-250f)
        state.end()
        assertEquals(listOf("c", "a", "b"), state.order)

        state.source = listOf("c", "a", "b")
        assertEquals(listOf("c", "a", "b"), state.order)

        state.source = listOf("b", "c", "a")
        assertEquals("an outside change wins over a stale preview", listOf("b", "c", "a"), state.order)
    }

    @Test
    fun `a neighbour that was never measured is not crossed`() {
        // c 还没滚进可滚动标签栏，没有位置
        val state = TabReorderState().apply {
            source = listOf("a", "b", "c")
            onSettle = { settled += it }
            place("a", 0f, 100f)
            place("b", 110f, 100f)
        }
        state.start("a")

        state.dragBy(400f)

        assertEquals(listOf("b", "a", "c"), state.order)
    }

    @Test
    fun `a tab that left the row no longer counts as measured`() {
        val state = state()
        state.forget("c")
        state.start("a")

        state.dragBy(400f)

        assertEquals(listOf("b", "a", "c"), state.order)
    }

    @Test
    fun `right to left rows swap only after an actual crossing`() {
        // 从右到左：a[220,320] b[110,210] c[0,100]，往左才是往后
        val state = TabReorderState().apply {
            source = listOf("a", "b", "c")
            onSettle = { settled += it }
            rightToLeft = true
            place("a", 220f, 100f)
            place("b", 110f, 100f)
            place("c", 0f, 100f)
        }
        state.start("a")

        assertFalse(state.dragBy(-1f))
        assertEquals(listOf("a", "b", "c"), state.order)
        assertTrue(state.dragBy(-119f))
        assertEquals(listOf("b", "a", "c"), state.order)
    }

    @Test
    fun `a cancelled drag restores the order and saves nothing`() {
        val state = state()
        state.start("a")
        state.dragBy(120f)
        assertEquals(listOf("b", "a", "c"), state.order)

        state.cancel()

        assertEquals(listOf("a", "b", "c"), state.order)
        assertNull(state.draggingKey)
        assertTrue(settled.isEmpty())
    }

    @Test
    fun `a failed save falls back to the source order`() {
        val state = state()
        state.start("a")
        state.dragBy(120f)
        state.end()
        assertEquals(listOf("b", "a", "c"), state.order)

        state.discardPreview()

        assertEquals(listOf("a", "b", "c"), state.order)
    }

    @Test
    fun `only moves that stay inside the row are offered`() {
        val state = state()

        assertFalse(state.canMove("a", -1))
        assertTrue(state.canMove("a", 1))
        assertTrue(state.canMove("c", -1))
        assertFalse(state.canMove("c", 1))
    }

    @Test
    fun `accessibility moves stop at the ends`() {
        val state = state()

        assertFalse(state.moveBy("a", -1))
        assertTrue(state.moveBy("a", 1))

        assertEquals(listOf(listOf("b", "a", "c")), settled)
    }
}
