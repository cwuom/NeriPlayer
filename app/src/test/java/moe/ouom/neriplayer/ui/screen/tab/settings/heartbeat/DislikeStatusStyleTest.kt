package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.hct.Hct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Material You 状态色：主色来自壁纸或封面，什么颜色都可能出现，逐个色相验证。 */
class DislikeStatusStyleTest {

    private val coloured = listOf(DislikeStatus.PERMANENT, DislikeStatus.COUNT, DislikeStatus.DATE)
    private val primaries = (0 until 360 step 10).map { Color(Hct.from(it.toDouble(), 48.0, 60.0).toInt()) }

    @Test
    fun `status hues stay apart for every primary colour`() {
        for (primary in primaries) for (dark in listOf(true, false)) {
            val hues = coloured.map { Hct.fromInt(materialStatusColors(it, primary, dark).accent.toArgb()).hue }
            for (i in hues.indices) for (j in i + 1 until hues.size) {
                val distance = hueDistance(hues[i], hues[j])
                assertTrue("primary=$primary dark=$dark hues=$hues", distance >= 35.0)
            }
        }
    }

    @Test
    fun `badge text is readable on its container for every primary colour`() {
        for (primary in primaries) for (dark in listOf(true, false)) for (status in coloured) {
            val colors = materialStatusColors(status, primary, dark)
            assertTrue("$status on $primary", contrast(colors.onContainer, colors.container) >= 4.5f)
        }
    }

    @Test
    fun `grey palettes keep the semantic hues`() {
        val grey = materialStatusColors(DislikeStatus.PERMANENT, Color(0xFF777777), dark = true)
        val white = materialStatusColors(DislikeStatus.PERMANENT, Color.White, dark = true)
        assertEquals(white, grey)
    }

    private fun hueDistance(a: Double, b: Double): Double = kotlin.math.abs(a - b).let { minOf(it, 360.0 - it) }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
