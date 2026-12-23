package moe.ouom.neriplayer.core.download.manager.runtime

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.SongLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModDownloadGateTest {
    private val songs = List(40) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
    private val started = mutableListOf<List<SongItem>>()
    private var ticket = 1L

    private class Answers(override val asksBeforeDownload: Boolean, private val allow: (SongItem) -> Boolean) : ModGate {
        val asked = AtomicInteger()
        override val asksBeforePlay = false
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem): Boolean {
            asked.incrementAndGet()
            delay(1_000L)
            return allow(song)
        }

        override fun downloaded(song: SongItem) = Unit
        override var changesTags = false
        override suspend fun tagged(song: SongItem) = song.copy(name = "tagged")
    }

    @Test
    fun `the title in the file is only asked about when a mod wants to change it`() = runTest {
        val song = songs.first()
        val answers = Answers(asksBeforeDownload = false) { true }
        assertSame(song, taggedByMods(song, gate = null))
        assertSame(song, taggedByMods(song, answers))
        answers.changesTags = true
        assertEquals("tagged", taggedByMods(song, answers).name)
    }

    @Test
    fun `downloads start at once when no mod cares`() = runTest {
        startAllowedByMods(this, songs, { ticket }, gate = null) { started += it }
        startAllowedByMods(this, songs, { ticket }, Answers(asksBeforeDownload = false) { false }) { started += it }

        assertEquals(listOf(songs, songs), started)
    }

    @Test
    fun `refused songs are left out and the rest keep their order`() = runTest {
        val answers = Answers(asksBeforeDownload = true) { it.id % 2 == 0L }
        startAllowedByMods(this, songs, { ticket }, answers) { started += it }
        runCurrent()
        assertTrue(started.isEmpty())
        assertEquals("not all at once, or the mod runs out of time", 16, answers.asked.get())
        advanceUntilIdle()

        assertEquals(listOf(songs.filter { it.id % 2 == 0L }), started)
    }

    @Test
    fun `automatic downloads ask as well`() = runTest {
        val shown = songs.first().copy(id = 60_002L)
        val label = shown.copy(name = "shown by a mod").also { SongLabels.remember(shown, it) }

        assertEquals("no mod cares", listOf(shown), allowedByMods(listOf(label), gate = null))
        assertEquals(songs, allowedByMods(songs, Answers(asksBeforeDownload = false) { false }))
        assertEquals(listOf(songs[3]), allowedByMods(songs, Answers(asksBeforeDownload = true) { it.id == 3L }))
    }

    @Test
    fun `nothing starts when every song is refused`() = runTest {
        startAllowedByMods(this, songs, { ticket }, Answers(asksBeforeDownload = true) { false }) { started += it }
        advanceUntilIdle()

        assertTrue(started.isEmpty())
    }

    @Test
    fun `cancelling every download while the mod is thinking drops the request too`() = runTest {
        startAllowedByMods(this, songs, { ticket }, Answers(asksBeforeDownload = true) { true }) { started += it }
        runCurrent()
        ticket++
        advanceUntilIdle()
        assertTrue(started.isEmpty())

        startAllowedByMods(this, songs, { ticket }, Answers(asksBeforeDownload = true) { true }) { started += it }
        advanceUntilIdle()
        assertEquals("a request made afterwards is a new one", listOf(songs), started)
    }

    @Test
    fun `a mod is told how many really started`() = runTest {
        suspend fun count(gate: ModGate?) = countAllowedByMods(this, songs, { ticket }, gate) { started += it }

        assertEquals(songs.size, count(gate = null))
        assertEquals(songs.size, count(Answers(asksBeforeDownload = false) { false }))
        assertEquals(songs.count { it.id % 2 == 0L }, count(Answers(asksBeforeDownload = true) { it.id % 2 == 0L }))
        assertEquals(listOf(songs, songs, songs.filter { it.id % 2 == 0L }), started)
        assertEquals("all refused", 0, count(Answers(asksBeforeDownload = true) { false }))
        assertEquals("all cancelled meanwhile", 0, count(Answers(asksBeforeDownload = true) { true.also { ticket++ } }))
        assertEquals(3, started.size)
    }

    @Test
    fun `the download goes on when nobody waits for the number`() = runTest {
        val waiting = launch { countAllowedByMods(this@runTest, songs, { ticket }, Answers(asksBeforeDownload = true) { true }) { started += it } }
        runCurrent()
        waiting.cancel()
        advanceUntilIdle()

        assertEquals("the user agreed to it", listOf(songs), started)
    }

    @Test
    fun `the file is named after the original song, not after what a mod shows`() = runTest {
        val song = songs.first().copy(id = 60_001L, name = "song (official video)")
        val shown = song.copy(name = "song").also { SongLabels.remember(song, it) }

        startAllowedByMods(this, listOf(shown), { ticket }, gate = null) { started += it }

        assertEquals(listOf(listOf(song)), started)
    }
}
