package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
    private val search = LibraryLyricSearch(background = Dispatchers.Unconfined)
    private val asked = mutableListOf<String>()
    private var answer = OnlineLyricResult(emptyList())
    private var cached = emptyList<LyricHit>()
    private var complete = true

    @Test
    fun `short words and punctuation are not searched`() = runTest {
        cached = listOf(hit(1L, "纸船"))
        listOf("船", "……？！").forEach { words ->
            start(words)
            advanceUntilIdle()

            assertEquals(LyricSearchView(), search.view)
            assertTrue(search.view.foundNothing)
        }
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
    fun `words from another page and an interrupted search are only sent after a tap`() = runTest {
        val carried = start("家里的录音", asksItself = false)
        advanceTimeBy(60_000L)
        assertEquals(LyricSearchStep.OFFERING, search.view.step)
        carried.cancel()

        complete = false
        val interrupted = start("纸船漂过")
        advanceTimeBy(60_000L)
        assertEquals(LyricSearchStep.OFFERING, search.view.step)
        interrupted.cancel()

        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun `coming back to a finished search does not repeat it`() = runTest {
        answer = OnlineLyricResult(listOf(hit(1L, "纸船")))
        val sources = sources()
        repeat(2) {
            launch { search.search("纸船漂过", sources) { false } }
            advanceUntilIdle()
        }
        assertEquals(listOf("纸船漂过"), asked)
        assertEquals(listOf("纸船"), names())

        start("纸船漂过")
        advanceUntilIdle()
        assertEquals("songs changed, so it is looked up again", 2, asked.size)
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
    fun `nothing is sent when offline`() = runTest {
        start("纸船漂过", online = false)
        advanceUntilIdle()

        assertEquals(emptyList<String>(), asked)
        assertEquals(LyricSearchStep.DONE, search.view.step)
        assertTrue(search.view.foundNothing)
    }

    @Test
    fun `two characters can be a translated title and are looked up too`() = runTest {
        answer = OnlineLyricResult(listOf(hit(1L, "Paper Boat").copy(otherName = "纸船")))

        start("纸船")
        advanceUntilIdle()

        assertEquals(listOf("纸船"), asked)
        assertEquals(listOf("Paper Boat"), names())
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
    fun `the last results stay while typing goes on and go when the words are replaced`() = runTest {
        cached = listOf(hit(1L, "纸船"))
        val first = start("纸船漂过")
        advanceTimeBy(1_000L)
        first.cancel()

        val second = start("纸船漂过清")
        runCurrent()
        assertEquals(listOf("纸船"), names())
        second.cancel()

        val replaced = start("灯塔照着夜里的海")
        runCurrent()
        assertEquals(emptyList<String>(), names())
        replaced.cancel()

        val last = start("灯塔照着")
        advanceTimeBy(1_000L)
        assertEquals(listOf("纸船"), names())
        last.cancel()
        search.clear()
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun `an online answer is merged by look in the library and by song in a playlist`() = runTest {
        cached = listOf(hit(1L, "纸船"))
        answer = OnlineLyricResult(listOf(hit(1L, "纸船"), hit(2L, "纸船")))
        suspend fun find(everyVersion: Boolean): List<Long> {
            search.clear()
            search.askOnline()
            val searching = launch { search.search("纸船漂过", sources(everyVersion = everyVersion)) { false } }
            advanceTimeBy(1_000L)
            search.askOnline()
            searching.join()
            return search.view.hits.map { it.song.id }
        }

        assertEquals(listOf(1L), find(everyVersion = false))
        assertEquals(listOf(1L, 2L), find(everyVersion = true))
    }

    private fun TestScope.start(
        words: String,
        online: Boolean = true,
        asksItself: Boolean = true,
        otherMatches: suspend () -> Boolean = { false }
    ): Job = launch { search.search(words, sources(online, asksItself), otherMatches) }

    private fun sources(online: Boolean = true, asksItself: Boolean = true, everyVersion: Boolean = false) = LyricSearchSources(
        cached = { flowOf(CachedLyricResult(cached, finished = true, complete = complete)) },
        online = if (online) { text, _ -> asked += text; answer } else null,
        asksItself = asksItself,
        everyVersion = everyVersion
    )

    private fun names() = search.view.hits.map { it.song.name }

    private fun hit(id: Long, name: String) = LyricHit(
        SongItem(id = id, name = name, artist = "某人", album = "", albumId = 0L, durationMs = 0L, coverUrl = null), emptyList(), null
    )
}
