package moe.ouom.neriplayer.core.player.download.progress

import java.io.IOException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.DownloadExecutionHostTestSupport
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.runtime.withDownloadTestContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioDownloadProgressStoreTest {

    private val visible = AudioDownloadProgressStore(bufferCapacity = 2)
    private val cancellation = AudioDownloadCancellation(
        AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership()),
        visible,
        AudioDownloadManager.hlsResumeStore
    )

    @Test
    fun `a cancelled HTTP call cannot hide progress from the replacement operation`() {
        val replacement = progress("new", 2L, 40L)
        visible.publish(replacement, nowNs = 0L)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.call().cancel()
            throw IOException("cancelled")
        }.build()
        val request = Request.Builder().url("https://example.invalid/audio").build()

        assertThrows(CancellationException::class.java) {
            cancellation.executeTrackedCall(client, request, "song", "old") { error("unexpected response") }
        }

        assertEquals(replacement, visible.currentProgress())
    }

    @Test
    fun `late cancellation must match both the operation and attempt to hide progress`() {
        val context = object : DownloadExecutionHostTestSupport() {}.mockContext()
        withDownloadTestContext(context) {
            val replacement = progress("new", 2L, 40L)
            visible.publish(replacement, nowNs = 0L)
            fun cancel(operation: String, attempt: Long) {
                assertThrows(CancellationException::class.java) {
                    cancellation.ensureSongDownloadNotCancelled(
                        "song", "transfer", attemptId = attempt, operationId = operation
                    )
                }
            }

            cancel("new", 1L)
            assertEquals(replacement, visible.currentProgress())
            cancel("old", 2L)
            assertEquals(replacement, visible.currentProgress())
            cancel("new", 2L)
            assertNull(visible.currentProgress())
        }
    }

    @Test
    fun `latest progress uses deltas while snapshot publication is bounded`() = runTest {
        val store = AudioDownloadProgressStore(bufferCapacity = 4)
        val received = mutableListOf<DownloadProgress>()
        val collector = backgroundScope.launch(
            UnconfinedTestDispatcher(testScheduler)
        ) {
            store.latestProgressEvents.take(3).collect { progress ->
                received += progress
            }
        }
        val first = progress(bytesRead = 10L)
        val second = progress(bytesRead = 20L)
        val final = progress(
            bytesRead = 100L,
            stage = DownloadStage.FINALIZING
        )

        store.publish(first, nowNs = 0L)
        store.publish(second, nowNs = 1L)

        assertEquals(first, store.latestProgressByOperation.value.getValue("operation"))

        store.publish(final, nowNs = 2L)
        collector.join()

        assertEquals(listOf(first, second, final), received)
        assertEquals(final, store.latestProgressByOperation.value.getValue("operation"))
    }

    @Test
    fun `snapshot refreshes after bounded interval without losing latest value`() {
        val store = AudioDownloadProgressStore(bufferCapacity = 2)
        val first = progress(bytesRead = 1L)
        val second = progress(bytesRead = 2L)

        store.publish(first, nowNs = 0L)
        store.publish(second, nowNs = 450_000_000L)

        assertEquals(second, store.latestProgressByOperation.value.getValue("operation"))
        assertEquals(second, store.latestProgressForSong("song"))
    }

    @Test
    fun `clearing an old owner keeps replacement progress visible`() {
        val store = AudioDownloadProgressStore(bufferCapacity = 2)
        val old = progress(operationId = "old", attemptId = 1L, bytesRead = 10L)
        val replacement = progress(operationId = "new", attemptId = 2L, bytesRead = 20L)

        store.publish(old, nowNs = 0L)
        store.publish(replacement, nowNs = 1L)
        store.clearPublished(
            songKey = "song",
            expectedAttemptId = old.attemptId,
            expectedOperationId = old.operationId
        )

        assertNull(store.latestProgressForSong("song", operationId = "old"))
        assertEquals(
            replacement,
            store.latestProgressForSong("song", operationId = "new")
        )
        // 旧 owner 清理不能误删替代 operation 的可见进度
        assertEquals(replacement, store.currentProgress())
    }

    private fun progress(
        operationId: String = "operation",
        attemptId: Long = 1L,
        bytesRead: Long,
        stage: DownloadStage =
            DownloadStage.TRANSFERRING
    ): DownloadProgress {
        return DownloadProgress(
            songKey = "song",
            songId = 1L,
            fileName = "song.flac",
            bytesRead = bytesRead,
            totalBytes = 100L,
            speedBytesPerSec = 10L,
            stage = stage,
            attemptId = attemptId,
            operationId = operationId
        )
    }
}
