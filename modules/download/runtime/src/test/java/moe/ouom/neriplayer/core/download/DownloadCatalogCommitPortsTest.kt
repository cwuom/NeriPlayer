package moe.ouom.neriplayer.core.download

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearCoordinatorPort
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearRecoveryPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerCatalogDeleteFilesPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerCatalogDeletionPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerDeleteWaitingTasksPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.GlobalDownloadManagerCatalogMetadataPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.GlobalDownloadManagerCatalogScanPort
import moe.ouom.neriplayer.core.download.manager.catalog.playback.GlobalDownloadManagerCatalogPlaybackPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCommitArtifactsPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCoreCommitPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCorePublicationRecoveryPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerEnrichmentPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerFinalizationPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerFinalizedPublicationPort
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadCatalogCommitPortsTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager
    private val song = testSong(8_416L)

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `clear coordinator ignores an untracked cancellation`() {
        val unusedContext = mock(Context::class.java)
        val songKey = song.stableKey()

        GlobalDownloadManagerClearCoordinatorPort.scheduleCancellationConvergence(
            unusedContext, songKey, cancellationGeneration = null, operationIds = emptySet()
        )

        assertFalse(manager.downloadCancellation.hasConvergence(songKey))
        verifyNoInteractions(unusedContext)
    }

    @Test
    fun `clear recovery reuses the persisted full delete fence`() = runBlocking {
        val fence = PersistentDownloadClearFenceStore
        fence.beginClear(DownloadClearPurpose.FULL_LIBRARY_DELETE)
        assertTrue(fence.activate(harness.context))

        val request = GlobalDownloadManagerClearRecoveryPort.requestAllDownloadTaskCancellation(
            DownloadClearPurpose.FULL_LIBRARY_DELETE, forceConvergence = false
        )

        withTimeout(10_000L) { request.join() }
        assertFalse(fence.hasPersistedFence(harness.context))
    }

    @Test
    fun `delete adapters ignore empty cancellation and retry requests`() {
        val unusedContext = mock(Context::class.java)
        assertNull(GlobalDownloadManagerCatalogDeleteFilesPort.requestDownloadTaskCancellation(emptyList()))
        GlobalDownloadManagerCatalogDeletionPort.scheduleDeleteCleanupRetry(unusedContext, emptyList(), null)
        verifyNoInteractions(unusedContext)
    }

    @Test
    fun `scan adapter holds the original facade monitor`() {
        assertTrue(GlobalDownloadManagerCatalogScanPort.withCatalogRefreshMonitor {
            Thread.holdsLock(manager)
        })
        assertFalse(Thread.holdsLock(manager))
    }

    @Test
    fun `catalog metadata adapter projects the stored audio reference`() {
        val entry = StoredEntry("song.mp3", "/music/song.mp3", "", "/music/song.mp3", 120L, 15L)
        val downloaded = GlobalDownloadManagerCatalogMetadataPort.buildOptimisticDownloadedSong(song, entry, null)

        assertEquals(entry.reference, downloaded.filePath)
        assertEquals(entry.sizeBytes, downloaded.fileSize)
    }

    @Test
    fun `playback adapter returns no cached match without probing storage`() {
        val unusedContext = mock(Context::class.java)
        assertNull(GlobalDownloadManagerCatalogPlaybackPort.findFastCachedDownloadedSong(unusedContext, song))
        verifyNoInteractions(unusedContext)
    }

    @Test
    fun `delete wait adapter publishes progress for the operation`() {
        val operationId = "delete-wait-port-test"
        val progress = manager.progressCheckpoints.latestProgressStore
        try {
            GlobalDownloadManagerDeleteWaitingTasksPort.publishDownloadStage(
                song, DownloadStage.WAITING_DELETE_CLEANUP, operationId, 9L, 0L, 0L
            )
            assertEquals(DownloadStage.WAITING_DELETE_CLEANUP, progress.latest(operationId)?.stage)
            assertEquals(9L, progress.latest(operationId)?.attemptId)
        } finally {
            progress.remove(operationId)
        }
    }

    @Test
    fun `commit and finalization adapters update the same task attempt`() {
        val songKey = song.stableKey()
        val attemptId = checkNotNull(manager.taskStore.prepareDownloadTask(song))
        val updates = listOf(
            GlobalDownloadManagerCoreCommitPort::updateTaskStatus,
            GlobalDownloadManagerCorePublicationRecoveryPort::updateTaskStatus,
            GlobalDownloadManagerFinalizedPublicationPort::updateTaskStatus,
            GlobalDownloadManagerFinalizationPort::updateTaskStatus
        )
        try {
            for (update in updates) {
                manager.updateTaskStatus(songKey, DownloadStatus.QUEUED, attemptId, settleBatchPresentation = false)
                update(songKey, DownloadStatus.WAITING_NETWORK, attemptId, false, null, null)
                assertEquals(DownloadStatus.WAITING_NETWORK, manager.taskStore.findTask(songKey)?.status)
            }
        } finally {
            manager.removeDownloadTask(songKey, attemptId)
        }
    }

    @Test
    fun `enrichment adapter leaves a missing operation alone`() = runBlocking {
        assertFalse(GlobalDownloadManagerEnrichmentPort.requeueInvalidCoreAudio(
            harness.context, song, "missing-enrichment-operation", null, null,
            "CORE_AUDIO_IDENTITY_MISMATCH", directoryLeaseOwned = true
        ))
    }

    @Test
    fun `artifact cleanup adapter leaves the task when there is no audio to clean`() = runBlocking {
        val songKey = song.stableKey()
        val attemptId = checkNotNull(manager.taskStore.prepareDownloadTask(song))
        try {
            GlobalDownloadManagerCommitArtifactsPort.cleanupUnfinalizedDownloadForRetry(
                harness.context, song, forceStorageRefresh = false
            )
            assertEquals(attemptId, manager.taskStore.findTask(songKey)?.attemptId)
        } finally {
            manager.removeDownloadTask(songKey, attemptId)
        }
    }
}
