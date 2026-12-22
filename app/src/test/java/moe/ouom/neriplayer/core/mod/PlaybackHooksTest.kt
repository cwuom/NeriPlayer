package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHooksTest {
    private val song = SongItem(1L, "Song (Official Video)", "Artist - Topic", "Album", 1L, 200_000L, "https://a.test/1.jpg")
    private val queue = mutableListOf(song)
    private var asked = 0
    private val corrections = SongCorrections(
        ask = { asked++; it.copy(name = it.name.substringBefore(" ("), artist = it.artist.removeSuffix(" - Topic")) },
        apply = { from, wanted -> queue.replaceAll { if (it == from) from.copy(name = wanted.name, artist = wanted.artist, coverUrl = wanted.coverUrl) else it } }
    )

    @Test
    fun wordsAreCutFromTheLineAndUseTheTimeOfTheSong() {
        val entry = LyricEntry(
            "你好 world", 1_000L, 3_000L, words = listOf(WordTiming(1_000L, 1_500L, 1), WordTiming(1_500L, 2_000L, 2), WordTiming(2_000L, 3_000L, 9))
        )
        val line = sungLine(PlayingLyricLine("a", 4, entry, "hello world", 200L, 900L), "a")

        assertEquals(listOf("你", "好 ", "world"), line.words.map { it.text })
        assertEquals(listOf(800L, 1_300L, 1_800L), line.words.map { it.startMs })
        assertEquals(800L to 2_800L, line.startMs to line.endMs)
        assertEquals(4, line.index)
        for (silent in listOf(sungLine(null, "a"), sungLine(PlayingLyricLine("a", 4, entry, null, 0L, 0L), "b"))) {
            assertEquals(-1, silent.index)
            assertTrue(silent.text.isEmpty() && silent.words.isEmpty())
        }
    }

    @Test
    fun aGuessedClimaxIsNotHandedOut() {
        val source = InsightSource.entries.first()
        val chorus = TrackChorus(ChorusSpan(60_000L, 80_000L), listOf(ChorusSpan(20_000L, 30_000L)), source)
        val mood = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), listOf("民谣"), 92, source)

        val both = analysisOf(TrackInsight(chorus, mood))
        assertEquals(listOf(20_000L, 60_000L), both?.climaxes?.map { it.startMs })
        assertEquals(92, both?.bpm)
        assertEquals("calm", both?.moods?.single()?.name)
        assertEquals(listOf("民谣"), both?.tags)
        assertEquals(emptyList<Long>(), analysisOf(TrackInsight(chorus.copy(tentative = true), mood))?.climaxes?.map { it.startMs })
        assertNull(analysisOf(TrackInsight(chorus.copy(tentative = true), null)))
    }

    @Test
    fun aCorrectedSongIsAskedAboutOnceAndGoesBackWhenTheModIsOff() = runTest {
        val mods = Any()
        corrections.correct(queue.single(), mods)
        assertEquals("Song", queue.single().name)
        corrections.correct(queue.single(), mods)
        assertEquals(1, asked)

        // 队列重新从歌单里载入过，名字又变回去了
        queue[0] = song
        corrections.correct(queue.single(), mods)
        assertEquals("Artist", queue.single().artist)
        assertEquals(1, asked)

        corrections.restore()
        assertEquals(song, queue.single())
    }

    @Test
    fun aNewVersionOfTheModSeesTheOriginalName() = runTest {
        corrections.correct(queue.single(), Any())
        corrections.correct(queue.single(), Any())
        assertEquals(2, asked)
        assertEquals("Song", queue.single().name)
        val renamed = song.copy(name = "Another (Live)")
        queue[0] = renamed
        corrections.correct(renamed, Any())
        assertEquals("Another", queue.single().name)

        corrections.restore()
        assertEquals(renamed, queue.single())
    }
}
