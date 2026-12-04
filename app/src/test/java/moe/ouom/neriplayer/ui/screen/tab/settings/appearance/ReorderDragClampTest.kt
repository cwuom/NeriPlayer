package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import org.junit.Assert.assertEquals
import org.junit.Test

class ReorderDragClampTest {
    @Test
    fun `movement inside the range passes through unchanged`() {
        val clamp = ReorderDragClamp().apply { start(-100f..200f) }

        assertEquals(30f, clamp.consume(30f), 0f)
        assertEquals(-50f, clamp.consume(-50f), 0f)
    }

    @Test
    fun `movement past the end stops at the edge`() {
        val clamp = ReorderDragClamp().apply { start(-100f..200f) }

        assertEquals(150f, clamp.consume(150f), 0f)
        assertEquals(50f, clamp.consume(300f), 0f)
        assertEquals(0f, clamp.consume(80f), 0f)
    }

    @Test
    fun `row waits until the finger comes back into range`() {
        val clamp = ReorderDragClamp().apply { start(-100f..200f) }
        clamp.consume(300f)

        // 手指超出 100，往回 60 仍在范围外，行不动；再往回 60 才回到范围内 20
        assertEquals(0f, clamp.consume(-60f), 0f)
        assertEquals(-20f, clamp.consume(-60f), 0f)
    }

    @Test
    fun `a new drag starts from zero with its own range`() {
        val clamp = ReorderDragClamp().apply { start(-100f..200f) }
        clamp.consume(500f)

        clamp.start(-10f..10f)

        assertEquals(-10f, clamp.consume(-40f), 0f)
    }
}
