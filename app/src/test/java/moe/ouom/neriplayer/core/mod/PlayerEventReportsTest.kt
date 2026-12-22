package moe.ouom.neriplayer.core.mod

import androidx.media3.common.Player
import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportTracker
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModRepeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerEventReportsTest {
    private var now = 0L
    private val finished = FinishedSongs(PlatformPlayReportTracker(songKey = { it.id.toString() }, nowElapsedMs = { now }))
    private val first = song(1)
    private val second = song(2)

    private fun song(id: Long) = SongItem(id, "song $id", "a", "b", 0, 200_000, null)

    private fun at(seconds: Int, song: SongItem?, playing: Boolean, positionMs: Long): List<Triple<Long, Long, Boolean>> {
        now = seconds * 1_000L
        return finished.follow(song, playing, positionMs).map { Triple(it.song.id, it.listenedMs, it.completed) }
    }

    @Test
    fun onlyTheTimeReallyPlayedCounts() {
        assertTrue(at(0, first, true, 0).isEmpty())
        assertTrue("a heartbeat is not an end", at(20, first, true, 20_000).isEmpty())
        assertTrue(at(30, first, false, 30_000).isEmpty())
        assertTrue(at(100, first, true, 30_000).isEmpty())
        assertEquals("skipped after 30 + 10 seconds", listOf(Triple(1L, 40_000L, false)), at(110, second, true, 40_000))
        assertTrue(at(111, second, true, 1_000).isEmpty())
        assertTrue(at(309, second, true, 199_000).isEmpty())
        assertEquals(listOf(Triple(2L, 200_000L, true)), at(310, null, false, 0))
    }

    /** 歌先换、进度后换，中间那一刻的进度还是上一首的 */
    @Test
    fun theEndOfOneSongIsNotTheStartOfTheNext() {
        at(0, first, true, 0)
        at(199, first, true, 199_000)
        assertEquals(listOf(Triple(1L, 200_000L, true)), at(200, second, true, 199_900))
        assertTrue(at(201, second, true, 199_900).isEmpty())
        assertTrue(at(202, second, true, 1_000).isEmpty())
        assertEquals("skipped early, not finished", listOf(false), at(210, null, false, 0).map { it.third })
    }

    @Test
    fun theMomentBetweenTwoSongsIsNotAnotherListen() {
        assertTrue(at(0, first, true, 0).isEmpty())
        assertEquals(listOf(Triple(1L, 200_000L, true)), at(200, first, false, 200_000) + at(200, first, true, 0))
        now += 2
        assertTrue("2 ms of the old song", finished.follow(second, true, 0).isEmpty())
    }

    @Test
    fun repeatModesGoBothWays() {
        for (mode in ModRepeat.entries) assertEquals(mode, repeatOf(modeOf(mode)))
        assertEquals(Player.REPEAT_MODE_ONE, modeOf(ModRepeat.One))
        assertEquals("an unknown mode is off", ModRepeat.Off, repeatOf(42))
    }

    @Test
    fun theLengthComesFromTheSongUntilThePlayerKnowsIt() {
        assertEquals(200_000L, resolveDuration(0L, first))
        assertEquals(199_500L, resolveDuration(199_500L, first))
        assertEquals(0L, resolveDuration(-1L, null))
    }
}
