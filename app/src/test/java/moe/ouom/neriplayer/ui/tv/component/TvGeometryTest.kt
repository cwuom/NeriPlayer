package moe.ouom.neriplayer.ui.tv.component

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvGeometryTest {
    @Test
    fun `every tv shows the same amount of content`() {
        assertEquals(2f, tvDensity(1920, 1080, Density(1f)).density, 0.001f)
        assertEquals(1.333f, tvDensity(1280, 720, Density(1f)).density, 0.001f)
        assertEquals(4f, tvDensity(3840, 2160, Density(3f, 1.3f)).density, 0.001f)
        assertEquals(1f, tvDensity(3840, 2160, Density(3f, 1.3f)).fontScale, 0f)
        assertEquals(1.5f, tvDensity(0, 0, Density(1.5f)).density, 0f)
    }

    @Test
    fun `square and upright screens keep enough width for a page`() {
        for ((width, height) in listOf(1024 to 768, 800 to 600, 1080 to 1920, 1280 to 1024)) {
            val density = tvDensity(width, height, Density(1f)).density
            assertTrue("$width x $height", width / density >= TvCanvasMinWidthDp - 0.5f)
            assertTrue("$width x $height", height / density >= TvCanvasHeightDp - 0.5f)
        }
    }

    @Test
    fun `the focused item rests a third of the way in`() {
        assertEquals(0f, tvPivotDistance(offset = 300f, size = 100f, containerSize = 1000f, pivot = 0.3f), 0.01f)
        assertEquals(200f, tvPivotDistance(offset = 500f, size = 100f, containerSize = 1000f, pivot = 0.3f), 0.01f)
        assertTrue(tvPivotDistance(offset = 0f, size = 100f, containerSize = 1000f, pivot = 0.3f) < 0f)
    }

    @Test
    fun `an item too tall for the pivot is still shown whole`() {
        assertEquals(0f, tvPivotDistance(offset = 100f, size = 900f, containerSize = 1000f, pivot = 0.3f), 0.01f)
    }

    @Test
    fun `pressing dips below the focused size`() {
        assertEquals(1f, tvScale(focused = false, pressed = false, focusedScale = 1.05f), 0f)
        assertEquals(1.05f, tvScale(focused = true, pressed = false, focusedScale = 1.05f), 0f)
        assertTrue(tvScale(focused = true, pressed = true, focusedScale = 1.05f) < 1.05f)
        assertEquals(0.98f, tvScale(focused = true, pressed = true, focusedScale = 1.02f), 0.001f)
    }
}
