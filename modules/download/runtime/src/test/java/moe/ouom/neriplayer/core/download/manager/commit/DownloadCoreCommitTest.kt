package moe.ouom.neriplayer.core.download.manager.commit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import org.json.JSONObject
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
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadCoreCommitTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val env = DownloadPublicationTestSupport(directory)
    private val id = env.operation.operationId
    private val catalog = env.manager.downloadedSongCatalog
    private val previousSongs = catalog.songs.value
    private val restoreIndex = catalog.captureIndexStateForTest()
    private val restoreWork = env.manager.catalogPersistence.captureScheduledWorkForTest()
    private val persistenceRevision = catalog.persistenceRevision()
    private val metadataRevision = catalog.metadataRevision()
    private val presenceVersion = catalog.presenceVersion.value
    private lateinit var audio: StoredEntry
    private lateinit var root: String
    private var status: DownloadStatus? = null
    private var stage: DownloadStage? = null
    private var playbackAtStatus: StoredEntry? = null

    @Before
    fun setUp() = runBlocking {
        env.setUp()
        root = ManagedDownloadStorage.currentSnapshotRootKey(env.context)
        audio = env.audioFile("core.mp3").apply { writeText("audio") }.toStoredEntry()
        DownloadExecutionRoomStore.upsert(env.context, env.operation, "RUNNING")
    }

    @After
    fun tearDown() {
        try {
            env.tearDown()
        } finally {
            DownloadOperationTrace.clearForTests()
            restoreWork()
            catalog.publishSongs(previousSongs)
            restoreIndex()
            catalog.restoreCountersForTest(persistenceRevision, metadataRevision, presenceVersion)
        }
    }

    @Test
    fun `an expired artifact lease leaves the core recoverable without starting enrichment`() = runBlocking {
        val current = ManagedDownloadArtifactEntity(root, env.key, "current", "DOWNLOADING", leaseId = "new")
        env.artifacts.upsert(current)

        commit(lease = "expired")

        assertEquals("CORE_COMMITTED", env.fixture.state(id))
        assertEquals(current, env.artifacts.find(root, env.key))
        assertNull(env.playbackAudio)
        assertNull(stage)
    }

    @Test
    fun `migration commits unleased private audio without borrowing the target lease`() = runBlocking {
        val settings = ManagedDownloadStorage.settingsForTest()
        settings.updateDirectoryUri("content://com.android.externalstorage.documents/tree/primary%3AMusic")
        val target = ManagedDownloadStorage.currentSnapshotRootKey(env.context)
        val other = ManagedDownloadArtifactEntity(target, env.key, "target", "DOWNLOADING", leaseId = "other")
        // 源记录没有租约，避免跨目录按租约回查掩盖目录选错的问题
        val sourceBefore = ManagedDownloadArtifactEntity(root, env.key, "source", "COMMITTING")
        env.artifacts.upsertAll(listOf(sourceBefore, other))

        commit(migrating = true)

        val source = requireNotNull(env.artifacts.find(root, env.key))
        assertEquals("CORE_COMMITTED", source.state)
        assertEquals(audio.reference, source.audioReference)
        assertNull(source.leaseId)
        assertEquals(other, env.artifacts.find(target, env.key))
    }

    @Test
    fun `the journal stays committing until the metadata write succeeds`() = runBlocking {
        var duringWrite: String? = null
        commit { duringWrite = env.fixture.state(id) }

        assertEquals("COMMITTING", duringWrite)
        assertEquals("CORE_COMMITTED", env.fixture.state(id))
        assertEquals(audio.reference, env.artifacts.find(root, env.key)?.audioReference)
    }

    @Test
    fun `cancellation during the metadata write prevents core publication`() = runBlocking {
        commit { env.fixture.rewrite(id) { it.copy(state = "CANCELLED") } }

        assertEquals("CANCELLED", env.fixture.state(id))
        assertEquals(DownloadStatus.FAILED, status)
        assertNull(env.artifacts.find(root, env.key)?.audioReference)
        assertNull(env.playbackAudio)
        assertNull(stage)
    }

    @Test
    fun `enrichment starts with playable audio and an active card outside the completed catalog`() = runBlocking {
        assertNull(env.playbackAudio)
        commit()

        assertEquals(audio, playbackAtStatus)
        assertEquals(DownloadStatus.DOWNLOADING, status)
        assertEquals(DownloadStage.ASSETS_ENRICHING, stage)
        assertEquals(previousSongs, catalog.songs.value)
        val artifact = requireNotNull(env.artifacts.find(root, env.key))
        assertEquals("CORE_COMMITTED", artifact.state)
        assertTrue(artifact.titlePreview.isNullOrEmpty())
    }

    @Test
    fun `the sidecar and journal both identify recoverable audio before enrichment`() = runBlocking {
        commit(store = env.manager.downloadedAudioMetadataStore)

        val metadata = JSONObject(env.audioFile(audio.name + METADATA_SUFFIX).readText())
        assertEquals("CORE_COMMITTED", metadata.getString("artifactState"))
        assertEquals(id, metadata.getString("operationId"))
        assertEquals(false, metadata.getBoolean("downloadFinalized"))
        assertEquals("CORE_COMMITTED", env.fixture.state(id))
        assertEquals(DownloadStage.ASSETS_ENRICHING, stage)
    }

    @Test
    fun `late cancellation preserves audio when the journal is ahead of the sidecar`() = runBlocking {
        val manager = env.manager
        val lease = env.operation.artifactLeaseId
        assertTrue(manager.downloadedAudioMetadataStore.persist(
            env.context, audio, env.song, downloadFinalized = false, resolveExistingSidecars = false,
            artifactStateOverride = "DOWNLOADING", operationId = id
        ))
        for (state in listOf("COMMITTING", "CORE_COMMITTED")) {
            env.fixture.rewrite(id) { it.copy(state = state) }
            env.artifacts.upsert(ManagedDownloadArtifactEntity(
                root, env.key, "current", state, leaseId = lease, audioReference = audio.reference
            ))
            manager.downloadCancellation.markCancelled(env.key)
            try {
                assertTrue(manager.commitArtifacts.handleCancelledCompletedDownload(
                    env.context, env.song, env.key, audio, null, operationId = id, expectedArtifactLeaseId = lease
                ))

                assertEquals("audio", env.audioFile(audio.name).readText())
                assertEquals("DEGRADED_COMPLETE", env.artifacts.find(root, env.key)?.state)
            } finally {
                manager.clearSongCancelled(env.key)
            }
        }
    }

    @Test
    fun `enrichment waits for the song lock after admission and continues when it is released`() = runBlocking {
        val manager = env.manager
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(coroutineContext + StandardTestDispatcher(scheduler))
        val queue = AssetEnrichmentCoordinator(scope, parallelism = 1)
        val enriched = mutableListOf<String>()
        val enrichment = mock(DownloadEnrichment::class.java) { call ->
            enriched.add(call.getArgument<String>(4))
            Unit
        }
        val pump = PostCoreDownloadRecoveryWorker.scheduleCoordinator
        requireNotNull(pump.reserveImmediate())
        try {
            val core = coreCommit(
                manager.admission, queue, manager.downloadedAudioMetadataStore,
                mock(DownloadTaskPresentationUpdates::class.java), enrichment
            )
            manager.executionState.songExecutionMutex(env.key).withLock {
                withTimeout(10_000L) {
                    core.completeCoreDownloadAndEnqueueEnrichment(
                        env.context, env.song, audio, null, null, null, id,
                        allowMissingTask = true, directoryMutationLeaseOwned = false,
                        directoryUri = null, admissionTicket = manager.downloadAdmissionGate.ticket()
                    )
                }

                assertEquals("ASSETS_ENRICHING", env.fixture.state(id))
                assertEquals(audio, env.playbackAudio)
                scheduler.runCurrent()
                // 准入槽仍被占用，说明任务已启动并停在增强入口之前
                val idle = async(start = CoroutineStart.UNDISPATCHED) { manager.downloadAdmissionGate.awaitIdle() }
                try {
                    assertFalse(idle.isCompleted)
                    assertTrue(enriched.isEmpty())
                } finally {
                    idle.cancel()
                }
            }
            scheduler.runCurrent()
            assertEquals(listOf(id), enriched)
            assertTrue(queue.awaitCompletion(listOf(id), timeoutMs = 10_000L))
        } finally {
            queue.cancelAll()
            scheduler.runCurrent()
            try {
                assertTrue(queue.cancelAllAndJoin(timeoutMs = 10_000L))
            } finally {
                pump.invalidate()
            }
        }
    }

    @Test
    fun `expedited finalization takes the reserved slot when ordinary enrichment is full`() = runBlocking {
        val manager = env.manager
        val queue = AssetEnrichmentCoordinator(this, parallelism = 1, maxActiveJobs = 1, startJob = {})
        val pump = PostCoreDownloadRecoveryWorker.scheduleCoordinator
        requireNotNull(pump.reserveImmediate())
        try {
            queue.enqueue("ordinary") { awaitCancellation() }
            assertEquals(0, queue.availableCapacity())
            val updates = mock(DownloadTaskPresentationUpdates::class.java)
            val core = coreCommit(manager.admission, queue, manager.downloadedAudioMetadataStore, updates)
            val finalization = DownloadFinalization(
                manager.admission, manager.catalogArtifacts, manager.catalogPublication, manager.commitArtifacts,
                env.registry, core, manager.downloadCancellation, manager.downloadRuntime,
                manager.downloadedAudioMetadataStore, manager.managedDownloadArtifactCoordinator,
                manager.scheduling, manager.taskStore, updates
            )

            withTimeout(10_000L) {
                finalization.finalizeCompletedDownload(
                    env.context, env.song, operationId = id, storedAudioHint = audio,
                    allowMissingTask = true, expeditedAssetEnrichment = true
                )
            }

            assertEquals("ASSETS_ENRICHING", env.fixture.state(id))
            assertTrue(queue.isActive(id))
            assertNull(queue.tryEnqueue("second", allowSingleOverflow = true) {})
        } finally {
            try {
                assertTrue(queue.cancelAllAndJoin(timeoutMs = 10_000L))
            } finally {
                pump.invalidate()
            }
        }
    }

    private suspend fun commit(
        store: DownloadedAudioMetadataStore? = null,
        lease: String? = null,
        migrating: Boolean = false,
        duringWrite: suspend () -> Unit = {}
    ) {
        val manager = env.manager
        val admission = mock(DownloadAdmission::class.java)
        // 在卡片收到阶段后关闭准入，避免后台补全和恢复任务接管文件
        `when`(admission.isDownloadAdmissionTicketCurrent(env.context, 1L, env.key, id))
            .thenAnswer { stage == null }
        val updates = mock(DownloadTaskPresentationUpdates::class.java) { call ->
            when (val value = call.getArgument<Any>(1)) {
                is DownloadStatus -> {
                    playbackAtStatus = env.playbackAudio
                    status = value
                }
                is DownloadStage -> stage = value
            }
            null
        }
        val metadata = store ?: mock(DownloadedAudioMetadataStore::class.java) {
            runBlocking { duringWrite() }
            true
        }
        coreCommit(admission, manager.assetEnrichmentCoordinator, metadata, updates)
            .completeCoreDownloadAndEnqueueEnrichment(
                context = env.context, song = env.song, storedAudio = audio, existingMetadata = null,
                artifactLeaseId = lease, expectedAttemptId = null, operationId = id, allowMissingTask = true,
                directoryMutationLeaseOwned = migrating, directoryUri = null, admissionTicket = 1L
            )
    }

    private fun coreCommit(
        admission: DownloadAdmission,
        queue: AssetEnrichmentCoordinator,
        metadata: DownloadedAudioMetadataStore,
        updates: DownloadTaskPresentationUpdates,
        enrichment: DownloadEnrichment = env.manager.enrichment
    ): DownloadCoreCommit {
        val manager = env.manager
        return DownloadCoreCommit(
            admission = admission,
            assetEnrichmentCoordinator = queue,
            audioCancellation = mock(AudioDownloadCancellation::class.java),
            audioOperations = env.operations,
            audioReferences = env.references,
            catalogArtifacts = manager.catalogArtifacts,
            catalogPublication = manager.catalogPublication,
            corePublicationCoordinator = manager.corePublicationCoordinator,
            corePublicationRecovery = mock(DownloadCorePublicationRecovery::class.java),
            downloadedAudioMetadataStore = metadata,
            enrichment = enrichment,
            executionState = manager.executionState,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            existingAudio = mock(DownloadExistingAudio::class.java),
            taskPresentationUpdates = updates
        )
    }
}
