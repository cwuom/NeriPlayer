package moe.ouom.neriplayer.core.player.lyrics.floating

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FloatingLyricsContentSourceTest {
    private val source = FloatingLyricsContentSource()
    private val lyrics = listOf(
        LyricEntry("first", 1000L, 2000L),
        LyricEntry("   ", 2000L, 3000L),
        LyricEntry("second", 3000L, 4000L),
        LyricEntry("third", 4000L, 5000L)
    )

    @Test
    fun `a break tells how long it lasts even after seeking to another break`() {
        val source = FloatingLyricsContentSource()
        val lyrics = listOf(LyricEntry("first", 10_000L, 12_000L), LyricEntry("second", 40_000L, 42_000L))
        fun silenceAt(positionMs: Long): Long? {
            source.update("song", lyrics, emptyMap(), positionMs, offsetMs = 0L)
            assertNull(source.content.value.lyric)
            return source.content.value.silenceMs
        }

        assertEquals(8_000L, silenceAt(2_000L))
        assertEquals(2_000L, silenceAt(38_000L))
        assertEquals(20_000L, silenceAt(20_000L))
        assertEquals(19_000L, silenceAt(21_000L))
        assertNull(silenceAt(60_000L))
    }

    @Test
    fun `blank rows also count down and a long break stays folded until the next line`() {
        val lines = listOf(LyricEntry("first", 0, 1_000), LyricEntry(" ", 1_000, 5_000), LyricEntry("last", 5_000, 6_000))
        source.update("song", lines, emptyMap(), 500, 0)
        source.update("song", lines, emptyMap(), 2_000, 0)
        assertEquals(3_000L, source.content.value.silenceMs)
        assertNull(source.content.value.islandLine)
        source.update("song", lines, emptyMap(), 4_000, 0)
        assertEquals(1_000L, source.content.value.silenceMs)
        assertNull(source.content.value.islandLine)
    }

    @Test
    fun `seeking just past a line clears the island while horizontal lyrics keep it a little longer`() {
        val lines = listOf(LyricEntry("first", 0, 1_000), LyricEntry("last", 5_000, 7_000))
        fun contentAt(positionMs: Long, fromSeek: Boolean = false): FloatingLyricsContent {
            source.update("song", lines, emptyMap(), positionMs, 0, fromSeek)
            return source.content.value
        }
        contentAt(500)
        assertEquals(lines.first(), contentAt(1_500).islandLine)

        val sought = contentAt(2_000, fromSeek = true)
        assertEquals("first", sought.lyric)
        assertNull(sought.islandLine)
        assertSame(sought, contentAt(2_300))
        assertNull(contentAt(4_000).islandLine)

        assertEquals(lines.first(), contentAt(800, fromSeek = true).islandLine)
    }

    @Test
    fun `the current line keeps its word times and follows offset changes`() {
        val source = FloatingLyricsContentSource()
        val line = LyricEntry("微笑", 1_000L, 3_000L, words = listOf(WordTiming(1_000L, 2_000L, 1), WordTiming(2_000L, 3_000L, 1)))
        val lyrics = listOf(line)

        source.update("song", lyrics, emptyMap(), positionMs = 1_500L, offsetMs = 0L)
        assertEquals(line, source.content.value.line)

        source.update("song", lyrics, emptyMap(), positionMs = 1_500L, offsetMs = 300L)
        assertEquals(300L, source.content.value.offsetMs)
    }

    @Test
    fun `window applies offsets skips blank previews and reuses unchanged content`() {
        val translations = mapOf(0 to LyricEntry("第一句", 1000L, 2000L))
        source.update("song", lyrics, translations, 500L, 600L)
        val content = source.content.value
        assertEquals(
            FloatingLyricsContent("song", "first", "第一句", "second", "third", lyrics.first(), 600L),
            content
        )
        repeat(1000) { source.update("song", lyrics, translations, 1100L + it, 0L) }
        // Seek back into the first sentence, then verify progress ticks retain the same snapshot instance.
        source.update("song", lyrics, translations, 1100L, 0L)
        val active = source.content.value
        repeat(800) { source.update("song", lyrics, translations, 1100L + it, 0L) }
        assertSame(active, source.content.value)
        assertEquals(content.copy(offsetMs = 0L), active)
    }

    @Test
    fun `seeks gaps and final sentence never retain old previews`() {
        source.update("song", lyrics, emptyMap(), 500L, 0L)
        assertNull(source.content.value.lyric)
        source.update("song", lyrics, emptyMap(), 3100L, 0L)
        assertEquals("second", source.content.value.lyric)
        assertEquals("third", source.content.value.nextLyric)
        assertNull(source.content.value.secondNextLyric)
        source.update("song", lyrics, emptyMap(), 2100L, 0L)
        assertNull(source.content.value.lyric)
        assertNull(source.content.value.nextLyric)
        source.update("song", lyrics, emptyMap(), 4000L, 0L)
        assertEquals("third", source.content.value.lyric)
        assertNull(source.content.value.nextLyric)
        source.update("song", lyrics, emptyMap(), 6501L, 0L)
        assertNull(source.content.value.lyric)
    }

    @Test
    fun `repeated text still advances preview and late translations update atomically`() {
        val repeated = listOf(
            LyricEntry("same", 1000L, 2000L), LyricEntry("same", 2000L, 3000L),
            LyricEntry("last", 3000L, 4000L)
        )
        source.update("song", repeated, emptyMap(), 1000L, 0L)
        assertEquals("same", source.content.value.nextLyric)
        source.update("song", repeated, emptyMap(), 2000L, 0L)
        assertEquals("last", source.content.value.nextLyric)
        source.update("song", repeated, mapOf(1 to LyricEntry("译文", 2000L, 3000L)), 2000L, 0L)
        assertEquals(FloatingLyricsContent("song", "same", "译文", "last"), source.content.value.copy(line = null))
    }

    @Test
    fun `switching timeline or song clears all previous sentence data`() {
        source.update("old", lyrics, emptyMap(), 1000L, 0L)
        source.clear()
        assertEquals(FloatingLyricsContent(), source.content.value)
        source.clear()
        source.update("new", emptyList(), emptyMap(), 1000L, 0L)
        assertEquals(FloatingLyricsContent(songKey = "new"), source.content.value)
        source.update("new", lyrics, emptyMap(), 1000L, 0L)
        assertEquals("new", source.content.value.songKey)
    }

    @Test
    fun `delay applies to a floating line that starts at zero`() {
        val intro = listOf(LyricEntry("intro", 0L, 1_000L))
        source.update("song", intro, emptyMap(), 300L, -500L)
        assertNull(source.content.value.lyric)
        source.update("song", intro, emptyMap(), 500L, -500L)
        assertEquals("intro", source.content.value.lyric)
    }

    @Test
    fun `offset arithmetic saturates at both time limits`() {
        source.update("song", lyrics, emptyMap(), Long.MAX_VALUE, 1000L)
        assertNull(source.content.value.lyric)
        source.update("song", lyrics, emptyMap(), Long.MIN_VALUE, -1000L)
        assertNull(source.content.value.lyric)
        assertEquals(Long.MAX_VALUE, source.content.value.silenceMs)
    }
}
