package moe.ouom.neriplayer.ui.bigscreen.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BigGeometryTest {
    @Test
    fun `the focused item rests a third of the way in`() {
        assertEquals(0f, bigPivotDistance(offset = 300f, size = 100f, containerSize = 1000f, pivot = 0.3f), 0.01f)
        assertEquals(200f, bigPivotDistance(offset = 500f, size = 100f, containerSize = 1000f, pivot = 0.3f), 0.01f)
        assertTrue(bigPivotDistance(offset = 0f, size = 100f, containerSize = 1000f, pivot = 0.3f) < 0f)
    }

    @Test
    fun `an item too tall for the pivot is still shown whole`() {
        assertEquals(0f, bigPivotDistance(offset = 100f, size = 900f, containerSize = 1000f, pivot = 0.3f), 0.01f)
    }

    @Test
    fun `pressing dips below the focused size`() {
        assertEquals(1f, bigScale(focused = false, pressed = false, focusedScale = 1.05f), 0f)
        assertEquals(1.05f, bigScale(focused = true, pressed = false, focusedScale = 1.05f), 0f)
        assertTrue(bigScale(focused = true, pressed = true, focusedScale = 1.05f) < 1.05f)
        assertEquals(0.98f, bigScale(focused = true, pressed = true, focusedScale = 1.02f), 0.001f)
    }
}
