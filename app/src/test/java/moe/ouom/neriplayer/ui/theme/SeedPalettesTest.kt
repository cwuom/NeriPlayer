package moe.ouom.neriplayer.ui.theme

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SeedPalettesTest {
    private val made = mutableListOf<Pair<Color, SeedPaletteVariant>>()
    private val palettes = SeedPalettes { seed, variant ->
        made += seed to variant
        lightColorScheme(primary = seed)
    }
    private val light = SeedPaletteVariant(false, PaletteStyle.TonalSpot, ColorSpec.SpecVersion.Default)

    @Test
    fun `a palette prepared in the background is not made again by the theme`() {
        palettes.scheme(Color.Red, light)
        palettes.prepare(Color.Blue)
        assertEquals(2, made.size)

        assertEquals(Color.Blue, palettes.scheme(Color.Blue, light).primary)
        assertEquals(2, made.size)
    }

    @Test
    fun `nothing is prepared before the theme has said how it looks`() {
        palettes.prepare(Color.Blue)
        assertEquals(emptyList<Any>(), made)
    }

    @Test
    fun `dark and light palettes of one seed are kept apart`() {
        val dark = light.copy(isDark = true)
        assertNotSame(palettes.scheme(Color.Red, light), palettes.scheme(Color.Red, dark))
        palettes.prepare(Color.Blue)
        assertEquals(dark, made.last().second)
    }

    @Test
    fun `a grey seed gets the monochrome style`() {
        palettes.scheme(Color.Gray, light)
        assertEquals(PaletteStyle.Monochrome, made.single().second.style)
    }

    @Test
    fun `only the most recent palettes are kept`() {
        val first = palettes.scheme(Color.Red, light)
        assertSame(first, palettes.scheme(Color.Red, light))
        repeat(8) { palettes.scheme(Color(red = 10 * it, green = 200, blue = 0), light) }
        assertNotSame(first, palettes.scheme(Color.Red, light))
    }
}
