package moe.ouom.neriplayer.core.player.lyrics.output

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ModLyricLineFeedTest {
    private var now = 0L
    private val feed = ModLyricLineFeed { now }
    private val lyrics = listOf(
        LyricEntry("first", 1_000L, 3_000L), LyricEntry("  ", 3_000L, 4_000L), LyricEntry("second", 4_000L, 6_000L, translation = "第二句")
    )

    private fun at(positionMs: Long, songKey: String = "a", offsetMs: Long = 0L, translations: Map<Int, LyricEntry> = emptyMap()): PlayingLyricLine? {
        now = positionMs
        feed.update(songKey, lyrics, translations, positionMs, offsetMs, 1f)
        return feed.line.value
    }

    @Test
    fun `nothing is worked out until a mod wants it`() {
        assertNull(at(1_500L))
        feed.wanted = true
        assertEquals("first", at(1_500L)?.entry?.text)
        feed.wanted = false
        assertNull(at(1_600L))
    }

    @Test
    fun `a line is sent once, and again after the position jumps`() {
        feed.wanted = true
        val first = at(1_500L)
        assertSame(first, at(2_500L))

        // 播放器没走时间，位置却跳了一大截
        feed.update("a", lyrics, translationsOf(), 1_100L, 0L, 1f)
        val afterSeek = feed.line.value
        assertNotSame(first, afterSeek)
        assertEquals("first", afterSeek?.entry?.text)
        assertEquals(1_100L, afterSeek?.positionMs)
    }

    @Test
    fun `an empty line counts as silence and is not sent over and over`() {
        feed.wanted = true
        val silence = at(3_200L)
        assertEquals(-1, silence?.index)
        assertNull(silence?.entry)
        assertSame(silence, at(3_600L))
        assertEquals(2, at(4_100L)?.index)
    }

    @Test
    fun `translations come from either place, and the offset or another song starts over`() {
        feed.wanted = true
        val own = at(4_500L)
        assertEquals("第二句", own?.translation)
        val separate = mapOf(2 to LyricEntry("another", 4_000L, 6_000L))
        assertEquals("another", at(4_600L, translations = separate)?.translation)
        val other = at(4_700L, songKey = "b", translations = separate)
        assertEquals("b", other?.songKey)
        val shifted = at(4_800L, songKey = "b", offsetMs = 200L, translations = separate)
        assertNotSame(other, shifted)
        assertEquals(200L, shifted?.offsetMs)
    }

    private fun translationsOf() = emptyMap<Int, LyricEntry>()
}
