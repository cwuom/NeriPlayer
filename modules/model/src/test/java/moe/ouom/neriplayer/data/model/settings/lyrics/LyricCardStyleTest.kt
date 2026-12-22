package moe.ouom.neriplayer.data.model.settings.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricCardStyleTest {
    @Test
    fun `the default style is stored as nothing`() {
        assertEquals("", LyricCardStyle().encode())
        assertEquals(LyricCardStyle(), LyricCardStyle.decode(""))
    }

    @Test
    fun `every choice survives being stored`() {
        val style = LyricCardStyle(
            theme = LyricCardTheme.TICKET,
            ratio = LyricCardRatio.STORY,
            colorHex = "3F6F8F",
            font = LyricCardFont.SERIF,
            align = LyricCardAlign.CENTER,
            textPercent = 130,
            blurPercent = 0,
            showTranslation = false,
            showSongInfo = false,
            showBrand = false
        )

        assertEquals(style, LyricCardStyle.decode(style.encode()))
    }

    @Test
    fun `unknown and out of range values fall back`() {
        val decoded = LyricCardStyle.decode("theme=hologram;ratio=2:1;color=zzz;font=comic;text=900;blur=-4;future=1;broken")

        assertEquals(LyricCardStyle(textPercent = 150, blurPercent = 0), decoded)
    }

    @Test
    fun `a new theme brings its own font and alignment but keeps the rest`() {
        val style = LyricCardStyle(font = LyricCardFont.SERIF, align = LyricCardAlign.CENTER, colorHex = "B5483E", textPercent = 90)
        val solid = style.withTheme(LyricCardTheme.SOLID)

        assertEquals(LyricCardFont.SANS, solid.effectiveFont)
        assertEquals(LyricCardAlign.START, solid.effectiveAlign)
        assertEquals("B5483E" to 90, solid.colorHex to solid.textPercent)
        assertEquals(LyricCardFont.SERIF, solid.withTheme(LyricCardTheme.LETTER).effectiveFont)
    }
}
