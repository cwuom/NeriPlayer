package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.core.player.lyrics.align.LibraryLyricTiming
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.ui.component.lyrics.buildAdvancedSyncedLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimedLyricsForSavingTest {
    @Test
    fun `saved lyrics still show the lines that could not be timed`() {
        val written = lyrics("[00:01.00]你好\n[00:05.00]没唱\n[00:09.00]再见").copy(translatedLyrics = "[00:01.00]hello\n[00:09.00]bye")
        val entries = parseNeteaseLyricsAuto(written.lyrics)
        val alignment = LyricAlignment(listOf(sung(0, 2_000), sung(1, 6_000, trusted = false), sung(2, 10_000)), offsetMs = 1_000, timed = true)
        val timing = LibraryLyricTiming.Timed(0, applyLyricAlignment(entries, alignment, lyricOffsetMs = 0), 2, 3)

        val saved = timing.forSaving(listOf(written)) as SongLyricTiming.Timed

        val read = parseNeteaseLyricsAuto(saved.lyrics)
        assertEquals(listOf("你好", "没唱", "再见"), read.map { it.text })
        assertEquals(2_000L, read.first().words?.first()?.startTimeMs)
        assertEquals(listOf("hello", "bye"), parseNeteaseLyricsAuto(saved.translation!!).map { it.text })
        assertNull(saved.romanization)
        // 播放页拿到的是存下来的全文，自己再读一遍
        val shown = buildAdvancedSyncedLyrics(saved.lyrics, saved.translation, read, emptyList())
        assertEquals(3, shown.lines.size)
    }

    @Test
    fun `a translation written between the lines is not lost`() {
        val written = lyrics("[00:01.00]你好\n[00:01.00]hello\n[00:05.00]再见\n[00:05.00]bye")
        val entries = parseNeteaseLyricsAuto(written.lyrics)
        val sungLines = entries.indices.filter { entries[it].text in setOf("你好", "再见") }
        val alignment = LyricAlignment(sungLines.mapIndexed { index, entry -> sung(entry, 2_000 + index * 4_000) }, offsetMs = 1_000, timed = true)
        val timing = LibraryLyricTiming.Timed(0, applyLyricAlignment(entries, alignment, lyricOffsetMs = 0), 2, 2)

        val saved = timing.forSaving(listOf(written)) as SongLyricTiming.Timed

        assertEquals(listOf("你好", "再见"), parseNeteaseLyricsAuto(saved.lyrics).map { it.text })
        assertEquals(listOf("hello" to 2_000L, "bye" to 6_000L), parseNeteaseLyricsAuto(saved.translation!!).map { it.text to it.startTimeMs })
        // 另外给了译文的，以那份为准，不重复
        val both = timing.forSaving(listOf(written.copy(translatedLyrics = "[00:01.00]hi"))) as SongLyricTiming.Timed
        assertEquals(listOf("hi", "bye"), parseNeteaseLyricsAuto(both.translation!!).map { it.text })
    }

    private fun sung(entry: Int, startMs: Int, trusted: Boolean = true) = AlignedLyricLine(
        entryIndex = entry, unitEnds = intArrayOf(1, 2), startMs = intArrayOf(startMs, startMs + 300),
        endMs = intArrayOf(startMs + 300, startMs + 600), trusted = trusted
    )
}
