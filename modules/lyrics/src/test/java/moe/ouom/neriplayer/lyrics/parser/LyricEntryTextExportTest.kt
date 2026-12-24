package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricEntryTextExportTest {
    private val plain = LyricEntry(text = "hello", startTimeMs = 61_230L, endTimeMs = 62_000L)
    private val emptyWords = LyricEntry(text = "ab", startTimeMs = 1_000L, endTimeMs = 1_600L, words = emptyList())
    private val timed = LyricEntry(
        text = "abcd",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        words = listOf(WordTiming(1_000L, 1_500L, charCount = 2), WordTiming(1_500L, 2_000L, charCount = 2))
    )

    @Test
    fun `lists without word timing are returned unchanged`() {
        val lines = listOf(plain, emptyWords)

        assertSame(lines, lines.flattenWordTimedEntries())
        assertEquals(emptyList<LyricEntry>(), emptyList<LyricEntry>().flattenWordTimedEntries())
    }

    @Test
    fun `flattening drops word timing but keeps plain lines`() {
        val flattened = listOf(plain, timed, emptyWords).flattenWordTimedEntries()

        assertSame(plain, flattened[0])
        assertEquals(timed.copy(words = null), flattened[1])
        assertNull(flattened[1].words)
        assertSame(emptyWords, flattened[2])
    }

    @Test
    fun `editable text uses one format for all lines so none is lost when it is read again`() {
        assertEquals("", emptyList<LyricEntry>().toEditableLyricsText())
        assertEquals("[01:01.23]hello\n[00:01.00]ab", listOf(plain, emptyWords).toEditableLyricsText())
        val mixed = listOf(emptyWords, timed, plain).toEditableLyricsText()
        assertTrue(mixed.contains("[1000,1000](1000,500,0)ab(1500,500,0)cd"))
        assertEquals(listOf(emptyWords, timed, plain).map { it.text to it.startTimeMs },
            parseNeteaseLyricsAuto(mixed).map { it.text to it.startTimeMs })
    }

    @Test
    fun `stored text keeps the lines without word timing when read again`() {
        val lines = listOf(timed, plain)

        assertEquals("[1000,1000](1000,500,0)ab(1500,500,0)cd\n[61230,770]hello", lines.toStoredLyricsText())
        assertEquals(lines, parseNeteaseLyricsAuto(lines.toStoredLyricsText()))
        assertEquals("[01:01.23]hello", listOf(plain).toStoredLyricsText())
    }

    @Test
    fun `empty word spans keep their timestamps and the last word takes the remainder`() {
        val line = timed.copy(words = listOf(
            WordTiming(0, 1, -2), WordTiming(1, 2, 1), WordTiming(2, 3, 0), WordTiming(3, 4, 1)
        ))
        assertEquals(
            "[1000,1000](0,1,0)(1,1,0)a(2,1,0)(3,1,0)bcd",
            listOf(line).toEditableLyricsText()
        )
    }

    @Test
    fun `oversized word length cannot overflow after a nonempty prefix`() {
        val line = timed.copy(words = listOf(
            WordTiming(0, 1, 2), WordTiming(1, 2, Int.MAX_VALUE), WordTiming(2, 3, 1)
        ))
        assertEquals("[1000,1000](0,1,0)ab(1,1,0)cd(2,1,0)", listOf(line).toEditableLyricsText())
    }

    @Test
    fun `export visits each timing once for a long karaoke line`() {
        val count = 2_048
        var visits = 0
        val words = object : AbstractList<WordTiming>() {
            override val size = count

            override fun get(index: Int): WordTiming {
                visits++
                return WordTiming(index.toLong(), index + 1L, 1)
            }
        }
        val line = timed.copy(text = "a".repeat(count), words = words)
        val result = listOf(line).toEditableLyricsText()

        assertEquals(count, result.count { it == 'a' })
        assertEquals(count, visits)
    }

    @Test
    fun `editor initial text falls back from preferred to displayed lyrics`() {
        fun initialText(
            matchedLyric: String? = null,
            preferred: String = "",
            wordTimed: Boolean = false,
            fallback: String? = null
        ) = resolveLyricsEditorInitialText(
            matchedLyric = matchedLyric,
            preferredNeteaseLyric = preferred,
            displayedLyricsText = "displayed",
            displayedHasWordTimedEntries = wordTimed,
            fallbackLyricsText = fallback
        )

        assertEquals("[00:01.00]matched", initialText(matchedLyric = "[00:01.00]matched", preferred = "preferred"))
        assertEquals("displayed", initialText(preferred = "preferred", wordTimed = true))
        assertEquals("preferred", initialText(preferred = "preferred", fallback = "fallback"))
        assertEquals("fallback", initialText(preferred = " ", fallback = "fallback"))
        assertEquals("displayed", initialText())
    }

    @Test
    fun `stored lyrics win over the remote preferred lyric even when cleared`() {
        assertEquals("[01:02.50]mine", resolvePreferredLyricContent("[1:02:50]mine", preferredNeteaseLyric = "remote"))
        assertEquals("", resolvePreferredLyricContent("", preferredNeteaseLyric = "remote"))
        assertEquals("remote", resolvePreferredLyricContent(null, preferredNeteaseLyric = "remote"))
        assertNull(resolvePreferredLyricContent(null, preferredNeteaseLyric = "  "))
    }
}
