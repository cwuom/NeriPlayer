package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricResult
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryLyricSearchTest {
    private val search = LibraryLyricSearch()
    private val asked = mutableListOf<String>()
    private var answer = OnlineLyricResult(emptyList())
    private var cached = emptyList<LyricHit>()

    @Test
    fun `short words are not searched`() = runTest {
        start("船")
        advanceUntilIdle()

        assertEquals(LyricSearchView(), search.view)
        assertTrue(search.view.foundNothing)
    }

    @Test
    fun `platforms are asked without a tap when nothing else was found`() = runTest {
        answer = OnlineLyricResult(listOf(hit(1L, "纸船")))

        start("纸船漂过")
        advanceTimeBy(300L)
        assertEquals(LyricSearchStep.READING, search.view.step)
        assertEquals("still waiting for more typing", emptyList<String>(), asked)
        advanceUntilIdle()

        assertEquals(listOf("纸船漂过"), asked)
        assertEquals(LyricSearchStep.DONE, search.view.step)
        assertEquals(listOf("纸船"), names())
        assertFalse(search.view.nothingMore)
    }

    @Test
    fun `with results at hand the platforms wait for a tap`() = runTest {
        cached = listOf(hit(1L, "纸船"))
        answer = OnlineLyricResult(listOf(hit(1L, "纸船"), hit(2L, "灯塔")))

        val job = start("纸船漂过")
        advanceTimeBy(60_000L)
        assertEquals(LyricSearchStep.OFFERING, search.view.step)
        assertEquals(emptyList<String>(), asked)
        search.askOnline()
        advanceUntilIdle()

        assertEquals(listOf("纸船", "灯塔"), names())
        assertTrue(job.isCompleted)
    }

    @Test
    fun `a playlist match also waits for a tap`() = runTest {
        val other = CompletableDeferred<Boolean>()
        val job = start("纸船漂过", otherMatches = { other.await() })
        advanceTimeBy(60_000L)
        assertEquals(LyricSearchStep.READING, search.view.step)

        other.complete(true)
        runCurrent()

        assertEquals(LyricSearchStep.OFFERING, search.view.step)
        assertEquals(emptyList<String>(), asked)
        job.cancel()
    }

    @Test
    fun `a failed request can be repeated`() = runTest {
        answer = OnlineLyricResult(emptyList(), failed = true)
        val job = start("纸船漂过")
        advanceTimeBy(60_000L)
        assertEquals(LyricSearchStep.FAILED, search.view.step)
        assertFalse(search.view.foundNothing)

        answer = OnlineLyricResult(emptyList(), elsewhere = LyricSongCandidate("灯塔", "某人"))
        search.askOnline()
        advanceUntilIdle()

        assertEquals("灯塔", search.view.elsewhere?.title)
        assertEquals(2, asked.size)
        assertTrue(job.isCompleted)
    }

    @Test
    fun `nothing is sent when offline or when the words are too common`() = runTest {
        start("纸船漂过", online = false)
        advanceUntilIdle()
        start("纸船")
        advanceUntilIdle()

        assertEquals(emptyList<String>(), asked)
        assertEquals(LyricSearchStep.DONE, search.view.step)
        assertTrue(search.view.foundNothing)
    }

    @Test
    fun `an empty answer after a tap is said, without results the empty card says it`() = runTest {
        start("纸船漂过")
        advanceUntilIdle()
        assertTrue(search.view.foundNothing)

        cached = listOf(hit(1L, "纸船"))
        start("纸船漂过清晨")
        advanceTimeBy(1_000L)
        search.askOnline()
        advanceUntilIdle()

        assertTrue(search.view.nothingMore)
        assertFalse(search.view.foundNothing)
    }

    @Test
    fun `the last results stay while typing goes on`() = runTest {
        cached = listOf(hit(1L, "纸船"))
        val first = start("纸船漂过")
        advanceTimeBy(1_000L)
        first.cancel()

        val second = start("纸船漂过清")
        runCurrent()
        assertEquals(listOf("纸船"), names())
        second.cancel()

        search.clear()
        assertEquals(emptyList<String>(), names())
    }

    private fun TestScope.start(
        words: String,
        online: Boolean = true,
        otherMatches: suspend () -> Boolean = { false }
    ): Job = launch {
        search.search(
            words,
            LyricSearchSources(
                cached = { flowOf(CachedLyricResult(cached, finished = true)) },
                online = if (online) { text, _ -> asked += text; answer } else null
            ),
            otherMatches
        )
    }

    private fun names() = search.view.hits.map { it.song.name }

    private fun hit(id: Long, name: String) = LyricHit(
        SongItem(id = id, name = name, artist = "某人", album = "", albumId = 0L, durationMs = 0L, coverUrl = null), null, null
    )
}
