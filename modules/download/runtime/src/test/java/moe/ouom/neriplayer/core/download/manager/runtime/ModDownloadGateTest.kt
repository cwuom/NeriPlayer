package moe.ouom.neriplayer.core.download.manager.runtime

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModDownloadGateTest {
    private val songs = List(40) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
    private val started = mutableListOf<List<SongItem>>()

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
    }

    @Test
    fun `downloads start at once when no mod cares`() = runTest {
        startAllowedByMods(this, songs, gate = null) { started += it }
        startAllowedByMods(this, songs, Answers(asksBeforeDownload = false) { false }) { started += it }

        assertEquals(listOf(songs, songs), started)
    }

    @Test
    fun `refused songs are left out and the rest keep their order`() = runTest {
        val answers = Answers(asksBeforeDownload = true) { it.id % 2 == 0L }
        startAllowedByMods(this, songs, answers) { started += it }
        runCurrent()
        assertTrue(started.isEmpty())
        assertEquals("not all at once, or the mod runs out of time", 16, answers.asked.get())
        advanceUntilIdle()

        assertEquals(listOf(songs.filter { it.id % 2 == 0L }), started)
    }

    @Test
    fun `nothing starts when every song is refused`() = runTest {
        startAllowedByMods(this, songs, Answers(asksBeforeDownload = true) { false }) { started += it }
        advanceUntilIdle()

        assertTrue(started.isEmpty())
    }
}
