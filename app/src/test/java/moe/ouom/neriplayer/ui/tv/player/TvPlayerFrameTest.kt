package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPlayerFrameTest {
    private val edge = 48.dp

    private fun assertFits(width: Dp, height: Dp) {
        val frame = tvPlayerFrame(width, height, edge)
        assertTrue("$width x $height", frame.center - frame.block / 2 >= edge - 0.1.dp)
        assertTrue("$width x $height", frame.cover <= frame.block)
        assertTrue("$width x $height", frame.lyricsStart >= frame.center + frame.block / 2 + 39.9.dp)
        assertTrue("$width x $height", width - edge - frame.lyricsStart >= 300.dp)
        assertTrue("$width x $height", frame.cover + 254.dp <= height || frame.cover == 132.dp)
    }

    @Test
    fun `every wide screen keeps the block and the lyrics apart`() {
        assertFits(960.dp, 540.dp)
        assertFits(1176.dp, 540.dp)
        assertFits(720.dp, 540.dp)
        assertFits(1280.dp, 540.dp)
    }

    /** 4:3 的屏幕封面小，按钮跟着缩，不然会比封面宽出一截 */
    @Test
    fun `buttons shrink with a narrow block`() {
        assertEquals(1f, tvPlayerFrame(960.dp, 540.dp, edge).buttonScale)
        assertTrue(tvPlayerFrame(720.dp, 540.dp, edge).buttonScale in 0.85f..0.95f)
    }

    @Test
    fun `an upright screen stacks everything at full button size`() {
        val frame = tvPlayerFrame(720.dp, 1280.dp, edge)
        assertFalse(frame.wide)
        assertEquals(360.dp, frame.center)
        assertEquals(560.dp, frame.block)
        assertEquals(1f, frame.buttonScale)
    }

    @Test
    fun `lyrics stay readable from the sofa and never grow without end`() {
        listOf(720.dp to 540.dp, 960.dp to 540.dp, 1600.dp to 540.dp, 720.dp to 1280.dp).forEach { (width, height) ->
            assertTrue(tvPlayerFrame(width, height, edge).lyricSize in 26f..36f)
        }
    }

    @Test
    fun `a light theme lends the page its accent for dark backgrounds`() {
        val light = lightColorScheme(primary = Color(0xFF103050), inversePrimary = Color(0xFFA0C8FF))
        val dark = darkColorScheme(primary = Color(0xFFB0D0FF))
        assertEquals(Color(0xFFA0C8FF), tvPlayerColors(light).primary)
        assertEquals(Color(0xFFB0D0FF), tvPlayerColors(dark).primary)
        assertEquals(Color.White, tvPlayerColors(light).onSurface)
    }
}
