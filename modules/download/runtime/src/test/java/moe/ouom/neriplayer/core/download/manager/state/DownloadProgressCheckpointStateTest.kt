package moe.ouom.neriplayer.core.download.manager.state

import android.content.Context
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.ActiveProgressCheckpointBinding
import moe.ouom.neriplayer.core.download.PendingProgressCheckpoint
import moe.ouom.neriplayer.core.download.policy.PendingWorkingProgressRecord
import moe.ouom.neriplayer.core.download.policy.PendingWorkingProgressSnapshot
import moe.ouom.neriplayer.core.download.policy.buildPendingWorkingProgressSnapshot
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class DownloadProgressCheckpointStateTest {
    private val state = DownloadProgressCheckpointState()
    private val context = mock(Context::class.java)

    private fun checkpoint(songKey: String, bytes: Long) = PendingProgressCheckpoint(
        context = context,
        progress = DownloadProgress(
            songKey = songKey,
            songId = 1L,
            fileName = "song",
            bytesRead = bytes,
            totalBytes = 100L,
            speedBytesPerSec = 0L
        ),
        binding = ActiveProgressCheckpointBinding(operationId = "op", attemptId = 1L)
    )

    @Test
    fun `binding is removed only by its owner`() {
        val first = ActiveProgressCheckpointBinding(operationId = "op", attemptId = 1L)
        val second = ActiveProgressCheckpointBinding(operationId = "op", attemptId = 2L)
        state.bind("song", first)
        assertSame(first, state.binding("song"))

        state.bind("song", second)
        assertFalse(state.unbind("song", first))
        assertSame(second, state.binding("song"))
        assertTrue(state.unbind("song", second))
        assertNull(state.binding("song"))
    }

    @Test
    fun `checkpoints coalesce per key and share one writer`() {
        val writer = Job()
        var launches = 0
        state.enqueueCheckpoint("a", checkpoint("a", 1L)) { launches += 1; writer }
        state.enqueueCheckpoint("a", checkpoint("a", 2L)) { launches += 1; Job() }
        state.enqueueCheckpoint("b", checkpoint("b", 3L)) { launches += 1; Job() }
        assertEquals(1, launches)
        assertTrue(state.hasPendingCheckpoints())

        val drained = state.drainCheckpointsOrRetireWriter()
        assertEquals(listOf(2L, 3L), drained?.map { it.progress.bytesRead })
        assertFalse(state.hasPendingCheckpoints())

        assertNull("an empty queue retires the writer", state.drainCheckpointsOrRetireWriter())
        val next = Job()
        state.enqueueCheckpoint("c", checkpoint("c", 4L)) { launches += 1; next }
        assertEquals(2, launches)
        writer.cancel()
        next.cancel()
    }

    @Test
    fun `retiring the writer lets the next checkpoint launch a new one`() {
        state.enqueueCheckpoint("a", checkpoint("a", 1L)) { Job() }
        assertEquals(1, state.drainCheckpointsOrRetireWriter()?.size)
        assertNull(state.drainCheckpointsOrRetireWriter())
        var launched = false
        state.enqueueCheckpoint("b", checkpoint("b", 2L)) { launched = true; Job() }
        assertTrue(launched)
    }

    @Test
    fun `working progress snapshot loads once after a successful read`() {
        assertSame(PendingWorkingProgressSnapshot.Empty, state.pendingWorkingProgressSnapshot)
        var loads = 0
        val failed = state.loadPendingWorkingProgressSnapshotOnce { loads += 1; null }
        assertSame(PendingWorkingProgressSnapshot.Empty, failed)

        val snapshot = buildPendingWorkingProgressSnapshot(
            listOf(PendingWorkingProgressRecord(operationId = "op", stableKey = "song", bytesWritten = 42L))
        )
        assertSame(snapshot, state.loadPendingWorkingProgressSnapshotOnce { loads += 1; snapshot })
        assertSame(snapshot, state.loadPendingWorkingProgressSnapshotOnce { loads += 1; null })
        assertEquals("a failed read is retried, a successful one is cached", 2, loads)
        assertEquals(42L, state.pendingWorkingProgressSnapshot.workingFileBytes("op", "song"))
    }

    @Test
    fun `latest progress store starts empty`() {
        assertTrue(state.latestProgressStore.snapshot.value.isEmpty())
    }
}
