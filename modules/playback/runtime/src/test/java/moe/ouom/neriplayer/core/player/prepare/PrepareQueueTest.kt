package moe.ouom.neriplayer.core.player.prepare

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PrepareQueueTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "queue") }

    @Test
    fun `songs are handed out in order and counted`() {
        val queue = queue().apply { add(tasks(1, 2, 3)) }

        queue.pass(1, PrepareOutcome.READY)
        queue.pass(2, PrepareOutcome.FAILED)

        assertEquals(3L, queue.next()?.song?.id)
        val progress = queue.progress.value
        assertEquals(listOf(3, 2, 1), listOf(progress.total, progress.finished, progress.failed))
        assertTrue(progress.active && progress.working)
        queue.pass(3, PrepareOutcome.READY)
        assertNull(queue.next())
        assertFalse(queue.progress.value.active)
    }

    @Test
    fun `the next few songs can be looked at`() {
        val queue = queue().apply { add(tasks(1, 2, 3, 4, 5)) }
        fun upcoming() = queue.progress.value.upcoming.map { it.id }

        assertEquals("nothing runs yet", listOf(1L, 2L, 3L), upcoming())
        queue.next()
        assertEquals(listOf(2L, 3L, 4L), upcoming())
        queue.pass(1, PrepareOutcome.READY)
        assertEquals(listOf(3L, 4L, 5L), upcoming())
        queue.clear()
        assertEquals(emptyList<Long>(), upcoming())
    }

    @Test
    fun `a new process carries on with the first song that is not done`() {
        queue().apply {
            add(tasks(1, 2, 3, 4))
            pass(1, PrepareOutcome.READY)
            pass(2, PrepareOutcome.NEEDS_NETWORK)
            pass(3, PrepareOutcome.FAILED)
        }

        val queue = queue().apply { load() }

        val progress = queue.progress.value
        assertEquals(listOf(4, 2, 1, 1), listOf(progress.total, progress.finished, progress.failed, progress.waitingForNetwork))
        val next = queue.next()
        assertEquals(4L, next?.song?.id)
        assertEquals(setOf(PrepareItem.LYRICS), next?.items)
    }

    @Test
    fun `everything a song needs for playback survives being stored`() {
        val song = SongItem(
            7L, "晴天 \"live\"", "artist", "album", 3L, 60_000L, "https://example.test/cover.jpg",
            mediaUri = "content://media/7", matchedLyric = "[00:01.00]一\n[00:02.00]二", localFileName = "七.flac"
        )
        queue().add(listOf(PrepareTask(song, setOf(PrepareItem.LYRICS, PrepareItem.MOOD))))

        val task = queue().next()

        assertEquals(song, task?.song)
        assertEquals(setOf(PrepareItem.LYRICS, PrepareItem.MOOD), task?.items)
    }

    @Test
    fun `adding more keeps what is left and joins the items of the same song`() {
        val queue = queue().apply {
            add(tasks(1, 2, 3))
            pass(1, PrepareOutcome.READY)
            add(tasks(3, 4, items = setOf(PrepareItem.MOOD)))
        }

        assertEquals(listOf(4, 1), queue.progress.value.let { listOf(it.total, it.finished) })
        val left = generateSequence { queue.next()?.also { queue.finish(it, PrepareOutcome.READY) } }.toList()
        assertEquals(listOf(2L, 3L, 4L), left.map { it.song.id })
        assertEquals(setOf(PrepareItem.LYRICS, PrepareItem.MOOD), left[1].items)
    }

    @Test
    fun `adding more while a song is being prepared still shows that song`() {
        val queue = queue().apply { add(tasks(1, 2)) }
        val working = requireNotNull(queue.next())

        queue.add(tasks(3))
        assertEquals(working.song to 3, queue.progress.value.let { it.song to it.total })

        queue.hold(PrepareHold.HOT)
        queue.add(tasks(4))
        assertEquals(PrepareHold.HOT, queue.progress.value.hold)
    }

    @Test
    fun `a finished list does not add up with the next one`() {
        val queue = queue().apply {
            add(tasks(1))
            pass(1, PrepareOutcome.READY)
            add(tasks(2, 3))
        }

        assertEquals(listOf(2, 0), queue.progress.value.let { listOf(it.total, it.finished) })
    }

    @Test
    fun `a song waiting for wifi comes back when it can be downloaded`() {
        val queue = queue().apply {
            add(tasks(1, 2))
            pass(1, PrepareOutcome.NEEDS_NETWORK)
            pass(2, PrepareOutcome.READY)
        }
        assertNull(queue.next())

        queue.retryDeferred()

        assertEquals(1L, queue.next()?.song?.id)
        assertEquals(listOf(2, 1, 0), queue.progress.value.let { listOf(it.total, it.finished, it.waitingForNetwork) })
    }

    /** 明明连着 Wi-Fi，不能说在等 Wi-Fi */
    @Test
    fun `songs that only lack the model are counted apart and come back too`() {
        val queue = queue().apply {
            add(tasks(1, 2, 3))
            pass(1, PrepareOutcome.NEEDS_MODEL)
            pass(2, PrepareOutcome.NEEDS_NETWORK)
            pass(3, PrepareOutcome.READY)
        }
        assertEquals(listOf(1, 1, 1), queue.progress.value.let { listOf(it.finished, it.waitingForModel, it.waitingForNetwork) })

        queue.retryDeferred()

        assertEquals(listOf(1, 0, 0), queue.progress.value.let { listOf(it.finished, it.waitingForModel, it.waitingForNetwork) })
        assertEquals(listOf(1L, 2L), List(2) { requireNotNull(queue.next()).also { task -> queue.finish(task, PrepareOutcome.READY) }.song.id })
    }

    @Test
    fun `a list cleared while a song is being prepared stays empty`() {
        val queue = queue().apply { add(tasks(1, 2)) }
        val working = requireNotNull(queue.next())

        queue.clear()
        queue.finish(working, PrepareOutcome.READY)

        assertEquals(PrepareProgress(), queue.progress.value)
        assertNull(queue().next())
    }

    @Test
    fun `the list stops at its limit`() {
        val queue = PrepareQueue(PrepareQueueFiles(directory, Gson()), limit = 2)

        assertEquals(PrepareAdmission(accepted = 2, refused = 1), queue.add(tasks(1, 2, 3)))
        assertEquals(2, queue.progress.value.total)

        assertEquals("they are in the list already", PrepareAdmission(accepted = 2, refused = 0), queue.add(tasks(1, 2, 2)))
        assertEquals(PrepareAdmission(accepted = 0, refused = 2), queue.add(tasks(3, 4)))
        assertEquals(PrepareAdmission(accepted = 1, refused = 1), queue.add(tasks(4, 1)))
    }

    @Test
    fun `whoever starts songs hears how many got in, and the work is scheduled`() = runTest {
        var starts = 0
        val schedule = object : PrepareSchedule {
            override fun start() { starts++ }
            override fun cancel() = Unit
        }
        val controller = SongPreparationController(PrepareQueue(PrepareQueueFiles(directory, Gson()), limit = 2), schedule, backgroundScope)
        val songs = tasks(1, 2, 3).map { it.song }

        assertEquals(PrepareAdmission(accepted = 0, refused = 0), controller.start(songs, emptySet()))
        assertEquals("nothing was asked for", 0, starts)

        assertEquals(PrepareAdmission(accepted = 2, refused = 1), controller.start(songs, setOf(PrepareItem.MOOD)))
        assertEquals(1 to 2, starts to controller.progress.value.total)
    }

    @Test
    fun `a damaged list is dropped and a damaged position starts over`() {
        queue().apply {
            add(tasks(1, 2))
            pass(1, PrepareOutcome.READY)
        }
        File(directory, "position").writeText("9 what")
        assertEquals(1L, queue().next()?.song?.id)

        File(directory, "songs.json").writeText("[{\"items\":\"LYRICS\",\"song\":{\"id\":1")
        assertNull(queue().next())
        assertFalse(File(directory, "songs.json").exists())
    }

    @Test
    fun `a position that does not belong to the list starts over`() {
        queue().add(tasks(1, 2))
        for (position in listOf("3 0 0 ", "-1 0 0 ", "1 0 0 2", "1 0 0 -1")) {
            File(directory, "position").writeText(position)
            assertEquals(position, 1L, queue().next()?.song?.id)
        }
        File(directory, "position").writeText("1 0 0 ")
        assertEquals(2L, queue().next()?.song?.id)
    }

    @Test
    fun `a list that could not be stored does not bring back the one before it`() {
        queue().add(tasks(1, 2))
        val broken = GsonBuilder().registerTypeAdapter(SongItem::class.java, FullDisk()).create()
        val queue = PrepareQueue(PrepareQueueFiles(directory, broken)).apply { load() }

        queue.add(tasks(3))
        queue.pass(3, PrepareOutcome.READY)

        assertNull("the old list would not match the new position", queue().next())
    }

    @Test
    fun `items from a newer version are left out`() {
        queue().add(tasks(1))
        val list = File(directory, "songs.json")
        list.writeText(list.readText().replace("LYRICS", "LYRICS SMELL"))

        assertEquals(setOf(PrepareItem.LYRICS), queue().next()?.items)
    }

    /** 读得出来但不返回内容，写的时候没有空间 */
    private class FullDisk : TypeAdapter<SongItem>() {
        override fun write(out: JsonWriter, value: SongItem?) = throw IOException("No space left on device")

        override fun read(input: JsonReader): SongItem {
            input.skipValue()
            return SongItem(3L, "song 3", "artist", "album", 1L, 60_000L, null)
        }
    }

    private fun queue() = PrepareQueue(PrepareQueueFiles(directory, Gson()))

    private fun PrepareQueue.pass(id: Long, outcome: PrepareOutcome) {
        val task = requireNotNull(next())
        assertEquals(id, task.song.id)
        finish(task, outcome)
    }

    private fun tasks(vararg ids: Long, items: Set<PrepareItem> = setOf(PrepareItem.LYRICS)) =
        ids.map { PrepareTask(SongItem(it, "song $it", "artist", "album", 1L, 60_000L, null), items) }
}
