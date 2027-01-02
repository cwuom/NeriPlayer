package moe.ouom.neriplayer.core.player.prepare

import com.google.gson.Gson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PrepareRunnerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val queue by lazy { PrepareQueue(PrepareQueueFiles(folder.root, Gson())) }
    private val prepared = ArrayList<Long>()
    private var online = true
    private var hold: PrepareHold? = null

    @Test
    fun `every song is prepared once and then it rests`() = runTest {
        queue.add(tasks(1, 2, 3))

        assertEquals(PrepareEnd.DONE, runner().run())

        assertEquals(listOf(1L, 2L, 3L), prepared)
        assertFalse(queue.progress.value.working)
        assertEquals(PrepareEnd.DONE, runner().run())
        assertEquals(3, prepared.size)
    }

    @Test
    fun `songs that need a download wait for wifi and the rest goes on`() = runTest {
        online = false
        queue.add(tasks(1, 2))
        val metered = runner { if (it.song.id == 1L && !online) PrepareOutcome.NEEDS_NETWORK else PrepareOutcome.READY }

        assertEquals(PrepareEnd.NEEDS_NETWORK, metered.run())
        assertEquals(listOf(1L, 2L), prepared)

        online = true
        assertEquals(PrepareEnd.DONE, metered.run())
        assertEquals(listOf(1L, 2L, 1L), prepared)
    }

    @Test
    fun `it waits while the phone is hot and says why`() = runTest {
        queue.add(tasks(1))
        var checks = 0
        val seen = ArrayList<PrepareHold?>()
        val runner = PrepareRunner(queue, { online }, { PrepareHold.HOT.takeIf { checks++ < 3 }.also { seen += queue.progress.value.hold } }) {
            PrepareOutcome.READY
        }

        assertEquals(PrepareEnd.DONE, runner.run())

        assertEquals(PrepareHold.HOT, seen[1])
        assertEquals(3 * CHECK_MS, currentTime)
        assertNull(queue.progress.value.hold)
    }

    @Test
    fun `it leaves after waiting too long and nothing is lost`() = runTest {
        queue.add(tasks(1))
        hold = PrepareHold.POWER_SAVER

        assertEquals(PrepareEnd.LATER, runner().run())

        assertEquals(emptyList<Long>(), prepared)
        assertEquals(1, queue.progress.value.total)
        hold = null
        assertEquals(PrepareEnd.DONE, runner().run())
    }

    @Test
    fun `a song interrupted by power saving is tried again`() = runTest {
        queue.add(tasks(1))
        var attempts = 0
        val runner = PrepareRunner(queue, { online }, { hold.also { if (attempts == 1) hold = null } }) {
            if (attempts++ == 0) {
                hold = PrepareHold.POWER_SAVER
                PrepareOutcome.FAILED
            } else {
                PrepareOutcome.READY
            }
        }

        assertEquals(PrepareEnd.DONE, runner.run())

        assertEquals(2, attempts)
        assertEquals(0, queue.progress.value.failed)
    }

    @Test
    fun `a song stops as soon as the phone gets hot and is prepared again later`() = runTest {
        queue.add(tasks(1, 2))
        var stopped = 0
        val runner = runner {
            if (prepared.size == 1) {
                hold = PrepareHold.HOT
                try {
                    awaitCancellation()
                } finally {
                    stopped++
                    hold = null
                }
            }
            PrepareOutcome.READY
        }

        assertEquals(PrepareEnd.DONE, runner.run())

        assertEquals(1, stopped)
        assertEquals("the first one is not lost", listOf(1L, 1L, 2L), prepared)
        assertEquals("long before the time limit of a song", CHECK_MS, currentTime)
        assertEquals(listOf(2, 0), queue.progress.value.let { listOf(it.finished, it.failed) })
    }

    @Test
    fun `an error in the work is passed on and does not leave the check running`() = runTest {
        val error = runCatching { whileAllowed<Unit>({ true }) { throw IllegalStateException("broken") } }.exceptionOrNull()

        assertEquals("broken", error?.message)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a song that never ends is skipped`() = runTest {
        queue.add(tasks(1, 2))

        val end = runner { if (it.song.id == 1L) awaitCancellation() else PrepareOutcome.READY }.run()

        assertEquals(PrepareEnd.DONE, end)
        assertEquals(listOf(2, 1), queue.progress.value.let { listOf(it.finished, it.failed) })
        assertEquals(PrepareRunner.SONG_LIMIT_MS, currentTime)
    }

    @Test
    fun `a song that is playing waits for a cool phone, but not for the battery saver`() = runTest {
        var condition = KaraokePowerCondition(powerSave = true)
        val conditions = PrepareConditions { condition }
        conditions.awaitCool()
        assertEquals(0L, currentTime)

        condition = KaraokePowerCondition(thermalStatus = 3)
        val waiting = launch { conditions.awaitCool() }
        advanceTimeBy(10 * CHECK_MS)
        assertTrue(waiting.isActive)
        condition = KaraokePowerCondition(thermalStatus = 1)
        advanceTimeBy(CHECK_MS + 1)
        assertFalse(waiting.isActive)
    }

    @Test
    fun `a hot phone has to cool down further before it goes on`() {
        var condition = KaraokePowerCondition()
        val conditions = PrepareConditions { condition }
        assertNull(conditions.hold())

        val statuses = (0..6).map { KaraokePowerCondition(thermalStatus = it) }
        condition = statuses.first { it.hot }
        assertEquals(PrepareHold.HOT, conditions.hold())
        condition = statuses.first { it.warm }
        assertEquals(PrepareHold.HOT, conditions.hold())
        condition = KaraokePowerCondition()
        assertNull(conditions.hold())

        condition = KaraokePowerCondition(powerSave = true)
        assertEquals(PrepareHold.POWER_SAVER, conditions.hold())
    }

    private fun runner(work: suspend (PrepareTask) -> PrepareOutcome = { PrepareOutcome.READY }) =
        PrepareRunner(queue, { online }, { hold }) { task ->
            prepared += task.song.id
            work(task)
        }

    private fun tasks(vararg ids: Long) =
        ids.map { PrepareTask(SongItem(it, "song $it", "artist", "album", 1L, 60_000L, null), setOf(PrepareItem.LYRICS)) }
}
