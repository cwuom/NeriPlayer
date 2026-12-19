package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LyricReadingTest {
    private fun reading(vararg confidence: Float) =
        LyricReading(LyricAlignment(emptyList(), offsetMs = null, timed = false), confidence)

    @Test
    fun `the reading that sounds more like the song wins`() {
        val mandarin = reading(0.05f, 0.08f, 0.02f)
        val cantonese = reading(0.20f, 0.15f, 0.30f)
        assertSame(cantonese, likelierReading(mandarin, cantonese))
        assertSame(mandarin, likelierReading(mandarin, reading(0.01f, 0.02f, 0.01f)))
    }

    @Test
    fun `one line that cannot be heard does not decide`() {
        val cantonese = reading(0.0f, 0.30f, 0.30f, 0.30f, 0.30f, 0.30f)
        assertSame(cantonese, likelierReading(reading(0.04f, 0.04f, 0.04f, 0.04f, 0.04f, 0.04f), cantonese))
    }

    @Test
    fun `mandarin is kept when there is nothing to compare`() {
        val only = reading(0.1f)
        assertSame(only, likelierReading(only, null))
        assertSame(only, likelierReading(null, only))
        assertSame(only, likelierReading(only, reading(0.1f)))
        assertNull(likelierReading(null, null))
    }
}
