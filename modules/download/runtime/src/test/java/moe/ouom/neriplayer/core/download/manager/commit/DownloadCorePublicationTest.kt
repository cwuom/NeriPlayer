package moe.ouom.neriplayer.core.download.manager.commit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadCorePublicationTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val context get() = harness.context
    private val fixture get() = harness.fixture
    private val dao get() = fixture.database.managedDownloadArtifactDao()
    private val manager = GlobalDownloadManager
    private val song = testSong(754L)
    private val operation = "core-publication"
    private val admission = mock(DownloadAdmission::class.java)
    private val updates = mock(DownloadTaskPresentationUpdates::class.java)
    private val playback = AudioDownloadReferenceRegistry(retentionMs = 60_000L, maxEntries = 4)
    private val operations = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
    private val promoter = mock(DownloadCorePublicationCoordinator::class.java)
    private val ticket get() = requireNotNull(manager.downloadAdmissionGate.openTicketOrNull())

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        DownloadOperationTrace.clearForTests()
        harness.tearDown()
    }

    @Test
    fun `a finalized orphan has a durable playable reference before enrichment is shown`() = runBlocking {
        val audio = finalizedAudio()
        val size = audio.pending.length()
        val catalog = manager.downloadedSongs.value
        val projections = mutableListOf<Pair<String?, String?>>()
        doAnswer {
            assertEquals(catalog, manager.downloadedSongs.value)
            val stored = runBlocking { dao.find(harness.rootKey(), song.stableKey()) }
            projections += stored?.audioReference to playback.peekCompletedAudioReference(song)?.reference
            Unit
        }.`when`(updates).publishDownloadStage(song, DownloadStage.ASSETS_ENRICHING, operation, null, size, size)
        // 发布首个增强进度后结束准入，避免启动后台任务
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { projections.isEmpty() }

        commit(audio)

        assertEquals("complete audio", audio.target.readText())
        assertEquals(listOf(audio.target.absolutePath to audio.target.absolutePath), projections)
        assertEquals("CORE_COMMITTED", dao.find(harness.rootKey(), song.stableKey())?.state)
        verify(updates).updateTaskStatusImpl(song.stableKey(), DownloadStatus.DOWNLOADING, null, false, operation)
        assertEquals(catalog, manager.downloadedSongs.value)
    }

    @Test
    fun `an expired ticket retains the promoted audio without publishing the old download`() = runBlocking {
        val audio = finalizedAudio()
        var current = true
        afterCoreCommit { current = false }
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { current }

        commit(audio)

        assertEquals("complete audio", audio.target.readText())
        assertFalse(audio.pending.exists())
        assertTrue(dao.findAllByStableKey(song.stableKey()).isEmpty())
        assertNull(playback.peekCompletedAudioReference(song))
        verifyNoInteractions(updates)
    }

    @Test
    fun `a clear starting after journal commit keeps the pending evidence out of the library`() = runBlocking {
        val audio = finalizedAudio()
        fixture.upsert(request(song, operation), "COMMITTING")
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { manager.admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation) }
        afterCoreCommit { harness.beginTaskClear() }

        commit(audio)

        assertEquals("CORE_COMMITTED", fixture.state(operation))
        assertEquals("complete audio", audio.pending.readText())
        assertTrue(audio.receipt.isFile)
        assertFalse(audio.target.exists())
        assertTrue(dao.findAllByStableKey(song.stableKey()).isEmpty())
        verifyNoInteractions(promoter, updates)
    }

    @Test
    fun `only the migration owner can finalize the pending audio and metadata while writes are fenced`() = runBlocking {
        harness.card.renameWorks = true
        val audio = PendingCoreAudio(harness.card.file(""), song, operation)
        val entry = audio.entry(harness.card)
        val metadata = mock(DownloadedAudioMetadataStore::class.java)
        `when`(metadata.read(context, entry)).thenReturn(audio.metadata)
        val finalization = DownloadFinalization(
            manager.admission, manager.catalogArtifacts, manager.catalogPublication, manager.commitArtifacts,
            playback, core(manager.corePublicationCoordinator), manager.downloadCancellation, manager.downloadRuntime,
            metadata, manager.managedDownloadArtifactCoordinator, manager.scheduling, manager.taskStore, updates
        )
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { playback.peekCompletedAudioReference(song) == null }
        suspend fun finish(owned: Boolean) = finalization.finalizeCompletedDownload(
            context, song, operationId = operation, storedAudioHint = entry, allowMissingTask = true,
            directoryMutationLeaseOwned = owned, directoryUri = harness.card.tree.toString(),
            admissionTicket = ticket, admissionAlreadyHeld = true
        )

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            val failure = runCatching { finish(false) }.exceptionOrNull()
            assertTrue(failure is DownloadStorageMutationDeferredException)
            assertTrue(audio.pending.isFile)
            assertFalse(audio.target.exists())
            verifyNoInteractions(metadata)
            finish(true)
        }

        assertEquals("complete audio", audio.target.readText())
        assertEquals(song.stableKey(), JSONObject(audio.receipt.readText()).getString("stableKey"))
        assertFalse(audio.pending.exists())
        assertFalse(audio.pendingReceipt.exists())
        val row = dao.findAllByStableKey(song.stableKey()).single()
        assertEquals(harness.card.document(audio.target.name).toString(), row.audioReference)
        assertEquals("CORE_COMMITTED", row.state)
    }

    @Test
    fun `only the migration owner can start sidecar downloads while writes are fenced`() = runBlocking {
        val audio = harness.defaultFolder.resolve("track.mp3").apply { writeText("audio") }.toStoredEntry()
        val downloaded = mutableListOf<StoredEntry>()
        val sidecars = mock(AudioDownloadSidecars::class.java) { invocation ->
            downloaded += invocation.getArgument<StoredEntry>(2)
            DownloadedSidecarReferences()
        }
        val enrichment = DownloadEnrichment(
            admission, sidecars, manager.commitArtifacts, manager.corePublicationCoordinator,
            manager.corePublicationRecovery, manager.downloadCancellation, manager.downloadedAudioMetadataStore,
            manager.executionState, manager.finalizedPublication, manager.managedDownloadArtifactCoordinator, stub()
        )
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { downloaded.isEmpty() }
        suspend fun enrich(owned: Boolean) = enrichment.enrichCoreCommittedDownload(
            context, song, audio, existingMetadataHint = null, operationId = operation,
            artifactLeaseId = null, expectedAttemptId = null, traceToken = null,
            allowMissingTask = true, directoryMutationLeaseOwned = owned, admissionTicket = ticket
        )

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            val failure = runCatching { enrich(false) }.exceptionOrNull()
            assertTrue(failure is DownloadStorageMutationDeferredException)
            assertTrue(downloaded.isEmpty())
            fixture.upsert(request(song, operation), "CORE_COMMITTED")
            enrich(true)
        }

        assertEquals(listOf(audio), downloaded)
        assertEquals("ASSETS_ENRICHING", fixture.state(operation))
    }

    @Test
    fun `a conflicting migration receipt leaves a recoverable operation pointing at the pending audio`() = runBlocking {
        val audio = PendingCoreAudio(harness.defaultFolder, song, operation)
        audio.receipt.writeText(JSONObject().put("stableKey", testSong(755L).stableKey()).toString())
        fixture.upsert(request(song, operation), "COMMITTING")
        // 恢复凭据落盘后不再准入后台重试
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenReturn(true, true, false)

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            commit(audio, owned = true)
        }

        assertEquals("complete audio", audio.pending.readText())
        assertTrue(audio.pendingReceipt.isFile)
        assertFalse(audio.target.exists())
        val row = fixture.row(operation)
        assertEquals("DEGRADED_COMPLETE", row.state)
        assertEquals("CORE_PUBLICATION_PENDING_DURING_DIRECTORY_MUTATION", row.lastErrorCode)
        assertTrue(requireNotNull(fixture.read(operation)).preserveStaging)
        assertEquals(audio.pending.absolutePath, dao.findAllByStableKey(song.stableKey()).single().audioReference)
    }

    @Test
    fun `deferred publication records the pending audio as committed and preserves staging`() = runBlocking {
        val audio = PendingCoreAudio(harness.defaultFolder, song, operation)
        val lease = request(song, operation).artifactLeaseId
        manager.managedDownloadArtifactCoordinator.claim(context, song, leaseOwnerId = lease)

        deferPublication(audio, lease)

        val artifact = dao.findAllByStableKey(song.stableKey()).single()
        assertEquals("CORE_COMMITTED", artifact.state)
        assertEquals(lease, artifact.leaseId)
        assertEquals(audio.pending.absolutePath, artifact.audioReference)
        assertTrue(requireNotNull(fixture.read(operation)).preserveStaging)
        assertEquals("DEGRADED_COMPLETE", fixture.state(operation))
        assertFalse(audio.target.exists())
    }

    @Test
    fun `a replaced lease still protects staging without overwriting the new artifact`() = runBlocking {
        val audio = PendingCoreAudio(harness.defaultFolder, song, operation)
        manager.managedDownloadArtifactCoordinator.claim(context, song, leaseOwnerId = "replacement")
        val replacement = dao.findAllByStableKey(song.stableKey()).single()

        deferPublication(audio, "old-lease")

        assertEquals(replacement, dao.findAllByStableKey(song.stableKey()).single())
        assertTrue(requireNotNull(fixture.read(operation)).preserveStaging)
        assertTrue(audio.pending.isFile)
        assertTrue(audio.pendingReceipt.isFile)
    }

    private suspend fun deferPublication(audio: PendingCoreAudio, lease: String) {
        fixture.upsert(request(song, operation, artifactLeaseId = lease), "CORE_COMMITTED")
        assertFalse(requireNotNull(fixture.read(operation)).preserveStaging)
        // 写完恢复凭据就结束准入，避免启动后台任务
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenReturn(true, false)
        recovery(promoter).deferPendingCorePublication(
            context, song, audio.entry(), audio.metadata, lease, expectedAttemptId = null,
            operationId = operation, admissionTicket = ticket, reason = "CORE_PUBLICATION_HOST_CANCELLED"
        )
    }

    @Test
    fun `sidecar cancellation persists a degraded operation before scheduling recovery`() = runBlocking {
        val scheduled = mutableListOf<Pair<String, String?>>()
        doAnswer {
            val row = runBlocking { fixture.row(operation) }
            scheduled += row.state to row.lastErrorCode
            Unit
        }.`when`(admission).scheduleStartupArtifactRecovery(context)

        cancelSidecars()

        assertEquals(listOf("DEGRADED_COMPLETE" to "ASSET_ENRICHMENT_CANCELLED"), scheduled)
        assertEquals("DEGRADED_COMPLETE", fixture.state(operation))
    }

    @Test
    fun `stopping during a sidecar download prevents automatic recovery`() = runBlocking {
        cancelSidecars { fixture.rewrite(operation) { it.copy(stopRequestedByUser = true) } }

        val row = fixture.row(operation)
        assertTrue(row.stopRequestedByUser)
        assertEquals("ASSETS_ENRICHING", row.state)
        verify(admission, never()).scheduleStartupArtifactRecovery(context)
    }

    private suspend fun cancelSidecars(beforeCancel: suspend () -> Unit = {}) {
        fixture.upsert(request(song, operation), "CORE_COMMITTED")
        val audio = harness.defaultFolder.resolve("track.mp3").apply { writeText("audio") }.toStoredEntry()
        val cancellation = CancellationException("sidecar interrupted")
        var started = false
        val sidecars = mock(AudioDownloadSidecars::class.java) {
            runBlocking {
                started = fixture.state(operation) == "ASSETS_ENRICHING"
                beforeCancel()
            }
            throw cancellation
        }
        val enrichment = DownloadEnrichment(
            admission, sidecars, manager.commitArtifacts, manager.corePublicationCoordinator,
            recovery(promoter), manager.downloadCancellation, manager.downloadedAudioMetadataStore,
            manager.executionState, manager.finalizedPublication, manager.managedDownloadArtifactCoordinator, stub()
        )
        `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, song.stableKey(), operation))
            .thenAnswer { !started }
        val failure = runCatching {
            enrichment.enrichCoreCommittedDownload(
                context, song, audio, existingMetadataHint = null, operationId = operation,
                artifactLeaseId = null, expectedAttemptId = null, traceToken = null,
                allowMissingTask = true, directoryMutationLeaseOwned = false, admissionTicket = ticket
            )
        }.exceptionOrNull()
        assertTrue(started)
        assertSame(cancellation, failure)
    }

    private fun afterCoreCommit(action: () -> Unit) {
        DownloadOperationTrace.installObserver { timing ->
            if (timing.operationId == operation && timing.markNs(DownloadOperationTracePhase.CORE_COMMITTED) != null) {
                action()
            }
        }
    }

    private suspend fun finalizedAudio(): PendingCoreAudio {
        val audio = PendingCoreAudio(harness.defaultFolder, song, operation, finalized = true)
        `when`(promoter.promoteBeforePublication(context, song, audio.entry())).thenAnswer {
            check(audio.pending.renameTo(audio.target))
            audio.target.toStoredEntry()
        }
        return audio
    }

    private suspend fun commit(audio: PendingCoreAudio, owned: Boolean = false) {
        core(promoter).completeCoreDownloadAndEnqueueEnrichment(
            context, song, audio.entry(), audio.metadata, artifactLeaseId = null, expectedAttemptId = null,
            operationId = operation, allowMissingTask = true, directoryMutationLeaseOwned = owned,
            directoryUri = null, admissionTicket = ticket
        )
    }

    private fun recovery(publication: DownloadCorePublicationCoordinator) =
        DownloadCorePublicationRecovery(
            admission, stub(), operations, stub(), publication, manager.downloadCancellation,
            manager.downloadedAudioMetadataStore, manager.managedDownloadArtifactCoordinator, stub(), stub(), updates
        )

    private fun core(publication: DownloadCorePublicationCoordinator): DownloadCoreCommit {
        return DownloadCoreCommit(
            admission, stub(), stub(), operations, AudioDownloadReferences(operations, playback),
            manager.catalogArtifacts, manager.catalogPublication, publication, recovery(publication),
            manager.downloadedAudioMetadataStore, manager.enrichment, manager.executionState,
            manager.managedDownloadArtifactCoordinator, stub(), updates
        )
    }

    private inline fun <reified T : Any> stub(): T = mock(T::class.java)
}
