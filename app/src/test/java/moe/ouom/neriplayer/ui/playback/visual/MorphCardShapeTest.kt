package moe.ouom.neriplayer.ui.playback.visual

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class MorphCardShapeTest {
    private fun outline(size: Size, bottom: Float = 400f) =
        MorphCardShape(bottom, cornerPx = 24f).createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Rounded

    @Test
    fun `a page that has no size yet does not crash`() {
        assertEquals(Rect(0f, 0f, 0f, 1f), outline(Size.Zero).bounds)
        assertEquals(Rect(0f, 0f, 300f, 1f), outline(Size(300f, 0.5f)).bounds)
    }

    @Test
    fun `the card ends where the page or the card ends`() {
        assertEquals(Rect(0f, 0f, 300f, 400f), outline(Size(300f, 800f)).bounds)
        assertEquals(Rect(0f, 0f, 300f, 200f), outline(Size(300f, 200f)).bounds)
    }
}
