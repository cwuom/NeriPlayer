package moe.ouom.neriplayer.core.download.manager.commit

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.catalogRuntime
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.recovery.artifactRecoveryForTest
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
import moe.ouom.neriplayer.data.identity.stableKey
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
        writeAudio(file)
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
        val visibleAtRelease = mutableListOf<String?>()
        val bridge = mock(AudioDownloadReferenceRegistry::class.java) {
            visibleAtRelease += catalog.songs.value.singleOrNull()?.mediaUri
            null
        }
        val finalized = finalizedPublication(catalog, persistence, bridge) { ready }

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

    /**
     * 恢复会给这首歌换一份新租约，发布必须带上它
     *
     * publishRecoveredPendingAudioLocked 不传 expectedArtifactLeaseId 或传旧的就会红：每次启动都登记不上，歌曲一直不出现
     */
    @Test
    fun `a finished song interrupted before publication joins the library on the next start`() = runBlocking {
        val context = harness.context
        val manager = harness.manager
        val song = testSong(93_092L).copy(durationMs = 2_000L)
        val operation = request(song)
        harness.fixture.upsert(operation, "CORE_COMMITTED")
        val artifacts = manager.managedDownloadArtifactCoordinator
        check(artifacts.claim(context, song, leaseOwnerId = operation.artifactLeaseId) is ManagedDownloadArtifactClaim.Acquired)
        val root = ManagedDownloadRootResolver.defaultRootDirectory(context).apply { mkdirs() }
        val unpublished = File(root, ".tmp/Interrupted.m4a.npdl_pending.${operation.operationId}.pending")
        writeAudio(unpublished)
        val pending = ManagedDownloadStoredEntryMapper.fromFile(unpublished)
        check(manager.downloadedAudioMetadataStore.persist(
            context, pending, song, metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED,
            resolveExistingSidecars = false, operationId = operation.operationId
        ))
        check(artifacts.markCoreCommitted(context, song, pending, operation.artifactLeaseId).isApplied)
        val published = File(root, "Interrupted.m4a")
        val catalog = DownloadedSongCatalogState()
        val finalized = finalizedPublication(catalog) { audio ->
            check(File(audio.reference).renameTo(published))
            ManagedDownloadStoredEntryMapper.fromFile(published)
        }

        val summary = artifactRecoveryForTest(publication = finalized).recoverPendingAudioWritesFromRoot(context)

        assertEquals(1, summary.attemptedAudioCount)
        assertEquals(0, summary.failedAudioCount)
        assertEquals(song.stableKey() to published.absolutePath, catalog.songs.value.single().let { it.stableKey to it.filePath })
        assertEquals("FINALIZED", harness.fixture.state(operation.operationId))
        assertEquals("FINALIZED", harness.fixture.database.managedDownloadArtifactDao()
            .findAllByStableKey(song.stableKey()).single().state)
    }

    private fun writeAudio(file: File) {
        val fixture = "/download/finalized-audio/flac-in-mp4.m4a"
        file.parentFile?.mkdirs()
        checkNotNull(FinalizedDownloadPublicationTest::class.java.getResourceAsStream(fixture)).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }

    private fun finalizedPublication(
        catalog: DownloadedSongCatalogState,
        persistence: DownloadCatalogPersistenceState<FastIndexPersistenceRequest> = DownloadCatalogPersistenceState(),
        bridge: AudioDownloadReferenceRegistry = mock(AudioDownloadReferenceRegistry::class.java),
        promote: (StoredEntry) -> StoredEntry
    ): DownloadFinalizedPublication {
        val manager = harness.manager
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
        return DownloadFinalizedPublication(
            manager.admission, buildAudioDownloadCollaborators().operationRegistry,
            references, mock(DownloadBatchRequests::class.java),
            cleanup, bridge,
            mock(DownloadCorePublicationCoordinator::class.java) { call -> promote(call.getArgument(2)) },
            catalogRuntime(scope, catalog, publication), manager.downloadedAudioMetadataStore,
            manager.managedDownloadArtifactCoordinator, manager.taskStore, mock(DownloadTaskPresentationUpdates::class.java)
        )
    }
}
