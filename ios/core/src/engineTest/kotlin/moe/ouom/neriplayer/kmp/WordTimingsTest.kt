package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.engine.lyrics.WordCalibration
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.lyrics.HeardSong
import moe.ouom.neriplayer.kmp.lyrics.HeardTimes
import moe.ouom.neriplayer.kmp.lyrics.LyricReader
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.lyrics.WordTimings
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan

class WordTimingsTest {
    /** 每个字都有一个音 */
    private object Reader : LyricReader {
        override fun pronounce(text: String, unitEnds: IntArray, language: Int): IntArray? =
            if (language == CANTONESE) null else IntArray(unitEnds.size * 2) { 1 }
    }

    /** 每行从 [starts] 开始唱，一个字 200 毫秒 */
    private class Heard(private val starts: List<Int>, private val offsetMs: Int?, private val trusted: Boolean = true) : HeardSong {
        override fun time(plan: LyricAlignPlan): HeardTimes {
            val units = plan.unitEnds.size
            val times = IntArray(units * 2)
            plan.lineEnds.forEachIndexed { line, end ->
                val from = if (line == 0) 0 else plan.lineEnds[line - 1]
                for (unit in from until end) {
                    times[unit] = starts[line] + (unit - from) * 200
                    times[units + unit] = times[unit] + 200
                }
            }
            return HeardTimes(times, FloatArray(plan.lineEnds.size) { 0.9f }, BooleanArray(plan.lineEnds.size) { trusted }, offsetMs)
        }
    }

    private fun timings(limit: Int = 10) = WordTimings(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()), limit) { 1 }

    private suspend fun WordTimings.listen(lyrics: Lyrics, heard: HeardSong) =
        request(lyrics).let { align(it, assertNotNull(plan(it, Reader)), heard, "song", "model") }

    private val lyrics = LyricsAssembler.fromText(
        "[00:10.00]你好吗\n[00:15.00]我很好\n[00:21.00]再见了", 30_000, translation = "[00:10.00]How are you\n[00:15.00]I am fine", romanized = "[00:10.00]ni hao ma"
    )

    @Test
    fun aFullStoreIsNoticedBeforeAnythingIsPushedOut() = runTest {
        val timings = timings(limit = 1)
        assertTrue(timings.hasRoom())
        timings.listen(lyrics, Heard(listOf(4_000, 12_000, 20_000), 0))
        assertFalse(timings.hasRoom())
        timings.clear()
        assertTrue(timings.hasRoom())
    }

    @Test
    fun wordsReplaceWholeLinesAndKeepTranslations() = runTest {
        val timings = timings()
        val request = timings.request(lyrics)
        assertFalse(request.hasWords)
        assertTrue(request.hasOffset)
        val times = assertNotNull(timings.listen(lyrics, Heard(listOf(10_500, 15_500, 21_500), 500)))
        assertTrue(times.usable)
        val shown = assertNotNull(timings.apply(request, times, "song", "model", offsetMs = 1_000)).lyrics
        assertEquals(listOf("你好吗", "我很好", "再见了"), shown.lines.map { it.text })
        assertEquals(listOf(11_500L, 11_700L, 11_900L), shown.lines[0].words.map { it.startMs })
        assertEquals(listOf("How are you", "I am fine", null), shown.lines.map { it.translation })
        assertEquals("ni hao ma", shown.lines[0].romanized)
    }

    @Test
    fun resultsAreKeptWithTheOffsetTheyWereFirstShownAt() = runTest {
        val timings = timings()
        val request = timings.request(lyrics)
        val times = assertNotNull(timings.listen(lyrics, Heard(listOf(10_500, 15_500, 21_500), 500)))
        timings.apply(request, times, "song", "model", offsetMs = 1_000)
        // 之后用户再调偏移，字的时间不跟着变，由界面整体移动
        val stored = assertNotNull(timings.stored(request, "song", "model"))
        assertEquals(11_500L, timings.apply(request, stored, "song", "model", offsetMs = 1_600)?.lyrics?.lines?.first()?.words?.first()?.startMs)
        assertNull(timings.stored(request, "another version", "model"))
        assertNull(timings.stored(request, "song", "newer model"))
        timings.forgetOffset(request, "song", "model")
        val again = assertNotNull(timings.stored(request, "song", "model"))
        assertEquals(12_100L, timings.apply(request, again, "song", "model", offsetMs = 1_600)?.lyrics?.lines?.first()?.words?.first()?.startMs)
    }

    @Test
    fun theOffsetThatMatchesTheSingingIsMeasured() = runTest {
        val timings = timings()
        val request = timings.request(lyrics)
        val times = assertNotNull(timings.listen(lyrics, Heard(listOf(10_500, 15_500, 21_500), 500)))
        // 歌词写得比唱的早半秒，要推后半秒
        assertEquals(-500, timings.measure(request, times, isReplaced = false))
        val uneven = assertNotNull(timings.listen(lyrics, Heard(listOf(10_500, 18_500, 27_500), 500)))
        assertNull(timings.measure(request, uneven, isReplaced = false))
    }

    @Test
    fun wrongLyricsAreLeftAlone() = runTest {
        val timings = timings()
        assertFalse(assertNotNull(timings.listen(lyrics, Heard(listOf(10_500, 15_500, 21_500), null, trusted = false))).usable)
    }

    @Test
    fun plainTextBecomesSynced() = runTest {
        val timings = timings()
        val plain = LyricsAssembler.fromText("你好吗\n我很好\n再见了", 30_000)
        val request = timings.request(plain)
        assertFalse(request.hasOffset)
        val times = assertNotNull(timings.listen(plain, Heard(listOf(4_000, 12_000, 20_000), null)))
        val shown = assertNotNull(timings.apply(request, times, "song", "model", 0)).lyrics
        assertTrue(shown.isSynced)
        assertEquals(listOf(4_000L, 12_000L, 20_000L), shown.lines.map { it.words.first().startMs })
    }

    /** 自带的逐字时间整份慢了半秒 */
    private val sung = LyricsAssembler.fromText(
        "[00:10.00]<00:10.00>你<00:10.20>好<00:10.40>吗<00:10.60>\n[00:15.00]<00:15.00>我<00:15.20>很<00:15.40>好<00:15.60>\n[00:21.00]<00:21.00>再<00:21.20>见<00:21.40>了<00:21.60>", 30_000
    )

    @Test
    fun ownWordTimesAreOnlyShiftedWhenTheyFitAsAWhole() = runTest {
        val timings = timings()
        val request = timings.request(sung)
        assertTrue(request.hasWords)
        val times = assertNotNull(timings.listen(sung, Heard(listOf(10_500, 15_500, 21_500), 500)))
        val shifted = assertNotNull(timings.apply(request, times, "song", "model", 0, WordCalibration.SHIFT_FIRST))
        assertTrue(shifted.isShifted)
        assertEquals(listOf(10_500L, 10_700L, 10_900L), shifted.lyrics.lines[0].words.map { it.startMs })

        // 前后错开得不一样，只好每个字都重新对
        val uneven = assertNotNull(timings.listen(sung, Heard(listOf(10_500, 18_500, 27_500), 500)))
        val replaced = assertNotNull(timings.apply(request, uneven, "song", "model", 0, WordCalibration.SHIFT_FIRST))
        assertFalse(replaced.isShifted)
        assertEquals(listOf(10_500L, 18_500L, 27_500L), replaced.lyrics.lines.map { it.words.first().startMs })
    }

    @Test
    fun theChoiceForOneSongWinsOverTheSwitch() = runTest {
        val timings = timings()
        assertEquals(WordCalibration.ALL_WORDS, timings.calibration(timings.request(lyrics), always = false), "没有逐字时间的都要补")
        val request = timings.request(sung)
        assertEquals(WordCalibration.NONE, timings.calibration(request, always = false))
        assertEquals(WordCalibration.SHIFT_FIRST, timings.calibration(request, always = true))
        timings.choose(request, retimed = true)
        assertEquals(WordCalibration.ALL_WORDS, timings.calibration(timings.request(sung), always = false))
        timings.choose(request, retimed = false)
        assertEquals(WordCalibration.NONE, timings.calibration(request, always = true))
        timings.choose(request, retimed = true)
        assertEquals(WordCalibration.ALL_WORDS, timings.calibration(request, always = true))
    }

    private companion object { const val CANTONESE = 3 }
}
