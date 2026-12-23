package moe.ouom.neriplayer.core.player.lyrics.floating

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 36])
class FloatingLyricsWrappedLayoutTest {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 28f
        color = android.graphics.Color.WHITE
    }

    @Test
    fun `long multilingual sentences wrap into a bounded block`() {
        for (text in listOf(
            "这是一句很长的中文歌词，需要在较窄的窗口内换行展示。".repeat(4),
            "A long English sentence with spaces and emoji 🎵 🎶 ".repeat(4),
            "مرحبا بالعالم هذه كلمات أغنية طويلة ".repeat(4)
        )) {
            val layout = FloatingLyricsWrappedLayout(text, 180, paint, 0.5f)
            assertEquals(3, layout.lineCount)
            assertTrue(layout.heightPx > paint.fontSpacing.toInt())
        }
    }

    @Test
    fun `wider layout reduces height while explicit line breaks are respected`() {
        val text = "First lyric sentence and its continuation"
        val narrow = FloatingLyricsWrappedLayout(text, 160, paint, 0f)
        val wide = FloatingLyricsWrappedLayout(text, 1200, paint, 1f)
        assertTrue(narrow.heightPx > wide.heightPx)
        assertEquals(1, wide.lineCount)
        assertEquals(2, FloatingLyricsWrappedLayout("first\nsecond", 1200, paint, 0.5f).lineCount)
    }

    @Test
    fun `left and right remain physical for RTL LTR and mixed paragraphs`() {
        val width = 320
        val texts = listOf(
            "", "English lyric words", "مرحبا بالعالم", "שלום עולם",
            "English words\nمرحبا بالعالم\nשלום עולם",
            "مرحبا بالعالم\nEnglish words\nשלום עולם",
            "مرحبا بالعالم هذه كلمات أغنية طويلة ".repeat(4),
            "\nשלום עולם\n"
        )
        for (text in texts) {
            for (factor in listOf(0f, 0.5f, 1f)) {
                val wrapped = FloatingLyricsWrappedLayout(text, width, paint, factor)
                val layout = platformLayout(wrapped)
                for (line in 0 until layout.lineCount) {
                    if (layout.getLineLeft(line) == layout.getLineRight(line)) continue
                    when (factor) {
                        0f -> assertEquals("physical left: $text", 0f, layout.getLineLeft(line), 0.1f)
                        1f -> assertEquals("physical right: $text", width.toFloat(), layout.getLineRight(line), 0.1f)
                        else -> assertEquals(width.toFloat(), layout.getLineLeft(line) + layout.getLineRight(line), 0.1f)
                    }
                }
            }
        }
        val mixed = platformLayout(FloatingLyricsWrappedLayout("English\nمرحبا\nשלום", width, paint, 0f))
        assertEquals(1, mixed.getParagraphDirection(0))
        assertEquals(-1, mixed.getParagraphDirection(1))
        assertEquals(-1, mixed.getParagraphDirection(2))
    }

    @Test
    fun `drawing retains layout metrics and reveal clips content`() {
        val layout = FloatingLyricsWrappedLayout("歌词 preview words wrap here", 180, paint, 0.5f)
        val height = layout.heightPx
        val bitmap = Bitmap.createBitmap(200, height + 20, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        layout.drawRevealed(canvas, 0f, 0f) { layout.draw(canvas, paint) }
        assertTrue((0 until bitmap.height).all { y -> (0 until bitmap.width).all { x -> bitmap.getPixel(x, y) == 0 } })
        layout.drawRevealed(canvas, 1f, 4f) { layout.draw(canvas, paint) }
        assertTrue((0 until bitmap.height).any { y -> (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) != 0 } })
        val outlined = Paint(paint).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
        repeat(10) { layout.draw(canvas, outlined) }
        assertEquals(height, layout.heightPx)
        bitmap.recycle()
    }

    @Test
    fun `tightened rows appear one after another without cutting into each other`() {
        // 自动折行会留下行尾空格；数字单独占一行时，段落方向要看后面的阿拉伯文，
        // 它下一行的字顶会高出自己那一行，所以少比较几个像素
        val texts = listOf(
            Triple("gypsy jogging\n你中国 hilly\n好 bluff", WIDTH, 0),
            Triple("gypsy jogging quay bluff", 300, 0),
            Triple("٢٠٢٦ مرحبا بالعالم أغنية", 230, 12)
        )
        for ((text, width, tallerNextRow) in texts) {
            for (alignment in listOf(0f, 0.5f, 1f)) for (effect in listOf(outline, shadow, null)) {
                val layout = tightened(text, alignment, width)
                assertEquals(text, 3, layout.lineCount)
                val whole = render { layout.drawWith(it, 1f, effect) }
                for (row in 0..2) {
                    // 唱过的行和不带动画时一样，没唱到的行一点也不露出来
                    val sung = render { layout.drawWith(it, (row + 1) / 3f, effect) }
                    val bottom = platformLayout(layout).getLineBottom(row)
                    assertSamePixels("$text $alignment row $row", whole, sung, 0, bottom - tallerNextRow)
                    // 上一行的下半截会伸进来一点，再往下就该是空的
                    assertBlank("$text $alignment after row $row", sung, bottom + 20, HEIGHT)
                }
            }
        }
    }

    @Test
    fun `half a sung row leaves the rest of the row empty and keeps the row above`() {
        val layout = tightened("gypsy jogging\n你中国 hilly\n好 bluff", 0.5f)
        val firstRow = render { tightened("gypsy jogging", 0.5f).draw(it, bigText) }
        val whole = render { layout.draw(it, bigText) }
        val half = render { layout.drawWith(it, 0.5f, null) }
        val bottom = platformLayout(layout).getLineBaseline(1)
        assertSamePixels("sung half", whole, half, 0, bottom, 0 until WIDTH / 2)
        assertSamePixels("other half", firstRow, half, 0, HEIGHT, WIDTH / 2 + 6 until WIDTH)
    }

    @Test
    fun `a finished tightened block looks the same as one without the reveal`() {
        val layout = tightened("gypsy jogging quay bluff", 0.5f, 300)
        val whole = render { layout.draw(it, bigText); layout.draw(it, outline) }
        assertSamePixels("finished", whole, render { layout.drawWith(it, 1f, outline) }, 0, HEIGHT)
    }

    @Test
    fun `wider rows are revealed by clipping alone`() {
        val layout = FloatingLyricsWrappedLayout("gypsy jogging hilly bluff", WIDTH, bigText, 0.5f, 11.3f)
        val whole = render { layout.draw(it, bigText) }
        assertSamePixels("finished", whole, render { layout.drawWith(it, 1f, null) }, 0, HEIGHT)
        assertBlank("not started", render { layout.drawWith(it, 0f, null) }, 0, HEIGHT)
    }

    private val bigText = Paint(paint).apply { textSize = 66f }
    private val outline = Paint(bigText).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = android.graphics.Color.RED }
    private val shadow = Paint(bigText).apply { setShadowLayer(4f, 0f, 2f, 0x80FF0000.toInt()) }

    private fun tightened(text: String, alignment: Float, width: Int = WIDTH) =
        FloatingLyricsWrappedLayout(text, width, bigText, alignment, -5.67f)

    private fun FloatingLyricsWrappedLayout.drawWith(canvas: Canvas, progress: Float, effect: Paint?) =
        // 字母 j 会伸出排版宽度约 3 像素，边距要比它大
        drawRevealed(canvas, progress, if (effect == null) 4f else 8f) {
            draw(canvas, bigText)
            effect?.let { draw(canvas, it) }
        }

    private fun render(draw: (Canvas) -> Unit): IntArray {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        return IntArray(WIDTH * HEIGHT).also {
            bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
            bitmap.recycle()
        }
    }

    private fun assertSamePixels(
        message: String, expected: IntArray, actual: IntArray, top: Int, bottom: Int, columns: IntRange = 0 until WIDTH
    ) {
        val rows = (top * WIDTH until bottom * WIDTH)
            .filter { it % WIDTH in columns && expected[it] != actual[it] }.groupingBy { it / WIDTH }.eachCount()
        assertTrue("$message: $rows", rows.isEmpty())
    }

    private fun assertBlank(message: String, actual: IntArray, top: Int, bottom: Int) =
        assertSamePixels(message, IntArray(actual.size), actual, top, bottom)

    private fun platformLayout(wrapped: FloatingLyricsWrappedLayout): Layout =
        FloatingLyricsWrappedLayout::class.java.getDeclaredField("layout")
            .apply { isAccessible = true }.get(wrapped) as Layout

    private companion object {
        const val WIDTH = 420
        const val HEIGHT = 300
    }
}
