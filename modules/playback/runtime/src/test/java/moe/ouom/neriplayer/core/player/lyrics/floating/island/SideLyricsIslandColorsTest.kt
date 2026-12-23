package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SideLyricsIslandColorsTest {
    @Test
    fun `lyrics stay readable for every cover on every screen behind the island`() {
        val screens = listOf(Color.BLACK, Color.DKGRAY, Color.GRAY, Color.WHITE, Color.RED, Color.BLUE, Color.YELLOW)
        for (material in SideIslandMaterial.entries) {
            for (cover in covers() + null) {
                val colors = sideIslandColors(cover, material)
                for (screen in screens) {
                    val seen = ColorUtils.compositeColors(colors.body, screen)
                    val contrast = ColorUtils.calculateContrast(colors.content, seen)
                    assertTrue("$material cover=$cover screen=$screen contrast=$contrast", contrast >= 4.5)
                }
            }
        }
    }

    @Test
    fun `the island keeps the hue of the cover`() {
        for (material in SideIslandMaterial.entries) {
            for (hue in 0 until 360 step 15) {
                val cover = ColorUtils.HSLToColor(floatArrayOf(hue.toFloat(), 0.7f, 0.6f))
                val body = ColorUtils.setAlphaComponent(sideIslandColors(cover, material).body, 0xFF)
                val difference = abs(hueOf(body) - hueOf(cover))
                assertTrue("$material hue=$hue difference=$difference", minOf(difference, 360f - difference) < 5f)
            }
        }
    }

    @Test
    fun `black and white covers stay neutral`() {
        for (material in SideIslandMaterial.entries) {
            listOf(Color.BLACK, Color.GRAY, Color.WHITE).forEach { cover ->
                val colors = sideIslandColors(cover, material)
                listOf(colors.body, colors.content, colors.handle).forEach { color ->
                    assertEquals(Color.red(color), Color.green(color))
                    assertEquals(Color.green(color), Color.blue(color))
                }
            }
        }
    }

    @Test
    fun `only glass lets the screen show through`() {
        val cover = Color.rgb(224, 160, 60)
        assertEquals(0xFF, Color.alpha(sideIslandColors(cover, SideIslandMaterial.Solid).body))
        assertTrue(Color.alpha(sideIslandColors(cover, SideIslandMaterial.LightGlass).body) < 0xB0)
        assertTrue(Color.alpha(sideIslandColors(cover, SideIslandMaterial.DarkGlass).body) < 0xB0)
        assertEquals(Color.BLACK, sideIslandColors(null, SideIslandMaterial.Solid).body)
    }

    private fun covers(): List<Int> = (0 until 360 step 10).flatMap { hue ->
        listOf(0f, 0.05f, 0.3f, 0.7f, 1f).flatMap { saturation ->
            listOf(0f, 0.2f, 0.5f, 0.8f, 1f).map { lightness ->
                ColorUtils.HSLToColor(floatArrayOf(hue.toFloat(), saturation, lightness))
            }
        }
    }

    private fun hueOf(color: Int): Float = FloatArray(3).also { ColorUtils.colorToHSL(color, it) }[0]
}
