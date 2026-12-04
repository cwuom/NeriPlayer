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
    fun `accessibility moves stop at the ends`() {
        val state = state()

        assertFalse(state.moveBy("a", -1))
        assertTrue(state.moveBy("a", 1))

        assertEquals(listOf(listOf("b", "a", "c")), settled)
    }
}
