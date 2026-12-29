package moe.ouom.neriplayer.core.download.manager.commit

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.catalogRuntime
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.manager.state.TerminalTemporaryWriteCleanupState
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class FinalizedDownloadPublicationTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher)

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        scope.cancel()
        dispatcher.scheduler.runCurrent()
        ManagedDownloadStorage.invalidateSnapshotForTest()
        harness.tearDown()
    }

    @Test
    fun `a stale completion publishes the reconciled audio without a scan and removes the leftover pending file`() = runBlocking {
        val context = harness.context
        val manager = harness.manager
        val song = testSong(93_091L).copy(durationMs = 2_000L)
        val root = ManagedDownloadRootResolver.defaultRootDirectory(context).apply { mkdirs() }
        val file = File(root, "Ready.m4a")
        val fixture = "/download/finalized-audio/flac-in-mp4.m4a"
        checkNotNull(FinalizedDownloadPublicationTest::class.java.getResourceAsStream(fixture)).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val ready = ManagedDownloadStoredEntryMapper.fromFile(file)
        val old = File(root, ".tmp/Ready.m4a.npdl_pending.op-1.pending").apply {
            parentFile?.mkdirs()
            writeText("old audio")
        }
        val pending = ManagedDownloadStoredEntryMapper.fromFile(old)
        check(manager.downloadedAudioMetadataStore.persist(
            context, ready, song, metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = "op-1"
        ))
        val catalog = DownloadedSongCatalogState()
        val persistence = DownloadCatalogPersistenceState<FastIndexPersistenceRequest>()
        val publication = DownloadCatalogPublication(
            scope, catalog, DownloadedSongDeleteState(), persistence, manager.downloadedSongCatalogStore,
            mock(DownloadCatalogPublicationPort::class.java)
        )
        val references = mock(AudioDownloadReferences::class.java)
        val cleanup = DownloadCommitArtifacts(
            scope, references, manager.cancellationRecovery, manager.downloadCancellation,
            manager.downloadedAudioMetadataStore, manager.executionState, manager.managedDownloadArtifactCoordinator,
            manager.taskStore, TerminalTemporaryWriteCleanupState(), mock(DownloadExistingAudio::class.java)
        )
        val visibleAtRelease = mutableListOf<String?>()
        val bridge = mock(AudioDownloadReferenceRegistry::class.java) {
            visibleAtRelease += catalog.songs.value.singleOrNull()?.mediaUri
            null
        }
        val finalized = DownloadFinalizedPublication(
            manager.admission, buildAudioDownloadCollaborators().operationRegistry,
            references, mock(DownloadBatchRequests::class.java),
            cleanup, bridge,
            mock(DownloadCorePublicationCoordinator::class.java) { ready },
            catalogRuntime(scope, catalog, publication), manager.downloadedAudioMetadataStore,
            manager.managedDownloadArtifactCoordinator, manager.taskStore, mock(DownloadTaskPresentationUpdates::class.java)
        )

        val result = finalized.publishFinalizedDownload(
            context, song, pending, sidecarReferences = null, expectedAttemptId = null,
            operationId = "op-1", expectedArtifactLeaseId = null, allowMissingTask = true
        )

        assertEquals(FinalizedDownloadPublicationResult.PUBLISHED, result)
        assertEquals(listOf(ready.mediaUri), visibleAtRelease)
        assertEquals(ready.mediaUri, catalog.songs.value.single().mediaUri)
        assertNull(persistence.reconcileJob)
        assertTrue(file.isFile)
        assertFalse(old.exists())
    }
}
