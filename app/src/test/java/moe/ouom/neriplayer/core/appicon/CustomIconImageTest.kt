package moe.ouom.neriplayer.core.appicon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomIconImageTest {
    @Test
    fun `crop fills the visible square and the bleed stays inside it`() {
        val rendered = CustomIconImage.render(leftRedRightBlue(), IconCrop(left = 100f, top = 50f, size = 100f))

        assertEquals(768, rendered.width)
        assertEquals(768, rendered.height)
        // 裁剪区域从原图中线开始，框外紧挨着的左半边不能出现在出血里
        assertEquals(Color.BLUE, rendered[140, 384])
        assertEquals(Color.BLUE, rendered[60, 384])
        assertEquals(Color.BLUE, rendered[2, 2])
    }

    @Test
    fun `bleed mirrors the nearest edge`() {
        val rendered = CustomIconImage.render(leftRedRightBlue(), IconCrop(left = 0f, top = 0f, size = 200f))

        assertEquals(Color.RED, rendered[2, 2])
        assertEquals(Color.BLUE, rendered[765, 765])
    }

    @Test
    fun `transparent pictures get a white backing`() {
        val rendered = CustomIconImage.render(createBitmap(64, 64), IconCrop(left = 0f, top = 0f, size = 64f))

        assertEquals(Color.WHITE, rendered[384, 384])
    }

    private fun leftRedRightBlue(): Bitmap = createBitmap(200, 200).also { bitmap ->
        Canvas(bitmap).apply {
            drawColor(Color.BLUE)
            drawRect(0f, 0f, 100f, 200f, Paint().apply { color = Color.RED })
        }
    }
}
