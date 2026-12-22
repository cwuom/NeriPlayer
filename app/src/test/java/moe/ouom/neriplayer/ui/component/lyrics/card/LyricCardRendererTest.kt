package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardAlign
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardRatio
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricCardRendererTest {
    private val art = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 60, 40)) }
    private val assets = LyricCardAssets(art, null)

    private fun content(lines: Int) = LyricCardContent(
        title = "Song", artist = "Artist", lines = List(lines) { LyricCardLine("Lyric line number $it", "Translation $it") }
    )

    private fun render(style: LyricCardStyle, lines: Int = 3, with: LyricCardAssets = assets) =
        renderLyricCard(content(lines), style, with, 360).bitmap

    @Test
    fun `fixed ratios decide the size whatever the theme`() {
        LyricCardTheme.entries.forEach { theme ->
            val sizes = LyricCardRatio.entries.drop(1).map { ratio ->
                render(LyricCardStyle(theme = theme, ratio = ratio)).let { it.width to it.height }
            }
            assertEquals(theme.id, listOf(360 to 360, 360 to 480, 360 to 640), sizes)
        }
    }

    @Test
    fun `automatic height grows with the lyrics and stops at the limit`() {
        LyricCardTheme.entries.forEach { theme ->
            val style = LyricCardStyle(theme = theme)
            val heights = listOf(3, 12, 400).map { render(style, it).height }

            assertTrue("${theme.id}: $heights", heights[0] < heights[1] && heights[1] < heights[2])
            assertTrue("${theme.id}: $heights", heights[2] <= 360 * 8 + 1)
        }
    }

    @Test
    fun `a fixed shape grows instead of cutting lyrics`() {
        LyricCardTheme.entries.forEach { theme ->
            val square = LyricCardStyle(theme = theme, ratio = LyricCardRatio.SQUARE)
            val few = renderLyricCard(content(3), square, assets, 360)
            val many = renderLyricCard(content(40), square, assets, 360)

            assertFalse(theme.id, few.grown || few.cut)
            assertEquals(theme.id, 360, few.bitmap.height)
            assertTrue(theme.id, many.grown && !many.cut)
            assertTrue(theme.id, many.bitmap.height > 360)
        }
        assertTrue(renderLyricCard(content(400), LyricCardStyle(), assets, 360).cut)
    }

    @Test
    fun `every theme draws without a picture and without the extras`() {
        val bare = LyricCardAssets(null, null)
        LyricCardTheme.entries.forEach { theme ->
            render(LyricCardStyle(theme = theme), with = bare)
            render(LyricCardStyle(theme = theme, showSongInfo = false, showBrand = false, showTranslation = false), with = bare)
        }
    }

    @Test
    fun `a chosen colour fills the background`() {
        val style = LyricCardStyle(theme = LyricCardTheme.SOLID, colorHex = "3F6F8F")

        assertEquals(Color.rgb(0x3F, 0x6F, 0x8F), render(style).getPixel(4, 4))
        assertNotEquals(Color.rgb(0x3F, 0x6F, 0x8F), render(style.copy(colorHex = null)).getPixel(4, 4))
    }

    @Test
    fun `white lyrics stay readable on a bright cover`() {
        listOf(Color.WHITE, Color.rgb(250, 236, 180), Color.rgb(128, 128, 128), Color.BLACK).forEach { cover ->
            val bright = LyricCardAssets(
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(cover) }, null
            )
            listOf(null, "F4F0E6").forEach { custom ->
                val card = render(LyricCardStyle(theme = LyricCardTheme.COVER, colorHex = custom), with = bright)
                val contrast = ColorUtils.calculateContrast(Color.WHITE, card.getPixel(8, card.height / 2) or 0xFF000000.toInt())
                assertTrue("cover ${Integer.toHexString(cover)}, colour $custom: $contrast", contrast >= 4.5)
            }
        }
    }

    @Test
    fun `text shrinks to fit and ends in an ellipsis only when it still does not`() {
        val style = LyricTextStyle(Typeface.SANS_SERIF, 60f, Color.WHITE, LyricCardAlign.START)
        val lines = content(6).lines

        val roomy = layoutLyricBlock(lines, style, 900f, 4_000f)
        val tight = layoutLyricBlock(lines, style, 900f, roomy.height * 0.8f)
        val tiny = layoutLyricBlock(lines, style, 900f, 160f)

        assertFalse(roomy.cut)
        assertFalse(tight.cut)
        assertTrue(tight.height <= roomy.height * 0.8f)
        assertTrue(tiny.cut)
        assertTrue(tiny.height <= 160f)
    }

    @Test
    fun `the blurred backdrop is made once per strength and zero keeps the picture`() {
        assertSame(art, assets.backdrop(0))
        assertSame(assets.backdrop(60), assets.backdrop(60))
        assertNotEquals(assets.backdrop(60), assets.backdrop(20))
        assertEquals(null, LyricCardAssets(null, null).backdrop(60))
    }

    @Test
    fun `ink stays readable on light and dark colours`() {
        assertEquals(Color.WHITE, inkOn(Color.rgb(28, 27, 32)))
        assertNotEquals(Color.WHITE, inkOn(Color.rgb(244, 240, 230)))
        assertEquals(null, parseCardColor("12"))
        assertEquals(Color.rgb(1, 2, 3), parseCardColor("010203"))
    }
}
