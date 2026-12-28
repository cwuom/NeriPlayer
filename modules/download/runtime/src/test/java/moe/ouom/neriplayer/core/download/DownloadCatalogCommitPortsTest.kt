package moe.ouom.neriplayer.core.download

import android.content.Context
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearCoordinatorPort
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearRecoveryPort
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerCatalogDeletionPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.GlobalDownloadManagerCatalogScanPort
import moe.ouom.neriplayer.core.download.manager.catalog.playback.GlobalDownloadManagerCatalogPlaybackPort
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadConfirmedTransfer
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadOperationPreparation
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadOperationSettlement
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferPreparation
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadRecoveryFiles
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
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
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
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
    private val optimisticCatalogEntry by lazy { DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog) }
    private val taskPresentationUpdates by lazy {
        DownloadTaskPresentationUpdates(
            manager.batchPresentation, manager.batchPresentations, manager.progressController, manager.taskStore
        )
    }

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
        assertNull(GlobalDownloadManager.requestDownloadTaskCancellation(emptyList()))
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
    fun `optimistic catalog entry projects the stored audio reference`() {
        val entry = StoredEntry("song.mp3", "/music/song.mp3", "", "/music/song.mp3", 120L, 15L)
        val downloaded = optimisticCatalogEntry.buildOptimisticDownloadedSongImpl(song, entry, null)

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
    fun `fast playback rejects a cached song when its audio has been truncated`() = runBlocking {
        val audio = StoredEntry("song.mp3", "/music/song.mp3", "", "/music/song.mp3", 120L, 15L)
        val cached = optimisticCatalogEntry.buildOptimisticDownloadedSongImpl(song, audio)
        val index = buildDownloadedSongCatalogIndex(listOf(cached))
        val inspected = mutableListOf<String>()
        val persistence = manager.catalogPersistence
        val previousJob = persistence.reconcileJob
        val restore = persistence.captureScheduledWorkForTest()
        try {
            val result = manager.findFastCachedDownloadedSong(harness.context, song, index) { reference ->
                inspected += reference
                ManagedDownloadReferenceLookup.Observation(ManagedDownloadReferenceLookup.Result.Present, 60L)
            }

            assertEquals(listOf(audio.reference), inspected)
            assertNull(result)
        } finally {
            persistence.reconcileJob?.takeUnless { it === previousJob }?.cancelAndJoin()
            restore()
        }
    }

    @Test
    fun `both current and superseded transfers hand their own audio to finalization`() = runTest {
        val context = harness.context
        val tasks = DownloadTaskStore(backgroundScope, manager.DOWNLOAD_TASK_PROGRESS_EMIT_INTERVAL_NS)
        val attemptId = checkNotNull(tasks.prepareDownloadTask(song))
        val generations = DownloadRequestGenerationTracker()
        val generation = generations.begin(listOf(song)).generation
        val ticket = checkNotNull(manager.downloadAdmissionGate.openTicketOrNull())
        val prepared = PreparedConfirmedDownload(
            artifactClaim = null, requiresFinalizationRecovery = false, acquiredLeaseId = "transfer-lease",
            attemptId = attemptId, userInitiated = true, isBatchOperation = false, requiresFreshTransfer = true
        )
        val preparation = mock(DownloadOperationPreparation::class.java)
        `when`(preparation.prepareConfirmedDownload(context, song, generation, attemptId, null, null, ticket))
            .thenReturn(prepared)
        val execution = mock(AudioDownloadSongExecution::class.java)
        val audio = StoredEntry("fresh.flac", "/music/fresh.flac", "", "/music/fresh.flac", 842L, 11L)
        val superseded = StoredEntry("other.flac", "/music/other.flac", "", "/music/other.flac", 843L, 12L)
        `when`(execution.downloadSongOnIo(context, song, attemptId = attemptId, forceFreshTransfer = true))
            .thenReturn(audio)
            .thenAnswer {
                generations.begin(listOf(song))
                superseded
            }
        val finalization = mock(DownloadFinalization::class.java)
        val transfer = DownloadConfirmedTransfer(
            admission = manager.admission,
            batchPresentation = manager.batchPresentation,
            catalogArtifacts = manager.catalogArtifacts,
            downloadAdmissionGate = manager.downloadAdmissionGate,
            downloadCancellation = manager.downloadCancellation,
            downloadRuntime = manager.downloadRuntime,
            finalization = finalization,
            progressCheckpoints = manager.progressCheckpoints,
            progressController = manager.progressController,
            requestGenerationTracker = generations,
            taskStore = tasks,
            audioProgress = AudioDownloadManager.progressStore,
            audioSongExecution = execution,
            downloadOperationPreparation = preparation,
            downloadOperationSettlement = mock(DownloadOperationSettlement::class.java),
            // 传输前检查要求重新下载，且准入检查通过
            downloadTransferPreparation = mock(DownloadTransferPreparation::class.java) { true }
        )

        for (expected in listOf(audio, superseded)) {
            tasks.beginDownloadTransfer()
            transfer.startDownloadConfirmed(
                context, song, cleanupBeforeStart = false, requestGeneration = generation,
                deferForNetworkPolicy = false, preparedAttemptId = attemptId, admissionTicket = ticket
            )
            verify(finalization).finalizeCompletedDownload(
                context, song, expectedAttemptId = attemptId, expectedArtifactLeaseId = prepared.acquiredLeaseId,
                storedAudioHint = expected, admissionTicket = ticket
            )
        }
    }

    @Test
    fun `temporarily missing audio keeps the same attempt queued and wakes recovery`() = runBlocking {
        val context = harness.context
        val admission = mock(DownloadAdmission::class.java)
        val scheduling = mock(DownloadScheduling::class.java)
        val previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
        val attemptId = checkNotNull(manager.taskStore.prepareDownloadTask(song))
        try {
            val request = request(song, attemptId = attemptId)
            DownloadExecutionRoomStore.upsert(context, request, "RUNNING")
            manager.managedDownloadArtifactCoordinator.claim(context, song, leaseOwnerId = request.artifactLeaseId)
            val finalization = DownloadFinalization(
                admission = admission,
                catalogArtifacts = manager.catalogArtifacts,
                catalogPublication = mock(DownloadCatalogPublication::class.java),
                commitArtifacts = manager.commitArtifacts,
                completedAudioReferences = AudioDownloadReferenceRegistry(retentionMs = 1_000L, maxEntries = 1),
                coreCommit = manager.coreCommit,
                downloadCancellation = manager.downloadCancellation,
                downloadRuntime = manager.downloadRuntime,
                downloadedAudioMetadataStore = manager.downloadedAudioMetadataStore,
                managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
                scheduling = scheduling,
                taskStore = manager.taskStore,
                taskPresentationUpdates = taskPresentationUpdates
            )

            finalization.finalizeCompletedDownload(
                context, song, expectedAttemptId = attemptId, expectedArtifactLeaseId = request.artifactLeaseId,
                operationId = request.operationId, admissionAlreadyHeld = true
            )

            val task = checkNotNull(manager.taskStore.findTask(song.stableKey()))
            assertEquals(attemptId, task.attemptId)
            assertEquals(DownloadStatus.QUEUED, task.status)
            val row = harness.fixture.row(request.operationId)
            assertEquals("RETRYABLE", row.state)
            assertEquals("AUDIO_REFERENCE_MISSING", row.lastErrorCode)
            assertEquals(1, row.retryCount)
            val artifact = harness.fixture.database.managedDownloadArtifactDao()
                .findAllByStableKey(song.stableKey()).single()
            assertEquals("FAILED_RETRYABLE", artifact.state)
            assertNull(artifact.leaseId)
            val queued = ManagedDownloadRecoveryFiles.listPendingQueuedDownloads(context).single()
            assertEquals(request.operationId, queued.operationId)
            assertEquals(song.stableKey(), queued.stableKey)
            verify(scheduling).wakeDownloadExecutionPump(context, "completed_audio_reference_missing")
            verify(admission).scheduleStartupArtifactRecovery(context)
        } finally {
            manager.removeDownloadTask(song.stableKey(), attemptId)
            (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
            ManagedDownloadStorage.invalidateSnapshotForTest()
        }
    }

    @Test
    fun `task presentation publishes delete wait progress for the operation`() {
        val operationId = "delete-wait-port-test"
        val progress = manager.progressCheckpoints.latestProgressStore
        try {
            taskPresentationUpdates.publishDownloadStage(
                song, DownloadStage.WAITING_DELETE_CLEANUP, operationId, 9L, 0L, 0L
            )
            assertEquals(DownloadStage.WAITING_DELETE_CLEANUP, progress.latest(operationId)?.stage)
            assertEquals(9L, progress.latest(operationId)?.attemptId)
        } finally {
            progress.remove(operationId)
        }
    }

    @Test
    fun `terminal callback settles only its bound member after the task and journal are gone`() = runBlocking {
        val fixture = harness.fixture
        val other = testSong(8_417L)
        val songs = listOf(song, other)
        val identity = fixture.createBatch(songs)
        val request = fixture.enqueueBatchMembers(identity, songs, attemptId = 51L).first()
        val untouched = fixture.member(identity, other)
        fixture.operationDao.delete(request.operationId)
        assertNull(manager.taskStore.findTask(song.stableKey()))
        val scopeJob = checkNotNull(manager.scope.coroutineContext[Job])
        val previous = scopeJob.children.toSet()

        taskPresentationUpdates.updateTaskStatusImpl(
            song.stableKey(), DownloadStatus.COMPLETED, operationId = request.operationId
        )
        withTimeout(10_000L) { scopeJob.children.filterNot { it in previous }.toList().joinAll() }

        assertEquals(DownloadBatchMemberTerminal.COMPLETED, fixture.member(identity, song).terminalBits)
        assertEquals(untouched, fixture.member(identity, other))
    }

    @Test
    fun `facade and shared presentation update the same task attempt`() {
        val songKey = song.stableKey()
        val attemptId = checkNotNull(manager.taskStore.prepareDownloadTask(song))
        val waiting = DownloadStatus.WAITING_NETWORK
        val updates = listOf<() -> Unit>(
            { manager.updateTaskStatus(songKey, waiting, attemptId, settleBatchPresentation = false) },
            { taskPresentationUpdates.updateTaskStatusImpl(songKey, waiting, attemptId, settleBatchPresentation = false) }
        )
        try {
            for (update in updates) {
                manager.updateTaskStatus(songKey, DownloadStatus.QUEUED, attemptId, settleBatchPresentation = false)
                update()
                assertEquals(waiting, manager.taskStore.findTask(songKey)?.status)
            }
        } finally {
            manager.removeDownloadTask(songKey, attemptId)
        }
    }

    @Test
    fun `invalid core recovery leaves a missing operation alone`() = runBlocking {
        assertFalse(GlobalDownloadManager.requeueInvalidCoreAudio(
            harness.context, song, "missing-enrichment-operation", null, null,
            "CORE_AUDIO_IDENTITY_MISMATCH", directoryLeaseOwned = true
        ))
    }

    @Test
    fun `artifact cleanup leaves the task when there is no audio to clean`() = runBlocking {
        val songKey = song.stableKey()
        val attemptId = checkNotNull(manager.taskStore.prepareDownloadTask(song))
        try {
            GlobalDownloadManager.cleanupUnfinalizedDownloadForRetry(
                harness.context, song, forceStorageRefresh = false
            )
            assertEquals(attemptId, manager.taskStore.findTask(songKey)?.attemptId)
        } finally {
            manager.removeDownloadTask(songKey, attemptId)
        }
    }
}
