package moe.ouom.neriplayer.core.download.manager.facade

import android.app.Application
import androidx.work.ListenableWorker
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.manager.commit.clearTemporaryWriteJournal
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.MIGRATION_PENDING_ARTIFACT_BLOCKED_ERROR_CODE
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.download.storage.migration.migrationWorker
import moe.ouom.neriplayer.core.download.storage.migration.runMigrationStep
import moe.ouom.neriplayer.core.download.storage.migration.withMigrationWorker
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason.DIRECTORY_CHANGE
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.WaitingForRetry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MigrationPendingRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val folders = FolderScanTestHarness(directory)
    private val context get() = folders.context
    private val journal = DownloadExecutionRoomStore

    @Before
    fun setUp() = folders.setUp()

    @After
    fun tearDown() {
        try {
            clearTemporaryWriteJournal(context, folders.defaultFolder)
        } finally {
            folders.tearDown()
        }
    }

    @Test
    fun `preflight keeps the waiting directory change and ignores metadata without audio`() = runBlocking {
        val processing = ManagedLibraryProcessingCoordinator
        val id = requireNotNull(processing.ensureWaitingForRetry(context, DIRECTORY_CHANGE))
        try {
            val metadata = File(folders.defaultFolder, "alone.mp3$PENDING_METADATA_SUFFIX")
            metadata.writeText(JSONObject().put("audioFileName", "alone.mp3").put("stableKey", "alone").toString())

            val result = runMigrationStep { GlobalDownloadManager.reconcilePendingDownloadsBeforeMigrationDetailed(context) }

            assertEquals(WaitingForRetry(id, DIRECTORY_CHANGE), processing.restore(context))
            assertTrue(metadata.isFile)
            assertEquals(0, result.remainingArtifactCount)
            assertTrue(result.isConverged)
        } finally {
            processing.complete(context, id)
        }
    }

    @Test
    fun `private source recovery removes cancelled pairs before counting audio and keeps stopped files`() = runBlocking {
        val cancelled = pending(101L, "CANCELLED")
        val stopping = pending(102L, "CANCEL_REQUESTED")
        folders.useCard()
        val stopped = pending(103L, "STOPPED")

        val result = runMigrationStep { GlobalDownloadManager.reconcilePendingDownloadsBeforeMigrationDetailed(context) }

        assertFalse(ManagedDownloadDirectoryMutationFence.isChangeRequested())
        assertTrue(result.initialScanComplete)
        assertEquals(1, result.discoveredAudioCount)
        assertEquals(1, result.attemptedAudioCount)
        assertTrue((cancelled + stopping).none { it.exists() })
        assertTrue(stopped.all { it.isFile })
        assertTrue(result.remainingArtifactCount > 0)
        assertFalse(result.isConverged)
    }

    @Test
    fun `private source recovery reads the private sidecar even when the card has the same file name`() = runBlocking {
        val source = pending(104L, "COMMITTING")
        folders.useCard()
        val other = folders.card.file(source.last().name)
        val contents = JSONObject(source.last().readText()).put("operationId", "other").toString()
        other.writeText(contents)

        val result = runMigrationStep { GlobalDownloadManager.reconcilePendingDownloadsBeforeMigrationDetailed(context) }

        assertEquals(1, result.discoveredAudioCount)
        assertEquals("CORE_COMMITTED", journal.state(context, "op-104"))
        assertEquals(contents, other.readText())
        assertTrue(source.all { it.isFile })
    }

    @Test
    fun `blocked migration waits without copying and stops automatic retries when its budget is spent`() = runBlocking {
        val source = pending(105L, "STOPPED")
        // 将迁移结束后触发的普通下载恢复留到检查点核对完毕
        GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot.withLock {
            folders.withMigrationWorker(
                workerContext = context, sourceDirectory = null, targetDirectory = folders.card.tree.toString()
            ) { worker, store ->
                val first = runMigrationStep { worker.doWork() }

                assertEquals(ListenableWorker.Result.retry(), first)
                assertTrue(ManagedLibraryProcessingCoordinator.restore(context) is WaitingForRetry)
                val request = requireNotNull(store.readRequest())
                assertTrue(request.autoResume)
                assertEquals(worker.id.toString(), request.workId)
                assertTrue(source.all { it.isFile })
                assertTrue(folders.card.file("").listFiles().orEmpty().isEmpty())

                store.recordRequest(request.copy(retryAttemptOffset = 2))
                val retry = migrationWorker(context, worker.id, worker.inputData)
                val last = runMigrationStep { retry.doWork() }
                val message = last.outputData.getString(ManagedDownloadMigrationWorker.KEY_ERROR_MESSAGE)
                assertTrue(message.orEmpty().contains(MIGRATION_PENDING_ARTIFACT_BLOCKED_ERROR_CODE))
                assertFalse(requireNotNull(store.readRequest()).autoResume)
            }
        }
    }

    private suspend fun pending(id: Long, state: String): List<File> {
        val operation = request(testSong(id).copy(sourceStableKey = "$id|netease|"))
        journal.upsert(context, operation, state)
        val name = "$id.mp3"
        val audio = File(folders.defaultFolder, "$name$PENDING_AUDIO_WRITE_MARKER.recovery.pending")
        val sidecar = File(folders.defaultFolder, "$name$PENDING_METADATA_SUFFIX")
        audio.writeBytes(ByteArray(64))
        sidecar.writeText(JSONObject()
            .put("stableKey", operation.song.stableKey()).put("songId", id)
            .put("audioFileName", name).put("operationId", operation.operationId)
            .put("downloadFinalized", false).put("artifactState", "COMMITTING").toString())
        return listOf(audio, sidecar)
    }
}
