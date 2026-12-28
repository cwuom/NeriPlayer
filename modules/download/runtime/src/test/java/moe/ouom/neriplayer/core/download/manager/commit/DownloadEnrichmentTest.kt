package moe.ouom.neriplayer.core.download.manager.commit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.DownloadPumpCompletion
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.writeFormalAudio
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadInvalidCoreRecovery
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.playback.LocalPlaybackReferenceResolution
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadEnrichmentTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val env = DownloadPublicationTestSupport(directory)
    private val manager = env.manager
    private val operation = env.operation.copy(attemptId = 71L)
    private val id = operation.operationId
    private val pump = PostCoreDownloadRecoveryWorker.scheduleCoordinator
    private val publication = mock(DownloadFinalizedPublication::class.java) {
        FinalizedDownloadPublicationResult.STALE
    }
    private var generation: Long? = null
    private val audio by lazy { env.audioFile("song.webm").apply { writeText("audio") }.toStoredEntry() }
    private lateinit var root: String

    @Before
    fun setUp() = runBlocking<Unit> {
        env.setUp()
        // 占住当前轮次，下一次恢复请求会留给同一宿主接手
        generation = requireNotNull(pump.reserveImmediate())
        root = ManagedDownloadStorage.currentSnapshotRootKey(env.context)
        DownloadExecutionRoomStore.upsert(env.context, operation, "CORE_COMMITTED")
        manager.taskStore.ensureDownloadTasks(listOf(env.song), status = DownloadStatus.DOWNLOADING,
            durableAttemptIds = mapOf(env.key to 71L))
    }

    @After
    fun tearDown() {
        if (generation != null) pump.invalidate()
        manager.progressCheckpoints.latestProgressStore.remove(id)
        manager.taskStore.removeDownloadTask(env.key)
        env.tearDown()
    }

    @Test
    fun `failed sidecars keep playable audio queued for a single retry`() = runBlocking {
        val sample = writeFormalAudio(env.context, env.song)
        val file = env.audioFile(sample.name)
        val original = file.readBytes()
        var requested = false
        enrich(audio = sample) {
            requested = true
            throw java.io.IOException("cover unavailable")
        }

        assertTrue(requested)
        assertEquals("DEGRADED_COMPLETE", env.fixture.state(id))
        val artifact = requireNotNull(env.artifacts.find(root, env.key))
        assertEquals("DEGRADED_COMPLETE", artifact.state)
        assertEquals(sample.reference, artifact.audioReference)
        assertArrayEquals(original, file.readBytes())
        val playback = AudioDownloadPlaybackCoordinator(
            env.registry, env.operations::isSongDownloadActive, directoryMutationWaitMs = 1L,
            explicitLocalFileReference = { false }
        )
        assertEquals(
            LocalPlaybackReferenceResolution.Playable(sample.reference),
            playback.resolvePermittedLocalPlayback(env.context, env.song, artifact.audioReference)
        )
        val card = requireNotNull(manager.taskStore.findTask(env.key))
        assertEquals(DownloadStatus.QUEUED, card.status)
        assertEquals(DownloadStage.WAITING_RETRY, card.progress?.stage)
        assertEquals(id, card.progress?.operationId)
        assertEquals(DownloadPumpCompletion.CONTINUING_IMMEDIATE, finishRound())
        assertEquals(DownloadPumpCompletion.COMPLETED, finishRound())
    }

    @Test
    fun `interrupted enrichment retains its lease until the retry takes over`() = runBlocking {
        val failure = runCatching { enrich { throw CancellationException("interrupted") } }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("DEGRADED_COMPLETE", env.fixture.state(id))
        assertEquals(operation.artifactLeaseId, env.artifacts.find(root, env.key)?.leaseId)
        assertEquals(DownloadPumpCompletion.CONTINUING_IMMEDIATE, finishRound())
    }

    @Test
    fun `stopping during sidecar download releases the lease without scheduling another round`() = runBlocking {
        val failure = runCatching {
            enrich {
                runBlocking { env.fixture.rewrite(id) { it.copy(state = "STOPPED", stopRequestedByUser = true) } }
                throw CancellationException("stopped")
            }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals("STOPPED", env.fixture.state(id))
        assertNull(requireNotNull(env.artifacts.find(root, env.key)).leaseId)
        assertEquals(DownloadPumpCompletion.COMPLETED, finishRound())
    }

    @Test
    fun `stale publication leaves final metadata bound to the retry and preserves the original audio owner`() = runBlocking {
        val previous = DownloadedAudioMetadata(stableKey = env.key, operationId = "original",
            artifactState = "CORE_COMMITTED", downloadFinalized = false)
        val sidecars = DownloadedSidecarReferences()
        enrich(previous) { sidecars }

        verify(publication).publishFinalizedDownload(
            env.context, env.song, audio, sidecars, operation.attemptId, id, operation.artifactLeaseId,
            allowMissingTask = false
        )
        verifyNoMoreInteractions(publication)
        val disk = JSONObject(env.audioFile(audio.name + METADATA_SUFFIX).readText())
        assertEquals(id, disk.getString("operationId"))
        assertEquals("original", disk.getString("audioPublicationOwnerId"))
        assertTrue(disk.getBoolean("downloadFinalized"))
        assertEquals("ASSETS_ENRICHING", env.fixture.state(id))
        assertEquals("ASSETS_ENRICHING", env.artifacts.find(root, env.key)?.state)
        assertEquals(DownloadPumpCompletion.COMPLETED, finishRound())
    }

    private fun finishRound() = pump.completeImmediate(
        requireNotNull(generation), DownloadExecutionPumpResult.Completed, keepImmediateForSuccessor = true
    )

    private suspend fun enrich(
        previous: DownloadedAudioMetadata? = null,
        audio: StoredEntry = this.audio,
        sidecars: () -> DownloadedSidecarReferences
    ) {
        env.artifacts.upsert(ManagedDownloadArtifactEntity(
            root, env.key, "core", "CORE_COMMITTED", leaseId = operation.artifactLeaseId,
            audioReference = audio.reference, audioName = audio.name
        ))
        val enrichment = DownloadEnrichment(
            admission = mock(DownloadAdmission::class.java),
            audioSidecars = mock(AudioDownloadSidecars::class.java) { sidecars() },
            commitArtifacts = manager.commitArtifacts,
            corePublicationCoordinator = manager.corePublicationCoordinator,
            corePublicationRecovery = manager.corePublicationRecovery,
            downloadCancellation = manager.downloadCancellation,
            downloadedAudioMetadataStore = manager.downloadedAudioMetadataStore,
            executionState = manager.executionState,
            finalizedPublication = publication,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            invalidCoreRecovery = mock(DownloadInvalidCoreRecovery::class.java)
        )
        enrichment.enrichCoreCommittedDownload(
            env.context, env.song, audio, previous, id, operation.artifactLeaseId, operation.attemptId,
            traceToken = null, allowMissingTask = false, directoryMutationLeaseOwned = false, admissionTicket = null
        )
    }
}
