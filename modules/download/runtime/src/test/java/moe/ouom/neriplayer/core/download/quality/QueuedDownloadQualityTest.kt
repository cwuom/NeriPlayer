package moe.ouom.neriplayer.core.download.quality

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class QueuedDownloadQualityTest {
    private val fixture = DownloadExecutionRoomFixture()
    private val old = DownloadAudioQualitySelection("standard", "low", "low")
    private val chosen = DownloadAudioQualitySelection("lossless", "very_high", "hires")

    @After
    fun closeFixture() = fixture.close()

    @Test
    fun `an older copy written later does not bring the old quality back`() = runBlocking {
        val read = request(testSong(1L), attemptId = 3L).copy(downloadAudioQuality = old)
        fixture.upsert(read, "QUEUED")
        assertEquals(chosen, changeQueuedDownloadQuality(fixture.database, read, chosen).downloadAudioQuality)

        for (state in listOf("QUEUED", "RUNNING")) {
            val stored = DownloadExecutionRoomStore.upsert(fixture.context, read, state, database = fixture.database)
            assertEquals("the caller hears what is stored", chosen, stored.downloadAudioQuality)
            assertEquals(chosen, fixture.read(read.operationId)?.downloadAudioQuality)
        }
    }

    @Test
    fun `a download without a stored quality takes the one that is written`() = runBlocking {
        val read = request(testSong(2L))
        fixture.upsert(read, "QUEUED")
        fixture.upsert(read.copy(downloadAudioQuality = chosen), "QUEUED")
        assertEquals(chosen, fixture.read(read.operationId)?.downloadAudioQuality)
    }

    @Test
    fun `only downloads that have not started change`() = runBlocking {
        val changed = listOf("QUEUED", "PENDING_QUEUE", "RETRYABLE", "WAITING_STORAGE_MUTATION", "RUNNING", "CORE_COMMITTED")
            .mapIndexed { index, state ->
                val request = request(testSong(10L + index)).copy(downloadAudioQuality = old)
                fixture.upsert(request, state)
                val used = changeQueuedDownloadQuality(fixture.database, request, chosen)
                assertEquals(state, used.downloadAudioQuality, fixture.read(request.operationId)?.downloadAudioQuality)
                state to (used.downloadAudioQuality == chosen)
            }
        assertEquals(listOf("RUNNING", "CORE_COMMITTED"), changed.filterNot { it.second }.map { it.first })
        val gone = request(testSong(20L)).copy(downloadAudioQuality = old)
        assertEquals(gone, changeQueuedDownloadQuality(fixture.database, gone, chosen))
    }
}
