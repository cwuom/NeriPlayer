package moe.ouom.neriplayer.core.player.metadata

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.amll.AmllTtmlLyrics
import moe.ouom.neriplayer.data.model.lyrics.amll.AmllTtmlSearchResult
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class AmllLyricsCacheTest {
    private val repository = mock(AmllLyricsRepository::class.java)
    private var now = 1_000L
    private val cache = AmllLyricsCache { now }

    @Test
    fun `a miss is asked again after a few minutes`() = runTest {
        `when`(repository.searchLyrics("Signal", "Artist")).thenReturn(emptyList(), listOf(CANDIDATE))
        `when`(repository.getLyrics(CANDIDATE)).thenReturn(AmllTtmlLyrics(TTML, CANDIDATE.file))

        repeat(2) { assertTrue(load().isEmpty()) }
        verify(repository).searchLyrics("Signal", "Artist")

        now += TimeUnit.MINUTES.toMillis(5)
        assertEquals(listOf("one"), load().map { it.text })
    }

    @Test
    fun `an answer that never came is not remembered as a song without lyrics`() = runTest {
        `when`(repository.searchLyrics("Signal", "Artist")).thenAnswer { throw IOException("offline") }
        repeat(2) { assertTrue(LyricLoadFailure.attempt { load() }.hasFailed) }
        verify(repository).searchLyrics("Signal", "Artist")

        reset(repository)
        `when`(repository.searchLyrics("Signal", "Artist")).thenReturn(emptyList())
        now += TimeUnit.MINUTES.toMillis(5)
        repeat(2) { assertFalse(LyricLoadFailure.attempt { load() }.hasFailed) }
    }

    @Test
    fun `found lyrics are asked for once until they are forgotten`() = runTest {
        `when`(repository.searchLyrics("Signal", "Artist")).thenReturn(listOf(CANDIDATE))
        `when`(repository.getLyrics(CANDIDATE)).thenReturn(AmllTtmlLyrics(TTML, CANDIDATE.file))

        load()
        now += TimeUnit.DAYS.toMillis(1)
        load()
        verify(repository).searchLyrics("Signal", "Artist")
        assertEquals("one", cache.cached(SONG, false)?.lyrics?.single()?.text)
        assertNull("each matching rule keeps its own answer", cache.cached(SONG, true))

        cache.forget(SONG, false)
        load()
        verify(repository, times(2)).searchLyrics("Signal", "Artist")
        cache.clear()
        assertNull(cache.cached(SONG, false))
    }

    private suspend fun load() = cache.load(SONG, repository, requireDurationMatch = false)

    private companion object {
        val SONG = SongItem(1L, "Signal", "Artist", "Album", 1L, 2_000L, null)
        val CANDIDATE = AmllTtmlSearchResult(
            file = "signal.ttml",
            title = "Signal",
            titles = listOf("Signal"),
            artist = "Artist",
            artists = listOf("Artist"),
            albums = listOf("Album"),
            ncmIds = emptyList(),
            qqIds = emptyList(),
            score = 100
        )
        val TTML = """
            <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
              <p begin="00:00.500" end="00:01.500"><span begin="00:00.500" end="00:01.500">one</span></p>
            </div></body></tt>
        """.trimIndent()
    }
}
