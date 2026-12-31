package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AutoPrepareRunnerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val log by lazy { AutoPrepareLog(File(folder.root, "automatic")) }
    private val both = setOf(PrepareItem.LYRICS, PrepareItem.MOOD)
    private val prepared = mutableListOf<Pair<Long, Set<PrepareItem>>>()
    private var today = 20L
    private var mayStart: () -> Boolean = { true }
    private var mayGoOn: () -> Boolean = { true }
    private var outcome: suspend (Long) -> PrepareOutcome = { PrepareOutcome.READY }

    @Test
    fun `songs are prepared in order, each once`() = runTest {
        assertEquals(AutoPrepareEnd.DONE, run(listOf(3, 1, 3, 2)))
        assertEquals(listOf(3L, 1L, 2L), prepared.map { it.first })

        assertEquals(AutoPrepareEnd.DONE, run(listOf(1, 4)))
        assertEquals("only the new one", listOf(3L, 1L, 2L, 4L), prepared.map { it.first })
    }

    @Test
    fun `an item that is switched on later is done alone`() = runTest {
        run(listOf(1), setOf(PrepareItem.MOOD))
        run(listOf(1), both)

        assertEquals(listOf(1L to setOf(PrepareItem.MOOD), 1L to setOf(PrepareItem.LYRICS)), prepared)
    }

    @Test
    fun `nothing happens while every feature is off`() = runTest {
        assertEquals(AutoPrepareEnd.DONE, run(listOf(1), emptySet()))
        assertEquals(emptyList<Any>(), prepared)
    }

    @Test
    fun `a day has its share and the next day goes on`() = runTest {
        val library = List(AutoPrepareRunner.DAILY_SONGS + 5) { it }
        assertEquals(AutoPrepareEnd.DONE, run(library))
        assertEquals(AutoPrepareRunner.DAILY_SONGS, prepared.size)
        run(library)
        assertEquals("still the same day", AutoPrepareRunner.DAILY_SONGS, prepared.size)

        today++
        run(library)
        assertEquals(library.size, prepared.size)
    }

    @Test
    fun `it stops between two songs when it may not go on`() = runTest {
        mayStart = { prepared.size < 2 }
        assertEquals(AutoPrepareEnd.LATER, run(listOf(1, 2, 3)))
        assertEquals(2, prepared.size)
    }

    @Test
    fun `losing Wi-Fi or getting hot is not the song's fault`() = runTest {
        outcome = { PrepareOutcome.NEEDS_NETWORK }
        assertEquals(AutoPrepareEnd.LATER, run(listOf(1, 2)))

        var hot = false
        mayStart = { !hot }
        outcome = { hot = true; PrepareOutcome.FAILED }
        assertEquals(AutoPrepareEnd.LATER, run(listOf(1, 2)))
        assertEquals("both times the first song", listOf(1L, 1L), prepared.map { it.first })
        assertEquals(both, log.missing("anything", both.associateWith { "1" }, today).keys)
        assertEquals("nothing was written down", 0, log.handledOn(today))
    }

    @Test
    fun `a song stops as soon as the phone gets hot and nothing is written down`() = runTest {
        var hot = false
        mayGoOn = { !hot }
        outcome = { hot = true; awaitCancellation() }

        assertEquals(AutoPrepareEnd.LATER, run(listOf(1, 2)))

        assertEquals("long before the time limit of a song", CHECK_MS, currentTime)
        assertEquals(listOf(1L), prepared.map { it.first })
        assertEquals(0, log.handledOn(today))
    }

    @Test
    fun `a song that cannot be read or takes too long does not hold up the others`() = runTest {
        outcome = { id ->
            if (id == 1L) delay(AutoPrepareRunner.SONG_LIMIT_MS + 1)
            if (id == 2L) PrepareOutcome.FAILED else PrepareOutcome.READY
        }
        assertEquals(AutoPrepareEnd.DONE, run(listOf(1, 2, 3)))
        assertEquals(listOf(1L, 2L, 3L), prepared.map { it.first })
        assertEquals("the third", 1, log.prepared.first())

        run(listOf(1, 2, 3))
        assertEquals("not tried again the same day", 3, prepared.size)
    }

    private suspend fun run(ids: List<Int>, items: Set<PrepareItem> = both): AutoPrepareEnd =
        AutoPrepareRunner(log, { today }, { mayStart() }, { mayGoOn() }) { task ->
            prepared += task.song.id to task.items
            outcome(task.song.id)
        }.run(ids.map(::song), items.associateWith { "1" })

    private fun song(id: Int) = SongItem(
        id = id.toLong(), name = "Song $id", artist = "", album = "", albumId = 0L, durationMs = 200_000L, coverUrl = null
    )
}
