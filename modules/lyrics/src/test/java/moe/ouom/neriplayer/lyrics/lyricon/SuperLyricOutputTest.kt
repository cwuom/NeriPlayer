package moe.ouom.neriplayer.lyrics.lyricon

import com.hchen.superlyricapi.Publisher.PublishResult
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.output.LyriconLyricsLoader
import moe.ouom.neriplayer.lyrics.output.LyriconPlaybackOutput
import moe.ouom.neriplayer.lyrics.output.LyriconPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuperLyricOutputTest {
    private val module = FakeModule()

    @Test
    fun `a module that follows the song gets every line once`() = runTest {
        val output = output()

        output.updateSong(song(), LINES, mapOf(1 to entry("translated", 2_000)), 0L)
        runCurrent()
        listOf(0L, 1_000L, 2_500L).forEach(output::updatePosition)
        advanceUntilIdle()

        val lyric = module.published.single()
        assertEquals(listOf("7", "Song", "Artist", "Album"), listOf(lyric.id, lyric.title, lyric.artist, lyric.album))
        assertEquals(60_000L, lyric.duration)
        assertEquals(
            listOf(Line("first", 600, 1_600), Line("second", 1_600, 2_600, null, "translated", null)),
            lyric.lines,
        )
    }

    @Test
    fun `an older module gets one line at a time`() = runTest {
        module.wholeSong = false
        val output = output()

        output.updateSong(song(), LINES, mapOf(1 to entry("translated", 2_000)), 0L)
        runCurrent()
        listOf(0L, 1_000L, 1_500L, 2_000L, 1_200L).forEach(output::updatePosition)
        runCurrent()

        assertEquals(
            listOf(
                listOf(Line("first", 1_000, 2_000)),
                listOf(Line("second", 2_000, 3_000, null, "translated", null)),
                listOf(Line("first", 1_000, 2_000)),
            ),
            module.published.map { it.lines },
        )
    }

    @Test
    fun `the lyric offset moves the lines for a module that follows the song`() = runTest {
        val output = output()
        val words = listOf(WordTiming(1_000, 1_400, 2), WordTiming(1_400, 2_000, 3))

        output.updateSong(song(), listOf(entry("first", 1_000).copy(words = words)), emptyMap(), 300L)
        runCurrent()

        val expected = Line("first", 300, 1_300, listOf(Word("fi", 300, 700), Word("rst", 700, 1_300)), null, null)
        assertEquals(listOf(expected), module.published.single().lines)
    }

    @Test
    fun `lines never start before the song or end before they start`() {
        val lines = superLyricLines(
            listOf(entry("late", 5_000).copy(endTimeMs = Long.MAX_VALUE), entry("early", 100).copy(endTimeMs = 50)),
            emptyMap(),
            200L,
        )

        assertEquals(listOf(Line("early", 0, 0), Line("late", 4_400, Long.MAX_VALUE)), lines)
    }

    @Test
    fun `words past the end of the line are left out`() {
        val words = listOf(WordTiming(0, 10, 3), WordTiming(10, 20, 4), WordTiming(20, 30, 2))

        assertEquals(
            listOf(TimedLyricWord("fir", 0, 10), TimedLyricWord("st", 20, 30)),
            entry("first", 0).copy(words = words).timedWords(),
        )
    }

    @Test
    fun `a changed offset is sent once the slider rests`() = runTest {
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()

        output.setLyricOffset(0L)
        listOf(100L, 200L, 500L).forEach { offset ->
            output.setLyricOffset(offset)
            advanceTimeBy(100)
        }
        assertEquals(1, module.published.size)
        advanceUntilIdle()

        assertEquals(listOf(600L, 100L), module.published.map { it.lines.first().start })
    }

    @Test
    fun `an older module does not get the whole song when the offset changes`() = runTest {
        module.wholeSong = false
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()

        output.setLyricOffset(500L)
        advanceUntilIdle()

        assertTrue(module.published.isEmpty())
    }

    @Test
    fun `the song is sent again until the media session shows it`() = runTest {
        module.results += List(2) { PublishResult.REJECTED_TRACK_MISMATCH }
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        advanceUntilIdle()

        assertEquals(3, module.published.size)
    }

    @Test
    fun `a title that never matches is not sent forever`() = runTest {
        module.results += List(50) { PublishResult.REJECTED_TRACK_MISMATCH }
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        advanceUntilIdle()

        assertEquals(5, module.published.size)
    }

    @Test
    fun `lyrics the module could not take for a moment are shown for the same song`() = runTest {
        module.results += List(2) { PublishResult.SERVICE_UNAVAILABLE }
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        advanceUntilIdle()

        assertEquals(listOf("first", "second"), module.shownLines())
        assertEquals(3, module.published.size)
    }

    @Test
    fun `a module that stays away is asked less and less and then left alone`() = runTest {
        module.results += List(50) { PublishResult.SERVICE_UNAVAILABLE }
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        val attempts = List(6) {
            advanceTimeBy(2_000)
            module.published.size
        }
        advanceUntilIdle()

        assertEquals(listOf(2, 3, 3, 4, 4, 4), attempts)
        assertEquals(5, module.published.size)
    }

    @Test
    fun `switching the output off stops the attempts`() = runTest {
        module.results += PublishResult.SERVICE_UNAVAILABLE
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()
        output.release()
        advanceUntilIdle()

        assertEquals(1, module.published.size)
    }

    @Test
    fun `the next song stops the attempts for the previous one`() = runTest {
        module.results += PublishResult.REJECTED_TRACK_MISMATCH
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()
        output.updateSong(song().copy(id = 8, customName = "Renamed", customArtist = "Someone"), LINES, emptyMap(), 0L)
        advanceUntilIdle()

        assertEquals(listOf("7", "8"), module.published.map { it.id })
        assertEquals(listOf("Renamed", "Someone"), module.published.last().let { listOf(it.title, it.artist) })
    }

    @Test
    fun `lyrics of the previous song do not run along with the next one`() = runTest {
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()

        output.updateSong(song().copy(id = 8), null, emptyMap(), 0L)
        output.updateSong(song().copy(id = 8), null, emptyMap(), 0L)
        runCurrent()

        assertEquals(1, module.cleared)
    }

    @Test
    fun `an older module keeps the last line until the next song has lyrics`() = runTest {
        module.wholeSong = false
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()
        output.updatePosition(1_000L)
        runCurrent()

        output.updateSong(song().copy(id = 8), null, emptyMap(), 0L)
        runCurrent()

        assertEquals(1, module.published.size)
        assertEquals(0, module.cleared)
    }

    @Test
    fun `an older module gets the line for a position that came before its answer`() = runTest {
        module.wholeSong = false
        val output = output()

        output.updateSong(song(), LINES, emptyMap(), 0L)
        output.updatePosition(2_500L)
        advanceUntilIdle()

        assertEquals("second", module.published.single().lines.single().text)
    }

    @Test
    fun `a missing module is asked once per song`() = runTest {
        module.installed = false
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        repeat(5) {
            advanceTimeBy(5_001)
            output.updatePosition(1_000L)
        }
        advanceUntilIdle()
        assertEquals(1, module.asked)

        output.updateSong(song().copy(id = 8), LINES, emptyMap(), 0L)
        advanceUntilIdle()
        assertEquals(2, module.asked)
    }

    @Test
    fun `lyrics that are too large lose the words first and then the translation`() = runTest {
        module.results += List(2) { PublishResult.PAYLOAD_TOO_LARGE }
        val output = output()
        val words = listOf(WordTiming(1_000, 2_000, 5))

        output.updateSong(song(), listOf(entry("first", 1_000).copy(words = words)), mapOf(0 to entry("eins", 1_000)), 0L)
        advanceUntilIdle()

        assertEquals(
            listOf(
                Line("first", 600, 1_600, listOf(Word("first", 600, 1_600)), "eins", null),
                Line("first", 600, 1_600, null, "eins", null),
                Line("first", 600, 1_600),
            ),
            module.published.map { it.lines.single() },
        )
    }

    @Test
    fun `lyrics too long to send at once are shown line by line`() = runTest {
        module.maxLines = 500
        val output = output()
        output.updateSong(song(), LONG_LYRICS, mapOf(250 to entry("translated", 250_000)), 100L)
        output.updatePosition(250_000L)
        advanceUntilIdle()
        // 模块自己看媒体进度，所以偏移和提前量要算进这一行的时间里
        assertEquals(listOf(Line("line 250", 249_500, 250_500, null, "translated", null)), module.shown?.lines)

        val sent = module.published.size
        output.updatePosition(250_900L)
        advanceUntilIdle()
        assertEquals("the same line is not sent twice", sent, module.published.size)

        val shown = listOf(251_000L, 1_190_000L, 10_000L).map { position ->
            output.updatePosition(position)
            advanceUntilIdle()
            module.shownLines()
        }
        assertEquals(listOf(listOf("line 251"), listOf("line 1190"), listOf("line 10")), shown)
        assertEquals("each only takes one more", sent + 3, module.published.size)
    }

    @Test
    fun `a line that could not be sent does not take the following ones with it`() = runTest {
        module.maxLines = 500
        val output = output()
        output.updateSong(song(), LONG_LYRICS, emptyMap(), 0L)
        output.updatePosition(250_000L)
        advanceUntilIdle()

        module.results += PublishResult.SERVICE_UNAVAILABLE
        output.updatePosition(251_000L)
        advanceUntilIdle()
        assertEquals(listOf("line 250"), module.shownLines())
        output.updatePosition(252_000L)
        advanceUntilIdle()

        assertEquals(listOf("line 252"), module.shownLines())
    }

    @Test
    fun `a changed offset moves the next line of lyrics that are shown line by line`() = runTest {
        module.maxLines = 500
        val output = output()
        output.updateSong(song(), LONG_LYRICS, emptyMap(), 0L)
        output.updatePosition(250_000L)
        advanceUntilIdle()

        output.setLyricOffset(1_000L)
        output.updatePosition(251_000L)
        advanceUntilIdle()

        assertEquals(listOf(Line("line 251", 249_600, 250_600)), module.shown?.lines)
    }

    @Test
    fun `a long song is taken away and no longer followed once the next one starts`() = runTest {
        module.maxLines = 500
        val output = output()
        output.updateSong(song(), LONG_LYRICS, emptyMap(), 0L)
        output.updatePosition(250_000L)
        advanceUntilIdle()

        val next = song().copy(id = 8)
        output.updateSong(next, null, emptyMap(), 0L)
        advanceUntilIdle()
        assertNull(module.shown)
        output.updateSong(next, LINES, emptyMap(), 0L)
        output.updatePosition(600_000L)
        advanceUntilIdle()

        assertEquals("8", module.shown?.id)
        assertEquals(listOf("first", "second"), module.shownLines())
    }

    @Test
    fun `nothing is sent without the module or without lyrics`() = runTest {
        module.installed = false
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        output.updatePosition(1_500L)
        advanceUntilIdle()
        module.installed = true
        output.updateSong(song(), null, emptyMap(), 0L)
        output.updateSong(song(), emptyList(), emptyMap(), 0L)
        output.setLyricOffset(100L)
        output.release()
        advanceUntilIdle()

        assertTrue(module.published.isEmpty())
        assertEquals(0, module.cleared)
    }

    @Test
    fun `lyrics are cleared when they are gone or the output is switched off`() = runTest {
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()

        output.updateSong(song(), null, emptyMap(), 0L)
        runCurrent()
        assertEquals("loading lyrics keep the shown ones", 0, module.cleared)
        output.updateSong(song(), emptyList(), emptyMap(), 0L)
        runCurrent()
        assertEquals(1, module.cleared)

        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()
        output.release()
        output.release()
        runCurrent()
        assertEquals(2, module.cleared)
    }

    @Test
    fun `emptying the queue takes the lyrics away and does not bring them back`() = runTest {
        val controller = LyriconController(superLyric = output())
        controller.setEnabled(true)
        val playback = LyriconPlaybackOutput(
            loader = LyriconLyricsLoader { _, _, publish -> publish(LINES, emptyList(), null) },
            stableKey = { it.id.toString() },
            sameIdentity = { song, current -> song.id == current?.id },
            sink = ControllerOutputSink(controller),
        )
        // 清空时偏移会归零，偏移变了要重发，正是这一步把歌词带了回来
        val preferences = LyriconPreferences(enabled = true, cloudMusicOffsetMs = 1_000L)
        playback.publishSong(song())
        playback.syncSong(this, song(), preferences)
        advanceUntilIdle()
        assertEquals(listOf("first", "second"), module.shownLines())

        playback.publishSong(null)
        playback.syncSong(this, null, preferences)
        advanceUntilIdle()

        assertNull(module.shown)
    }

    @Test
    fun `lyrics still being prepared when the output is switched off do not appear afterwards`() = runTest {
        val controller = LyriconController(superLyric = output())
        controller.setEnabled(true)
        // 准备歌词时会读翻译，正好在这时候关掉
        val translations = object : AbstractList<LyricEntry>() {
            override val size = 1
            override fun get(index: Int): LyricEntry {
                controller.setEnabled(false)
                return entry("translated", 1_000)
            }
        }

        controller.updateSong(song(), LINES, translations)
        advanceUntilIdle()

        assertNull(module.shown)
    }

    @Test
    fun `lyrics the module failed to clear are cleared the next time`() = runTest {
        val output = output()
        output.updateSong(song(), LINES, emptyMap(), 0L)
        runCurrent()

        module.failure = IllegalStateException("busy")
        output.release()
        runCurrent()
        assertEquals("the lyrics are still there", 0, module.cleared)
        module.failure = null
        repeat(2) { output.release() }
        runCurrent()

        assertEquals(1, module.cleared)
    }

    @Test
    fun `a module that throws does not break later songs`() = runTest {
        val output = output()
        module.failure = IllegalStateException("gone")
        output.updateSong(song(), LINES, emptyMap(), 0L)
        advanceUntilIdle()
        module.failure = null
        output.updateSong(song().copy(durationMs = -1), LINES, emptyMap(), 0L)
        advanceUntilIdle()

        assertEquals(0L, module.published.single().duration)
    }

    @Test
    fun `a line without word times has no words`() {
        assertNull(superLyricLines(LINES, emptyMap(), 0L).first().words)
    }

    private fun TestScope.output() = SuperLyricOutput(module, StandardTestDispatcher(testScheduler))

    private class FakeModule : SuperLyricModule {
        var installed = true
        var wholeSong = true
        var failure: Exception? = null
        val results = ArrayDeque<PublishResult>()
        val published = mutableListOf<Lyric>()
        var cleared = 0
        var asked = 0
        var maxLines = Int.MAX_VALUE

        /** 最后一次收下、还没撤掉的歌词 */
        var shown: Lyric? = null
            private set

        fun shownLines(): List<String>? = shown?.lines?.map { it.text }

        override fun isInstalled(): Boolean {
            asked++
            return installed
        }

        override fun tracksWholeSong() = wholeSong

        override fun publish(lyric: Lyric): PublishResult {
            failure?.let { throw it }
            published += lyric
            val tooLong = lyric.lines.size > maxLines
            val result = if (tooLong) PublishResult.PAYLOAD_TOO_LARGE else results.removeFirstOrNull() ?: PublishResult.OK
            if (result == PublishResult.OK) shown = lyric
            return result
        }

        override fun clear() {
            failure?.let { throw it }
            cleared++
            shown = null
        }
    }

    private companion object {
        val LINES = listOf(entry("first", 1_000), entry("second", 2_000))

        /** 每行一秒 */
        val LONG_LYRICS = List(1_200) { entry("line $it", it * 1_000L) }

        fun entry(text: String, start: Long) = LyricEntry(text = text, startTimeMs = start, endTimeMs = start + 1_000)

        fun song() = SongItem(
            id = 7, name = "Song", artist = "Artist", album = "Album", albumId = 0, durationMs = 60_000, coverUrl = null,
        )
    }
}
