package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ActiveProgressCheckpointBinding
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberSettlementPort
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class GlobalDownloadManagerCatalogProjectionTest {
    private val projection = DownloadProgressProjection(DownloadProgressCheckpointState())
    private val song = testSong(1L)
    private val key = song.stableKey()

    @Test
    fun `checkpoint writes follow durable advances and retry failures independently of visible progress`() = runTest {
        val state = DownloadProgressCheckpointState()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tasks = mock(DownloadTaskStore::class.java)
        val audio = AudioDownloadProgressStore(8)
        val writes = mutableListOf<Pair<Long, Long>>()
        val controller = DownloadProgressController(
            this, tasks, state, mock(DownloadAdmission::class.java), mock(DownloadBatchPresentation::class.java),
            mock(DownloadBatchMemberPersistence::class.java), { context }, { audio }, mock(BatchMemberSettlementPort::class.java)
        ) { checkpoint, bytes ->
            writes += bytes to checkpoint.progress.totalBytes
            writes.size != 1
        }
        val first = ActiveProgressCheckpointBinding("op-1", 1L)
        state.bind(key, first)
        val initial = progress("op-1", 1L, 12L).copy(totalBytes = 0L, durableBytesRead = 4L, transferGeneration = 1L)
        `when`(tasks.findTask(key)).thenReturn(DownloadTask(song, initial, DownloadStatus.DOWNLOADING, attemptId = 1L))
        fun publish(value: DownloadProgress) {
            controller.updateDownloadProgress(value)
            testScheduler.advanceUntilIdle()
        }
        repeat(5) { publish(initial.copy(bytesRead = 12L + it)) }
        assertEquals(listOf(4L to 0L, 4L to 0L), writes)
        val known = initial.copy(totalBytes = 100L)
        publish(known)
        publish(known.copy(durableBytesRead = 8L))
        publish(known.copy(durableBytesRead = 8L, transferGeneration = 2L))
        publish(known.copy(durableBytesRead = 10L, transferGeneration = 1L))
        assertEquals(listOf(4L to 100L, 8L to 100L, 8L to 100L), writes.drop(2))
        controller.persistLatestProgressCheckpointNow(context, key, first)
        assertEquals(6, writes.size)
        assertEquals(8L to 100L, writes.last())

        state.bind(key, first.copy(attemptId = 2L))
        publish(known.copy(attemptId = 2L, durableBytesRead = 8L, transferGeneration = 2L))
        publish(known.copy(durableBytesRead = 50L))
        assertEquals(7, writes.size)
        assertEquals(8L to 100L, writes.last())

        val lanes = (2L..7L).map { id ->
            val laneKey = testSong(id).stableKey()
            state.bind(laneKey, ActiveProgressCheckpointBinding("op-$id", 1L))
            known.copy(songKey = laneKey, songId = id, operationId = "op-$id")
        }
        repeat(8) { tick ->
            lanes.forEach { lane ->
                controller.updateDownloadProgress(lane.copy(bytesRead = 12L + tick, durableBytesRead = if (tick < 4) 4L else 8L))
            }
            testScheduler.advanceUntilIdle()
        }
        assertEquals(List(6) { 4L to 100L } + List(6) { 8L to 100L }, writes.drop(7))
    }

    @Test
    fun `changed song keys fall back to file path when the stable key is missing`() {
        val keyed = downloaded("/music/A.mp3", stableKey = "1|Album|")
        val blankKey = downloaded("/music/B.mp3", stableKey = " ")
        val noKey = downloaded("/music/C.mp3", stableKey = null)

        assertEquals(emptySet<String>(), changedDownloadedSongKeys(listOf(keyed, blankKey), listOf(keyed, blankKey)))
        assertEquals(
            setOf("/music/B.mp3", "/music/C.mp3", "1|Album|"),
            changedDownloadedSongKeys(
                listOf(keyed, blankKey),
                listOf(keyed.copy(fileSize = 9L), noKey)
            )
        )
    }

    @Test
    fun `latest progress overlays only an unambiguous match for the task attempt`() {
        val task = DownloadTask(song, progress = null, status = DownloadStatus.DOWNLOADING, attemptId = 2L)
        val current = progress("op-1", attemptId = 2L, bytes = 10L)

        assertSame(emptyList<DownloadTask>(), projection.overlayLatestProgress(emptyList(), mapOf("op-1" to current)))
        val tasks = listOf(task)
        assertSame(tasks, projection.overlayLatestProgress(tasks, emptyMap()))

        assertEquals(current, overlay(task, current).progress)
        val attemptless = progress("op-1", attemptId = null, bytes = 7L)
        assertEquals(attemptless, overlay(task, attemptless).progress)
        assertSame(task, overlay(task, progress("op-1", attemptId = 1L, bytes = 7L)))
        assertSame(task, overlay(task, current.copy(songKey = "other")))
        assertSame(task, overlay(task, current, progress("op-2", attemptId = 2L, bytes = 20L)))
    }

    @Test
    fun `task operation disambiguates competing progress for the same attempt`() {
        val owned = progress("op-2", attemptId = 2L, bytes = 5L)
        val task = DownloadTask(song, progress = owned, status = DownloadStatus.DOWNLOADING, attemptId = 2L)

        val merged = overlay(task, progress("op-1", attemptId = 2L, bytes = 30L), progress("op-2", attemptId = 2L, bytes = 20L))

        assertEquals("op-2", merged.progress?.operationId)
        assertEquals(20L, merged.progress?.bytesRead)
        assertSame(task, overlay(task, owned))
    }

    @Test
    fun `a list without newer progress is handed on as it is`() {
        val running = DownloadTask(song, progress("op-1", 2L, bytes = 20L), DownloadStatus.DOWNLOADING, attemptId = 2L)
        val waiting = DownloadTask(testSong(2L), progress = null, status = DownloadStatus.QUEUED, attemptId = 3L)
        val tasks = listOf(waiting, running)

        assertSame(tasks, projection.overlayLatestProgress(tasks, mapOf("op-1" to progress("op-1", 2L, bytes = 20L))))
        assertSame(tasks, projection.overlayLatestProgress(tasks, mapOf("op-9" to progress("op-9", 9L, bytes = 90L))))

        val updated = projection.overlayLatestProgress(tasks, mapOf("op-1" to progress("op-1", 2L, bytes = 30L)))
        assertSame(waiting, updated.first())
        assertEquals(30L, updated.last().progress?.bytesRead)
    }

    private fun overlay(task: DownloadTask, vararg progress: DownloadProgress): DownloadTask {
        val latest = progress.withIndex().associate { (index, value) -> "p$index" to value }
        return projection.overlayLatestProgress(listOf(task), latest).single()
    }

    private fun progress(operationId: String, attemptId: Long?, bytes: Long): DownloadProgress {
        return DownloadProgress(
            songKey = key,
            songId = song.id,
            fileName = "Song.mp3",
            bytesRead = bytes,
            totalBytes = 100L,
            speedBytesPerSec = 0L,
            attemptId = attemptId,
            operationId = operationId
        )
    }

    private fun downloaded(path: String, stableKey: String?): DownloadedSong {
        return DownloadedSong(
            id = 1L,
            name = "Song",
            artist = "Artist",
            album = "Album",
            filePath = path,
            fileSize = 1L,
            downloadTime = 1L,
            stableKey = stableKey
        )
    }
}
