package moe.ouom.neriplayer.ui.car

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarMetricsTest {
    private val base = Density(1f, 1f)

    private fun heightDp(width: Int, height: Int, density: Density = base) = height / carDensity(width, height, density).density

    @Test
    fun `the density a head unit reports does not change the size of the buttons`() {
        val small = carDensity(1024, 600, Density(1f, 1f)).density
        val large = carDensity(1024, 600, Density(1.5f, 1f)).density
        assertEquals(small, large, 0.01f)
    }

    @Test
    fun `small landscape screens keep room for the player`() {
        listOf(800 to 480, 1024 to 600, 1280 to 480).forEach { (width, height) ->
            assertTrue("$width x $height", heightDp(width, height) >= 419f)
        }
    }

    @Test
    fun `a large screen shows more instead of only growing`() {
        assertTrue(heightDp(2560, 1600) > heightDp(1024, 600))
        assertTrue(heightDp(3840, 2160) <= 601f)
    }

    @Test
    fun `square and upright screens put the player below`() {
        assertTrue(isWideCarScreen(1024, 600))
        assertFalse(isWideCarScreen(768, 768))
        assertFalse(isWideCarScreen(1080, 1920))
    }

    /** 以前 1199×1000 的播放键是 125 像素，1200×1000 就跳到 150 像素 */
    @Test
    fun `one more pixel of width never makes the buttons jump`() {
        listOf(600, 1000, 1440).forEach { height ->
            (height / 2..height * 2).zipWithNext { width, next ->
                val change = carDensity(next, height, base).density / carDensity(width, height, base).density
                assertEquals("$width x $height", 1f, change, 0.005f)
            }
        }
    }

    @Test
    fun `screens that are clearly wide or upright keep the size they had`() {
        assertEquals(600 / 420f, carDensity(1024, 600, base).density, 0.001f)
        assertEquals(1080 / 660f, carDensity(1080, 1920, Density(1f, 1f)).density, 0.001f)
        assertEquals(768 / 664f, carDensity(768, 768, base).density, 0.001f)
    }

    @Test
    fun `a window near the limit does not move the player back and forth`() {
        val layout = CarLayoutMemory()
        assertTrue(layout.next(1200, 1000))
        assertTrue("a little narrower", layout.next(1180, 1000))
        assertFalse(layout.next(1140, 1000))
        assertFalse("a little wider", layout.next(1220, 1000))
        assertTrue(layout.next(1260, 1000))
    }

    @Test
    fun `an upright screen keeps enough width for a song row`() {
        val density = carDensity(1080, 1920, base).density
        assertTrue(1080 / density >= 479f)
    }

    @Test
    fun `a huge font setting cannot push the buttons apart`() = assertEquals(1.2f, carDensity(1024, 600, Density(1f, 2f)).fontScale, 0f)

    @Test
    fun `a window without a size keeps the density it had`() = assertEquals(base, carDensity(0, 0, base))
}
