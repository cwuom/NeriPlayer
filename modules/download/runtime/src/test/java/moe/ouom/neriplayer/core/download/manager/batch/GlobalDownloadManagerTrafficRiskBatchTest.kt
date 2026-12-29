package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.TestBackgroundWork
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.admission.BATCH_OPERATION_STAGE_PAGE_SIZE
import moe.ouom.neriplayer.core.download.manager.admission.resolveOperationRequestsForBatchBinding
import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchArtifactPreparation
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadPendingRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntimeTestSupport
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadUserRequests
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerSchedulingPort
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.saveWorkingResumeMetadata
import moe.ouom.neriplayer.core.player.download.network.currentDownloadParallelism
import moe.ouom.neriplayer.core.player.download.network.resolveDownloadDispatchWindow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull
import okhttp3.OkHttpClient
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
import org.mockito.Mockito.any
import org.mockito.Mockito.anyBoolean
import org.mockito.Mockito.anyList
import org.mockito.Mockito.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.eq
import org.mockito.Mockito.spy
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GlobalDownloadManagerTrafficRiskBatchTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val fixture = DownloadExecutionRoomFixture()
    private val manager = GlobalDownloadManager
    private val runtimeWiring by lazy {
        val audio = buildAudioDownloadCollaborators()
        val catalogEntry = DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog)
        GlobalDownloadManagerRuntimeWiring(audio, DownloadRuntimeDependencies(audio, catalogEntry))
    }
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private lateinit var backgroundWork: TestBackgroundWork
    private lateinit var restoreScheduledWork: () -> Unit
    private var previousTaskAttempts = emptyMap<String, Long>()
    private lateinit var context: Context
    private val connectivity = mock(ConnectivityManager::class.java)
    private val network = mock(Network::class.java)
    private val capabilities = mock(NetworkCapabilities::class.java)
    private val sources = mock(DownloadSourceServices::class.java)

    private val batchKeys = mutableSetOf<String>()
    private val previousRecoverySnapshot = manager.startupRecoveryState.finalizationRecoverySnapshotCache

    private suspend fun startConfirmed(songs: List<SongItem>) {
        batchKeys.addAll(songs.map(SongItem::stableKey))
        val startup = requireNotNull(runtimeWiring.downloadBatchStartup.startBatchDownload(
            context, songs, skipTrafficRiskPrompt = true, cleanupBeforeStart = false, deferForNetworkPolicy = true
        ))
        withTimeout(10_000L) {
            startup.join()
            manager.batchPresentations.activeJobsSnapshot().joinAll()
        }
        assertFalse(startup.isCancelled)
    }

    private fun partialDownload(song: SongItem, operationId: String): File {
        batchKeys.add(song.stableKey())
        val file = ManagedDownloadStorage.createWorkingFile(context, song.stableKey(), "audio.m4a", operationId)
        file.writeText("partial")
        check(saveWorkingResumeMetadata(file, song, operationId))
        return file
    }

    @Test
    fun `planning cancelled downloads lists working files without deleting them`() = runBlocking {
        val song = testSong(99_201L)
        val cancelled = request(song)
        DownloadExecutionRoomStore.upsert(context, cancelled, "CANCELLED")
        val file = partialDownload(song, cancelled.operationId)
        val recovery = runtimeWiring.downloadPendingRecovery

        val plan = recovery.resolvePendingDownloadRecoveryPlan(context)

        assertEquals(listOf(file), plan.workingFilesToDelete)
        assertEquals("partial", file.readText())
        recovery.recoverPendingResumableDownloads(context, "cancelled")
        assertFalse(file.exists())
    }

    @Test
    fun `a recovery queued before clear cannot move an operation into the current library`() = runBlocking {
        val song = testSong(99_202L)
        batchKeys.add(song.stableKey())
        val request = request(song)
        DownloadExecutionRoomStore.upsert(context, request, "QUEUED")
        val library = fixture.row(request.operationId).libraryId
        fixture.rewrite(request.operationId) { it.copy(libraryId = "previous") }
        val gate = manager.downloadAdmissionGate
        val ticket = gate.ticket()
        gate.runClear(gate.beginClear()) {}
        val recovery = runtimeWiring.downloadPendingRecovery
        val excluded = setOf(song.stableKey())

        assertFalse(recovery.recoverPendingResumableDownloadsLocked(context, "old", excluded, ticket))
        assertEquals("previous", fixture.row(request.operationId).libraryId)
        recovery.recoverPendingResumableDownloads(context, "current", excluded, gate.ticket())
        assertEquals(library, fixture.row(request.operationId).libraryId)
    }

    @Test
    fun `partial recovery hands the original admission ticket to batch startup`() = runBlocking {
        val song = testSong(99_203L)
        val file = partialDownload(song, "partial-op")
        val restored = ManagedDownloadStorage.listPendingResumableDownloads(context).single().song
        val startup = mock(DownloadBatchStartup::class.java)
        val ticket = manager.downloadAdmissionGate.ticket()
        val gate = mock(DownloadAdmissionGate::class.java)
        `when`(gate.ticket()).thenReturn(ticket + 1)
        `when`(gate.openTicketOrNull()).thenReturn(ticket + 1)
        val recovery = DownloadPendingRecovery(
            manager.admission, manager.batchPresentation, manager.batchRequests, gate, coordinator,
            mock(DownloadScheduling::class.java), manager.startupRecoveryState, manager.taskStore,
            runtimeWiring.downloadBatchHostScheduling, startup, runtimeWiring.downloadBatchFinalizationLookup
        )

        recovery.recoverPendingResumableDownloads(context, "partial", admissionTicket = ticket)

        verify(startup).startBatchDownload(
            context, listOf(restored), skipTrafficRiskPrompt = true, cleanupBeforeStart = false,
            deferForNetworkPolicy = true, userInitiated = false, requestedAdmissionTicket = ticket,
            awaitAdmissionWhenUnavailable = false
        )
        assertTrue(file.exists())
    }

    @Test
    fun `the first durable window wakes the pump once before the tail is promoted`() = runBlocking {
        val first = currentDownloadParallelism(context).coerceIn(1, BATCH_OPERATION_STAGE_PAGE_SIZE)
        val songs = List(first + 1) { testSong(99_000L + it) }
        batchKeys.addAll(songs.map(SongItem::stableKey))
        val scheduling = mock(DownloadScheduling::class.java)
        val wakes = mutableListOf<Map<String, String>>()
        `when`(scheduling.wakeDownloadExecutionPump(any() ?: context, anyString(), anyBoolean())).thenAnswer {
            wakes.add(runBlocking { fixture.operationDao.findAll().associate { it.stableKey to it.state } })
            true
        }
        val startup = runtimeWiring.batchStartupForTest(this, scheduling)

        requireNotNull(startup.startBatchDownload(context, songs, skipTrafficRiskPrompt = true)).join()

        val states = wakes.single()
        songs.take(first).forEach { assertEquals("QUEUED", states[it.stableKey()]) }
        assertEquals("WAITING_STORAGE_MUTATION", states[songs.last().stableKey()])
        assertEquals(songs.size, fixture.operationDao.findAll().count { it.state == "QUEUED" })
    }

    @Test
    fun `resuming partial files leaves the first window for recovery`() = runBlocking<Unit> {
        val song = testSong(99_101L)
        batchKeys.add(song.stableKey())
        val scheduling = mock(DownloadScheduling::class.java)
        val startup = runtimeWiring.batchStartupForTest(this, scheduling)

        requireNotNull(startup.startBatchDownload(
            context, listOf(song), skipTrafficRiskPrompt = true, cleanupBeforeStart = false
        )).join()

        assertEquals("QUEUED", fixture.operationDao.findAll().single().state)
        verify(scheduling, never()).wakeDownloadExecutionPump(any() ?: context, anyString(), anyBoolean())
    }

    @Test
    fun `a batch waiting for wifi does not wake the pump for its first page`() = runBlocking<Unit> {
        useNetwork(TrafficNetworkType.MOBILE)
        val song = testSong(99_102L)
        batchKeys.add(song.stableKey())
        val scheduling = mock(DownloadScheduling::class.java)
        val startup = runtimeWiring.batchStartupForTest(this, scheduling)

        requireNotNull(startup.startBatchDownload(
            context, listOf(song), skipTrafficRiskPrompt = true, deferForNetworkPolicy = true
        )).join()

        assertEquals("QUEUED", fixture.operationDao.findAll().single().state)
        verify(scheduling, never()).wakeDownloadExecutionPump(any() ?: context, anyString(), anyBoolean())
    }

    @Test
    fun `a confirmed batch still blocked by deletion is deferred without a runnable operation`() = runTest {
        useNetwork(TrafficNetworkType.MOBILE)
        val song = testSong(99_111L)
        val keys = setOf(song.stableKey())
        batchKeys.addAll(keys)
        val waiting = mock(DownloadDeleteWaitingTasks::class.java, Answer { false })
        val startup = runtimeWiring.batchStartupForTest(this, waiting = waiting)
        val ticket = manager.downloadAdmissionGate.ticket()
        manager.catalogDeletion.beginDownloadedSongDeletion(keys)
        try {
            requireNotNull(startup.startBatchDownload(context, listOf(song), skipTrafficRiskPrompt = true)).join()

            verify(waiting).deferDownloadForDeleteCleanup(
                context, listOf(song), true, ticket, manager.batchPresentations.lastPresentationIdForTest(), false
            )
            assertTrue(fixture.operationDao.findAll().isEmpty())
            verifyNoInteractions(sources)
        } finally {
            manager.catalogDeletion.endDownloadedSongDeletion(keys)
        }
        requireNotNull(startup.startBatchDownload(context, listOf(song), skipTrafficRiskPrompt = true)).join()
        assertEquals("QUEUED", fixture.operationDao.findAll().single().state)
    }

    @Test
    fun `a confirmed single download also defers to an active deletion`() = runTest {
        val song = testSong(99_112L)
        val keys = setOf(song.stableKey())
        batchKeys.addAll(keys)
        val waiting = mock(DownloadDeleteWaitingTasks::class.java, Answer { false })
        val requests = DownloadUserRequests(
            manager.admission, manager.cancellationRecovery, manager.catalogDeletion, waiting,
            manager.downloadCancellation, mock(DownloadScheduling::class.java), this, manager.taskStore,
            runtimeWiring.downloadTransferAdmission, runtimeWiring.downloadPostCoreOperationRecovery,
            runtimeWiring.downloadBatchHostScheduling, mock(DownloadTaskPresentationUpdates::class.java),
            runtimeWiring.downloadBatchStartup
        )
        val ticket = manager.downloadAdmissionGate.ticket()
        manager.catalogDeletion.beginDownloadedSongDeletion(keys)
        try {
            requests.scheduleUserDownload(context, song, skipTrafficRiskPrompt = true)
            testScheduler.advanceUntilIdle()
            verify(waiting).deferDownloadForDeleteCleanup(context, listOf(song), true, ticket)
            assertTrue(fixture.operationDao.findAll().isEmpty())
            verifyNoInteractions(sources)
        } finally {
            manager.catalogDeletion.endDownloadedSongDeletion(keys)
        }
    }

    @Test
    fun `a late cache hit skips new work but promotes an existing storage wait`() = runBlocking {
        val cached = testSong(99_121L)
        val waiting = testSong(99_122L)
        val songs = listOf(cached, waiting, testSong(99_123L))
        batchKeys.addAll(songs.map(SongItem::stableKey))
        val original = request(waiting, userInitiated = false)
        DownloadExecutionRoomStore.upsert(context, original, "WAITING_STORAGE_MUTATION")
        val index = mock(ManagedDownloadArtifactCoordinator::class.java)
        val lateHits = setOf(cached.stableKey(), waiting.stableKey())
        `when`(index.findReadableCompletedStableKeys(
            eq(context) ?: context, anyList(), any() ?: { _: String -> null }
        )).thenReturn(emptySet(), lateHits)
        val presentation = DownloadBatchPresentation(
            this, manager.batchPresentations, manager.taskStore, manager.downloadCancellation,
            manager.downloadedSongCatalog, index, mock(DownloadBatchMemberPersistence::class.java),
            { context }, { 0L }, mock(DownloadBatchPresentationPort::class.java)
        )
        val startup = runtimeWiring.batchStartupForTest(this, presentation = presentation)

        requireNotNull(startup.startBatchDownload(context, songs, skipTrafficRiskPrompt = true)).join()

        val rows = fixture.operationDao.findAll().associateBy { it.stableKey }
        assertFalse(cached.stableKey() in rows)
        val batch = fixture.batchDao.findOpenBatches().single()
        assertEquals(DownloadBatchMemberTerminal.COMPLETED,
            fixture.batchDao.findMember(batch.batchId, cached.stableKey())?.terminalBits)
        assertEquals(original.operationId, rows.getValue(waiting.stableKey()).operationId)
        assertEquals("QUEUED", fixture.state(original.operationId))
        assertTrue(requireNotNull(fixture.read(original.operationId)).userInitiated)
    }

    @Test
    fun `clearing after admission prevents task creation even when the queue survives`() = runBlocking {
        val song = testSong(97_001L)
        val session = sessionFor(listOf(song))
        val gate = manager.downloadAdmissionGate
        gate.runClear(gate.beginClear()) {}

        assertFalse(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        assertNull(manager.taskStore.findTask(song.stableKey()))
        assertEquals("QUEUED", fixture.state(session.operationIdsBySongKey.getValue(song.stableKey())))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `losing request ownership during preparation releases the claimed file`() = runBlocking {
        val song = testSong(97_002L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song))
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        val lease = session.operationRequestsBySongKey.getValue(key).artifactLeaseId
        session.artifactClaims[key] = coordinator.claim(context, song, leaseOwnerId = lease)
        assertEquals(lease, artifacts.findAllByStableKey(key).single().leaseId)
        manager.invalidateDownloadRequestGenerations(listOf(key))

        runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)

        assertNull(artifacts.findAllByStableKey(key).single().leaseId)
        assertFalse(session.artifactClaims.containsKey(key))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a stale host handoff drops both the session claim and the stored lease`() = runBlocking {
        val song = testSong(97_003L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song))
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        val prepared = runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)
        assertTrue(session.artifactClaims[key] is ManagedDownloadArtifactClaim.Acquired)
        session.enqueue(song, requireNotNull(prepared.attemptId), prepared.operationId)
        val gate = manager.downloadAdmissionGate
        gate.runClear(gate.beginClear()) {}

        val admitted = runtimeWiring.downloadBatchHostScheduling.schedulePendingBatchDownload(
            session, session.pendingSongs.single(), session.preparedAttemptIds
        )

        assertFalse(admitted)
        assertTrue(BatchHostShadow.requests.isEmpty())
        assertFalse(session.artifactClaims.containsKey(key))
        assertNull(artifacts.findAllByStableKey(key).single().leaseId)
    }

    @Test
    fun `automatic recovery leaves committed audio with its original owner`() = runBlocking {
        val song = testSong(97_011L)
        val session = sessionFor(listOf(song), "CORE_COMMITTED")
        val request = session.operationRequestsBySongKey.values.single()
        val audio = session.captureCommittedAudio(song)
        val before = artifacts.findAllByStableKey(song.stableKey()).single()

        assertFalse(runtimeWiring.downloadPostCoreOperationRecovery.reopenMissingPostCoreArtifactForFreshTransfer(
            context, song, request.operationId, request.attemptId
        ))

        assertEquals(before, artifacts.findAllByStableKey(song.stableKey()).single())
        assertEquals("CORE_COMMITTED", fixture.state(request.operationId))
        assertEquals(audio.sizeBytes, File(audio.reference).length())
    }

    @Test
    fun `a transfer lease with an existing audio reference cannot reopen automatically`() = runBlocking {
        val song = testSong(97_012L)
        val session = sessionFor(listOf(song), "CORE_COMMITTED")
        val request = session.operationRequestsBySongKey.values.single()
        val audio = session.captureCommittedAudio(song)
        assertTrue(coordinator.claim(context, song, leaseOwnerId = request.artifactLeaseId,
            allowFreshTransferReclaim = true) is ManagedDownloadArtifactClaim.Acquired)
        assertTrue(File(audio.reference).delete())

        assertFalse(runtimeWiring.downloadPostCoreOperationRecovery.reopenMissingPostCoreArtifactForFreshTransfer(
            context, song, request.operationId, request.attemptId
        ))
        assertEquals("CORE_COMMITTED", fixture.state(request.operationId))
        assertEquals(audio.reference, artifacts.findAllByStableKey(song.stableKey()).single().audioReference)
    }

    @Test
    fun `automatic recovery rebinds a matching formal file before restarting a transfer`() = runBlocking {
        val song = testSong(97_013L)
        val session = sessionFor(listOf(song), "CORE_COMMITTED")
        val request = session.operationRequestsBySongKey.values.single()
        val audio = writeFormalAudio(context, song)

        assertFalse(runtimeWiring.downloadPostCoreOperationRecovery.reopenMissingPostCoreArtifactForFreshTransfer(
            context, song, request.operationId, request.attemptId
        ))

        val rebound = artifacts.findAllByStableKey(song.stableKey()).single()
        assertEquals(audio.reference, rebound.audioReference)
        assertEquals("CORE_COMMITTED", rebound.state)
        assertEquals("CORE_COMMITTED", fixture.state(request.operationId))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a user batch reclaims an unavailable recording without discarding its reference`() = runBlocking {
        val song = testSong(97_014L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song))
        val request = session.operationRequestsBySongKey.getValue(key)
        val audio = writeFormalAudio(context, song)
        assertTrue(coordinator.markCoreCommitted(context, song, audio).isApplied)
        assertTrue(File(audio.reference).delete())
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        val claimed = runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)
        val claim = claimed.artifactClaim as ManagedDownloadArtifactClaim.Acquired
        assertTrue(claim.preservesExistingReference)
        assertEquals(audio.reference, claim.artifact.audioReference)
        assertEquals(request.artifactLeaseId, claimed.acquiredLeaseId)
        assertEquals("DOWNLOADING", artifacts.findAllByStableKey(key).single().state)
    }

    @Test
    fun `a confirmed user retry requires a fresh transfer despite a matching file`() = runBlocking {
        val song = testSong(97_015L)
        val key = song.stableKey()
        batchKeys.add(key)
        val request = request(song, requiresWifiNetwork = false)
        DownloadExecutionRoomStore.upsert(context, request, "RUNNING")
        val audio = writeFormalAudio(context, song)
        assertTrue(coordinator.markCoreCommitted(context, song, audio).isApplied)
        ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context, forceRefresh = true, includeMetadataLessAudioForLegacyUpgrade = true
        )
        val generation = manager.requestGenerationTracker.begin(listOf(song)).generation
        val ticket = manager.downloadAdmissionGate.ticket()
        val prepared = requireNotNull(runtimeWiring.downloadOperationPreparation.prepareConfirmedDownload(
            context, song, generation, null, request.operationId, request.artifactLeaseId, ticket
        ))
        assertEquals(request.artifactLeaseId, prepared.acquiredLeaseId)
        assertFalse(prepared.requiresFinalizationRecovery)
        val fresh = manager.downloadRuntime.withSongExecutionLock(key, releasable = true) {
            runtimeWiring.downloadTransferPreparation.settleBeforeConfirmedTransfer(
                context, song, key, request.operationId, generation, prepared,
                ticket, cleanupBeforeStart = false, lock = this
            )
        }
        assertEquals(true, fresh)
        assertEquals("RUNNING", fixture.state(request.operationId))
        assertEquals(audio.sizeBytes, File(audio.reference).length())
    }

    @Test
    fun `only a complete directory can establish initial batch completion`() = runBlocking {
        val song = testSong(97_021L)
        batchKeys.add(song.stableKey())
        writeFormalAudio(context, song)
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context, forceRefresh = true, includeMetadataLessAudioForLegacyUpgrade = true
        )
        val presentation = manager.batchPresentation
        assertEquals(setOf(song.stableKey()), presentation.findStrictlyCompletedBatchSongKeys(listOf(song), snapshot))
        assertTrue(presentation.findStrictlyCompletedBatchSongKeys(
            listOf(song), snapshot.copy(rootEntriesComplete = false)
        ).isEmpty())
    }

    @Test
    fun `batch promotion publishes the first window and every bounded page in queue order`() = runBlocking {
        val first = currentDownloadParallelism(context).coerceIn(1, BATCH_OPERATION_STAGE_PAGE_SIZE)
        val songs = List(first + BATCH_OPERATION_STAGE_PAGE_SIZE + 1) { testSong(98_000L + it) }
        val batch = DownloadExecutionRoomStore.createBatchSnapshot(context, songs)
        val pages = mutableListOf<List<String>>()

        val staged = manager.admission.stageAndPromotePendingDownloadQueue(context, songs, true, batch) { index, page ->
            assertEquals(pages.size, index)
            pages.add(page.operationIds)
            if (index == 0) {
                assertEquals(first, fixture.operationDao.findAll().count { it.state == "QUEUED" })
                assertEquals("WAITING_STORAGE_MUTATION", fixture.operationDao.findAll()
                    .single { it.stableKey == songs.last().stableKey() }.state)
            }
        }

        assertEquals(listOf(first, BATCH_OPERATION_STAGE_PAGE_SIZE, 1), pages.map { it.size })
        assertEquals(songs.map { staged.operationIdsBySongKey.getValue(it.stableKey()) }, pages.flatten())
    }

    @Test
    fun `batch binding reads only missing payloads and preserves the requested order`() = runBlocking {
        val known = request(testSong(98_101L))
        val missing = request(testSong(98_102L))
        listOf(known, missing).forEach { DownloadExecutionRoomStore.upsert(context, it, "QUEUED") }
        // 重读损坏的载荷会使原本可用的队列行失效
        fixture.rewrite(known.operationId) { it.copy(sourceHintJson = "broken") }
        val ids = listOf(missing.operationId, known.operationId, missing.operationId)

        val resolved = resolveOperationRequestsForBatchBinding(context, ids, listOf(known))

        assertEquals(ids.distinct(), resolved.map { it.operationId })
        assertEquals("QUEUED", fixture.state(known.operationId))
    }

    @Test
    fun `selecting a stopped member resumes its original batch and operation`() = runBlocking {
        val song = testSong(92_001L)
        val identity = DownloadExecutionRoomStore.createBatchSnapshot(context, listOf(song))
        val original = request(song, batch = identity)
        DownloadExecutionRoomStore.upsert(context, original, "QUEUED")
        DownloadExecutionRoomStore.attachBatchIdentity(context, identity, listOf(original))
        fixture.rewrite(original.operationId) { it.copy(state = "STOPPED", stopRequestedByUser = true) }

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use { startConfirmed(listOf(song)) }

        assertEquals(identity.batchId, fixture.batchDao.findOpenBatches().single().batchId)
        val resumed = fixture.operationDao.findAll().single()
        assertEquals(original.operationId, resumed.operationId)
        assertEquals(identity.batchId, resumed.batchId)
        assertFalse(resumed.stopRequestedByUser)
        assertFalse(resumed.state == "STOPPED")
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `starting a batch recovers only transfers without a live host`() = runBlocking {
        val active = request(testSong(92_002L))
        val lost = request(testSong(92_003L))
        listOf(active, lost).forEach { DownloadExecutionRoomStore.upsert(context, it, "RUNNING") }
        BatchHostShadow.executing = setOf(active.operationId)

        startConfirmed(listOf(active.song, lost.song))

        assertEquals(listOf(lost.operationId), BatchHostShadow.requests.map { it.operationId })
        assertEquals(setOf(active.operationId, lost.operationId),
            fixture.batchDao.listMembers(fixture.batchDao.findOpenBatches().single().batchId)
                .map { it.operationId }.toSet())
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `the first visible batch already has every member in Room`() = runBlocking {
        val songs = listOf(testSong(92_004L), testSong(92_005L))
        val firstCard = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            val card = manager.batchPresentations.presentations.first { it.isNotEmpty() }.values.single()
            val members = card.batchId?.let { fixture.batchDao.listMembers(it) }.orEmpty()
            card to members.map { it.stableKey }.toSet()
        }
        try {
            startConfirmed(songs)
            val (card, members) = withTimeout(10_000L) { firstCard.await() }
            assertEquals(songs.map(SongItem::stableKey).toSet(), members)
            assertEquals(members, card.memberAttemptIds.keys)
            assertEquals(fixture.batchDao.findOpenBatches().single().batchId, card.batchId)
        } finally {
            firstCard.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `the first handoff can stop preparation with only one window of tasks`() = runBlocking {
        val window = resolveDownloadDispatchWindow(currentDownloadParallelism(context))
        val songs = List(window + 1) { testSong(93_000L + it) }
        val session = sessionFor(songs)
        BatchHostShadow.onSchedule = { _, _ -> DownloadExecutionSchedule.Deferred("window full") }

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            runtimeWiring.downloadBatchPreparation.prepareAndScheduleBatchDownloadSession(session)
        }

        assertEquals(songs.first().stableKey(), BatchHostShadow.requests.single().song.stableKey())
        assertEquals(songs.take(window).map(SongItem::stableKey).toSet(),
            manager.taskStore.currentTasks().map { it.song.stableKey() }.toSet())
        assertEquals(listOf(songs.first()), session.pendingSongs.map { it.song })
        assertEquals(songs.size, fixture.operationDao.findAll().size)
    }

    private val artifacts get() = fixture.database.managedDownloadArtifactDao()
    private val coordinator get() = manager.managedDownloadArtifactCoordinator

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `new and retryable batch artifacts belong to the persisted lease`() = runBlocking {
        val songs = listOf(testSong(95_001L), testSong(95_002L))
        val session = sessionFor(songs)
        coordinator.claim(context, songs.last(), leaseOwnerId = "previous")
        coordinator.markRetryable(context, songs.last(), "previous", "INTERRUPTED")

        runtimeWiring.downloadBatchPreparation.prepareAndScheduleBatchDownloadSession(session)

        assertEquals(songs.size, BatchHostShadow.requests.size)
        songs.forEach { song ->
            val request = requireNotNull(fixture.read(session.operationIdsBySongKey.getValue(song.stableKey())))
            assertFalse(request.artifactLeaseId == request.operationId)
            assertEquals(request.artifactLeaseId, artifacts.findAllByStableKey(song.stableKey()).single().leaseId)
        }
    }

    @Test
    fun `preparation retries acquire a lease released by another download`() = runBlocking {
        val song = testSong(95_003L)
        val session = sessionFor(listOf(song))
        val recovery = runtimeWiring.downloadBatchRecovery
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        coordinator.claim(context, song, leaseOwnerId = "other")
        val first = recovery.claimAndPrepareBatchArtifact(session, song)
        assertTrue(first.artifactClaim is ManagedDownloadArtifactClaim.InFlight)

        coordinator.markRetryable(context, song, "other", "INTERRUPTED")
        val retry = recovery.claimAndPrepareBatchArtifact(session, song)

        val expected = session.operationRequestsBySongKey.getValue(song.stableKey()).artifactLeaseId
        assertEquals(expected, retry.acquiredLeaseId)
        assertEquals(expected, artifacts.findAllByStableKey(song.stableKey()).single().leaseId)
    }

    private suspend fun oldLease(song: SongItem): ManagedDownloadArtifactClaim.InFlight {
        val claim = coordinator.claim(context, song, leaseOwnerId = "previous") as ManagedDownloadArtifactClaim.Acquired
        val older = claim.artifact.copy(updatedAtMs = System.currentTimeMillis() - 5_000L)
        artifacts.upsert(older)
        return ManagedDownloadArtifactClaim.InFlight(older)
    }

    @Test
    fun `a batch retry can reclaim an orphan even when its own operation is queued`() = runBlocking {
        val song = testSong(95_004L)
        val session = sessionFor(listOf(song))
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        oldLease(song)

        val prepared = runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)

        val expected = session.operationRequestsBySongKey.getValue(song.stableKey()).artifactLeaseId
        assertEquals(expected, prepared.acquiredLeaseId)
        assertEquals(expected, artifacts.findAllByStableKey(song.stableKey()).single().leaseId)
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `an executing owner with an unreadable request protects its lease until cancelled`() = runBlocking {
        val song = testSong(95_005L)
        val key = song.stableKey()
        val retry = request(song)
        val owner = request(song, operationId = "other-owner", artifactLeaseId = "previous")
        DownloadExecutionRoomStore.upsert(context, retry, "QUEUED")
        DownloadExecutionRoomStore.upsert(context, owner, "RUNNING")
        // 新版载荷无法解码，但旧版读取时仍保留活动表头
        fixture.rewrite(owner.operationId) { it.copy(sourceHintJson = """{"schemaVersion":999}""") }
        BatchHostShadow.executing = setOf(owner.operationId)
        val lease = oldLease(song)
        suspend fun reclaim() = runtimeWiring.downloadTransferAdmission.reclaimOrphanedTransferLeaseIfSafe(
            context, song, retry.operationId, retry.artifactLeaseId, lease, userInitiated = true
        )

        assertTrue(reclaim() is ManagedDownloadArtifactClaim.InFlight)
        assertEquals("previous", artifacts.findAllByStableKey(key).single().leaseId)
        manager.downloadCancellation.putOperationIds(key, setOf(owner.operationId))
        try {
            assertTrue(reclaim() is ManagedDownloadArtifactClaim.Acquired)
            assertEquals(retry.artifactLeaseId, artifacts.findAllByStableKey(key).single().leaseId)
        } finally {
            manager.downloadCancellation.removeOperationIds(key)
        }
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a running host keeps its task and batch card without a second artifact claim`() = runBlocking {
        val song = testSong(95_006L)
        val session = sessionFor(listOf(song), state = "RUNNING")
        BatchHostShadow.executing = session.operationIdsBySongKey.values.toSet()

        runtimeWiring.downloadBatchPreparation.prepareAndScheduleBatchDownloadSession(session)

        assertTrue(artifacts.findAllByStableKey(song.stableKey()).isEmpty())
        assertTrue(BatchHostShadow.requests.isEmpty())
        assertEquals(song.id, manager.taskStore.findTask(song.stableKey())?.attemptId)
        assertTrue(session.batchPresentationId in manager.batchPresentations.presentations.value)
    }

    private fun stopAfterTaskCreation(session: BatchDownloadSession, invalidate: SongItem? = null) {
        val key = session.requestedSongs.first().stableKey()
        var stopped = false
        `when`(connectivity.activeNetwork).thenAnswer {
            // 网络策略在任务创建后、逐曲领取前读取
            if (!stopped && manager.taskStore.findTask(key) != null) {
                stopped = true
                runBlocking {
                    fixture.rewrite(session.operationIdsBySongKey.getValue(key)) { it.copy(state = "STOPPED") }
                }
                invalidate?.let { manager.invalidateDownloadRequestGenerations(listOf(it.stableKey())) }
            }
            network
        }
    }

    @Test
    fun `settling a cancelled member leaves a stopped but unsettled task intact`() = runBlocking {
        val stopped = testSong(95_007L)
        val cancelled = testSong(95_008L)
        val session = sessionFor(listOf(stopped, cancelled))
        stopAfterTaskCreation(session, invalidate = cancelled)

        runtimeWiring.downloadBatchPreparation.prepareAndScheduleBatchDownloadSession(session)

        assertEquals("STOPPED", fixture.state(session.operationIdsBySongKey.getValue(stopped.stableKey())))
        assertEquals(stopped.id, manager.taskStore.findTask(stopped.stableKey())?.attemptId)
        assertNull(manager.taskStore.findTask(cancelled.stableKey()))
    }

    @Test
    fun `a batch with no claimable operation loses only its own card`() = runBlocking {
        val session = sessionFor(listOf(testSong(95_009L)), state = "STOPPED")
        assertEmptyBatchRemoved(session)
    }

    @Test
    fun `a batch with unreadable requests leaves no empty card`() = runBlocking {
        val session = sessionFor(listOf(testSong(95_010L)), preloadRequests = false)
        fixture.rewrite(session.operationIdsBySongKey.values.single()) { it.copy(sourceHintJson = "not-json") }
        assertEmptyBatchRemoved(session)
    }

    @Test
    fun `a batch stopped during preparation leaves no empty card`() = runBlocking {
        val session = sessionFor(listOf(testSong(95_011L)))
        stopAfterTaskCreation(session)
        assertEmptyBatchRemoved(session)
        assertEquals("STOPPED", fixture.state(session.operationIdsBySongKey.values.single()))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a rejected artifact claim drops the empty batch without preparing a transfer`() = runBlocking {
        val queued = testSong(95_013L)
        val running = testSong(95_014L)
        val session = sessionFor(listOf(queued, running))
        // 两首歌都要绑定任务，只有排队中的歌曲需要领取文件
        fixture.rewrite(session.operationIdsBySongKey.getValue(running.stableKey())) { it.copy(state = "RUNNING") }
        val admission = spy(manager.admission)
        val keys = listOf(queued.stableKey())
        var rejected = false
        doAnswer {
            rejected = true
            false
        }.`when`(admission).admitDownloadMutationForStableKeys(
            eq(context) ?: context, eq(session.admissionTicket), eq(keys) ?: keys,
            any<suspend (Set<String>) -> Unit>() ?: { _ -> }
        )

        runtimeWiring.batchPreparationForTest(admission).prepareAndScheduleBatchDownloadSession(session)

        assertTrue(rejected)
        assertTrue(artifacts.findAllByStableKey(queued.stableKey()).isEmpty())
        assertTrue(session.pendingSongs.isEmpty())
        assertTrue(BatchHostShadow.requests.isEmpty())
        assertFalse(session.batchPresentationId in manager.batchPresentations.presentations.value)
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a rejected first window drops its empty card without handing the tail to the pump`() = runBlocking {
        val window = resolveDownloadDispatchWindow(currentDownloadParallelism(context))
        val songs = List(window + 1) { testSong(95_100L + it) }
        val session = sessionFor(songs)
        val first = songs.first().stableKey()
        val request = session.operationRequestsBySongKey.getValue(first)
        val admission = spy(manager.admission)
        var rejected = false
        doAnswer {
            rejected = true
            false
        }.`when`(admission).isDownloadAdmissionTicketCurrent(
            context, session.admissionTicket, first, request.operationId
        )

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            runtimeWiring.batchPreparationForTest(admission).prepareAndScheduleBatchDownloadSession(session)
        }

        assertTrue(rejected)
        assertEquals(request.artifactLeaseId, artifacts.findAllByStableKey(first).single().leaseId)
        assertTrue(session.pendingSongs.isEmpty())
        assertTrue(BatchHostShadow.requests.isEmpty())
        assertFalse(session.shouldYieldToSharedPump)
        assertFalse(session.batchPresentationId in manager.batchPresentations.presentations.value)
    }

    private suspend fun assertEmptyBatchRemoved(session: BatchDownloadSession) {
        val other = manager.batchPresentation.beginBatchDownloadPresentation(listOf(testSong(95_012L)))
        val cards = manager.batchPresentations.presentations
        assertTrue(session.batchPresentationId in cards.value)

        runtimeWiring.downloadBatchPreparation.prepareAndScheduleBatchDownloadSession(session)

        assertEquals(setOf(other), cards.value.keys)
    }

    @Test
    fun `consecutive forced recovery lookups reuse the same directory snapshot`() = runBlocking {
        val song = testSong(96_001L)
        batchKeys.add(song.stableKey())
        val audio = writeFormalAudio(context, song)
        val scheduling = DownloadScheduling(
            manager.scope, DownloadStartupRecoveryState(), manager.downloadAdmissionGate,
            manager.admission, GlobalDownloadManagerSchedulingPort
        )
        val first = requireNotNull(scheduling.loadFinalizationRecoverySnapshot(context, forceRefresh = true))
        val second = scheduling.loadFinalizationRecoverySnapshot(context, forceRefresh = true)

        assertSame(first, second)
        assertTrue((first.audioEntries + first.audioEntriesWithoutMetadata).any { it.name == audio.name })
    }

    @Test
    fun `a file found after the batch claim completes the queued song without another transfer`() = runBlocking {
        val song = testSong(96_010L).copy(durationMs = 2_000L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song))
        val request = session.operationRequestsBySongKey.getValue(key)
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        session.artifactClaims.putAll(coordinator.prepareMissingArtifacts(
            context, listOf(song), mapOf(key to request.artifactLeaseId)
        ))
        assertTrue(session.artifactClaims[key] is ManagedDownloadArtifactClaim.Acquired)
        val audio = writeFormalAudio(context, song)
        assertTrue(manager.downloadedAudioMetadataStore.persist(
            context, audio, song, downloadFinalized = true, resolveExistingSidecars = false,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
        ))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)

        runtimeWiring.downloadBatchArtifactPreparation.prepareBatchDownloadSongAdmitted(session, song, snapshot)

        assertEquals("COMPLETED", fixture.state(request.operationId))
        val artifact = artifacts.findAllByStableKey(key).single()
        assertEquals("FINALIZED", artifact.state)
        assertEquals(audio.reference, artifact.audioReference)
        assertEquals(setOf(key), session.settledSongKeys)
        assertTrue(session.pendingSongs.isEmpty())
    }

    @Test
    fun `a formal file finalized during batch preparation is settled without another transfer`() = runBlocking {
        val song = testSong(96_002L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song), state = "CORE_COMMITTED")
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        val request = session.operationRequestsBySongKey.getValue(key)
        val audio = session.captureCommittedAudio(song)

        // 退避期间另一个任务已完成发布，批次仍持有收尾前的快照
        fixture.rewrite(request.operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }
        assertTrue(coordinator.markFinalized(context, song, audio, request.artifactLeaseId).isApplied)
        runtimeWiring.downloadBatchArtifactPreparation.prepareBatchDownloadSongAdmitted(session, song, null)

        assertEquals(setOf(key), session.settledSongKeys)
        assertTrue(session.pendingSongs.isEmpty())
        assertNull(manager.taskStore.findTask(key))
        assertEquals("FINALIZED", artifacts.findAllByStableKey(key).single().state)
    }

    @Test
    fun `a committed file remains available for batch finalization without a prepared task`() = runBlocking {
        val song = testSong(96_003L)
        val session = sessionFor(listOf(song), state = "CORE_COMMITTED")
        val request = session.operationRequestsBySongKey.values.single()
        val audio = session.captureCommittedAudio(song)

        val prepared = runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)

        assertNull(prepared.attemptId)
        assertTrue(prepared.requiresFinalizationRecovery)
        assertEquals(request.artifactLeaseId, prepared.acquiredLeaseId)
        assertEquals(audio.reference, artifacts.findAllByStableKey(song.stableKey()).single().audioReference)
    }

    @Test
    fun `unfinished batch finalization returns false and keeps the recovered task pending`() = runBlocking {
        val song = testSong(96_005L)
        val key = song.stableKey()
        val session = sessionFor(listOf(song), state = "CORE_COMMITTED")
        assertTrue(runtimeWiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, listOf(song)))
        val task = requireNotNull(manager.taskStore.findTask(key))
        val audio = session.captureCommittedAudio(song)
        val prepared = runtimeWiring.downloadBatchRecovery.claimAndPrepareBatchArtifact(session, song)
        assertEquals(DownloadStatus.QUEUED, task.status)
        assertEquals(task.attemptId, prepared.attemptId)
        // 收尾只启动了资源补全，音频尚未完成发布
        val finalization = mock(DownloadFinalization::class.java) {
            runBlocking { fixture.rewrite(prepared.operationId) { it.copy(state = "ASSETS_ENRICHING") } }
            Unit
        }
        val preparation = DownloadBatchArtifactPreparation(
            manager.admission, manager.batchPresentation, manager.catalogArtifacts,
            manager.downloadedAudioMetadataStore, finalization, coordinator, manager.requestGenerationTracker,
            manager.taskStore, runtimeWiring.downloadBatchRecovery, runtimeWiring.downloadExistingAudio,
            mock(DownloadBatchFinalizationLookup::class.java, Answer { audio }),
            runtimeWiring.downloadPostCoreOperationRecovery
        )

        assertFalse(preparation.tryFinalizePreparedBatchArtifact(session, song, prepared))

        assertEquals("ASSETS_ENRICHING", fixture.state(prepared.operationId))
        assertEquals("CORE_COMMITTED", artifacts.findAllByStableKey(key).single().state)
        assertEquals(task, manager.taskStore.findTask(key))
        val member = fixture.member(requireNotNull(session.durableBatchIdentity), song)
        assertEquals(DownloadBatchMemberTerminal.NONE, member.terminalBits)
    }

    @Test
    fun `a recovered task stays unfinished while its audio still needs enrichment`() = runBlocking {
        val song = testSong(96_004L)
        val request = request(song, attemptId = 71L, requiresWifiNetwork = false)
        batchKeys.add(song.stableKey())
        DownloadExecutionRoomStore.upsert(context, request, "CORE_COMMITTED")
        val audio = writeFormalAudio(context, song)
        val handedOver = mutableListOf<Boolean>()
        val finalization = mock(DownloadFinalization::class.java) { call ->
            runBlocking {
                val lease = requireNotNull(fixture.read(request.operationId)).artifactLeaseId
                handedOver += lease in call.arguments
                check(coordinator.markCoreCommitted(context, song, audio, lease).isApplied)
                fixture.rewrite(request.operationId) { it.copy(state = "ASSETS_ENRICHING") }
            }
            Unit
        }
        val recovery = DownloadRuntimeTestSupport().postCoreRecovery(finalization)

        val settled = recovery.recoverPostCoreDownloadOperation(
            context, song, request.operationId, request.attemptId, manager.downloadAdmissionGate.ticket()
        )

        assertFalse(settled)
        assertEquals("finalization has to use the lease taken for the recovery", listOf(true), handedOver)
        assertEquals("ASSETS_ENRICHING", fixture.state(request.operationId))
        val artifact = artifacts.findAllByStableKey(song.stableKey()).single()
        assertEquals("CORE_COMMITTED", artifact.state)
        assertEquals(audio.reference, artifact.audioReference)
        val task = requireNotNull(manager.taskStore.findTask(song.stableKey()))
        assertEquals(request.attemptId, task.attemptId)
        assertFalse(task.status == DownloadStatus.COMPLETED)
    }

    private suspend fun sessionFor(
        songs: List<SongItem>,
        state: String = "QUEUED",
        preloadRequests: Boolean = true
    ): BatchDownloadSession {
        batchKeys.addAll(songs.map(SongItem::stableKey))
        return queuedBatchSession(context, songs, state, preloadRequests)
    }

    @Before
    fun prepareFixture() {
        restoreScheduledWork = manager.catalogPersistence.captureScheduledWorkForTest()
        backgroundWork = TestBackgroundWork()
        previousTaskAttempts = manager.taskStore.currentTasks().associate { it.song.stableKey() to it.attemptId }
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        `when`(connectivity.activeNetwork).thenReturn(network)
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        val files = directory.newFolder("files")
        val external = directory.newFolder("external")
        context = object : ContextWrapper(fixture.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getExternalFilesDir(type: String?): File = external
            override fun getSystemService(name: String): Any? =
                if (name == CONNECTIVITY_SERVICE) connectivity else super.getSystemService(name)
        }
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            environment = object : DownloadEnvironment {
                override val applicationContext: Context get() = context
                override val sharedOkHttpClient = OkHttpClient()
                override val instrumentationTestActive = true
                override fun recordDownloadBytes(networkType: TrafficNetworkType, bytes: Long) = Unit
                override suspend fun mobileDataHighRiskPromptEnabled(): Boolean = true
                override suspend fun awaitInteractiveContent() = Unit
                override fun scheduleQuarantineRecovery(context: Context) = Unit
            },
            sources = sources,
            lyrics = mock(DownloadLyricServices::class.java),
            credentials = mock(DownloadCredentials::class.java),
            playback = mock(DownloadedPlaybackHost::class.java)
        ))
    }

    @After
    fun closeFixture() = runBlocking {
        try {
            backgroundWork.cancelNew()
            val createdTasks = manager.taskStore.currentTasks().filter { task ->
                previousTaskAttempts[task.song.stableKey()] != task.attemptId
            }.associate { it.song.stableKey() to it.attemptId }
            manager.taskStore.removeDownloadTasks(createdTasks)
            createdTasks.keys.forEach(manager.executionState::dropArtifactLeaseForTest)
            if (batchKeys.isNotEmpty()) {
                manager.invalidateDownloadRequestGenerations(batchKeys)
                batchKeys.forEach(manager.executionState::dropArtifactLeaseForTest)
                fixture.operationDao.findAll().filter { it.stableKey in batchKeys }.forEach {
                    manager.progressCheckpoints.latestProgressStore.remove(it.operationId)
                }
                ManagedDownloadStorage.invalidateSnapshotForTest()
                restoreRecoverySnapshot(previousRecoverySnapshot)
            }
            AudioDownloadManager.operationRegistry.removeNetworkPolicyPaused(createdTasks.keys)
            manager.clearBatchDownloadPresentation()
        } finally {
            restoreScheduledWork()
            BatchHostShadow.reset()
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    @Test
    fun `unconfirmed mobile batch has no persistent work to restore`() =
        assertUnconfirmedBatchLeavesNoWork(TrafficNetworkType.MOBILE)

    @Test
    fun `a single mobile download waits for confirmation before entering the queue`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val song = testSong(91_003L)
        val requests = runtimeWiring.downloadUserRequests
        val scopeJob = checkNotNull(manager.scope.coroutineContext[Job])
        val previous = scopeJob.children.toSet()

        val prompt = withTimeout(10_000L) {
            val confirmation = async(start = CoroutineStart.UNDISPATCHED) {
                manager.trafficRiskDownloadRequests.first()
            }
            requests.scheduleUserDownload(context, song, skipTrafficRiskPrompt = false)
            // 提示发出时，提交协程可能还没退出
            scopeJob.children.filterNot { it in previous }.toList().forEach { it.join() }
            confirmation.await()
        }

        assertFalse(prompt.isBatch)
        assertEquals(listOf(song), prompt.songs)
        assertTrue(fixture.operationDao.findAll().isEmpty())
        assertTrue(manager.taskStore.currentTasks().isEmpty())
        verifyNoInteractions(sources)
    }

    @Test
    fun `unconfirmed roaming batch has no persistent work to restore`() =
        assertUnconfirmedBatchLeavesNoWork(TrafficNetworkType.ROAMING)

    @Test
    fun `repeated cancelled requests do not accumulate batches`() {
        repeat(3) { assertUnconfirmedBatchLeavesNoWork(TrafficNetworkType.MOBILE) }
    }

    @Test
    fun `confirmation persists one recoverable batch when the network becomes unavailable`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val songs = listOf(testSong(91_001L), testSong(91_002L))
        val confirmation = awaitBatchConfirmation(songs)
        assertNoPersistedWork()
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(false)
        assertEquals(null, context.currentDownloadNetworkTypeOrNull())

        withTimeout(10_000L) {
            val startup = checkNotNull(runtimeWiring.downloadBatchStartup.startBatchDownload(
                context = context,
                songs = confirmation.songs,
                skipTrafficRiskPrompt = true,
                cleanupBeforeStart = false,
                deferForNetworkPolicy = true
            ))
            startup.join()
            assertFalse(startup.isCancelled)
            val batch = fixture.batchDao.findOpenBatches().single()
            val operations = fixture.operationDao.findAll()
            assertEquals(songs.size, batch.totalCount)
            assertEquals(songs.size, operations.size)
            assertEquals(songs.map(SongItem::stableKey).toSet(), operations.map { it.stableKey }.toSet())
            assertTrue(operations.all { it.state == "QUEUED" && it.batchId == batch.batchId })
            assertTrue(manager.taskStore.currentTasks().all { it.status == DownloadStatus.WAITING_NETWORK })
            verifyNoInteractions(sources)

            manager.clearBatchDownloadPresentation()
            runtimeWiring.downloadStartupStateRestore.restorePersistedBatchDownloadPresentations(context)
            val restored = manager.batchPresentations.presentations.value.values.single()
            assertEquals(batch.batchId, restored.batchId)
            assertEquals(songs.size, restored.memberAttemptIds.size)
        }
    }

    @Test
    fun `the page hears that a batch started only after the user agreed to use mobile data`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val started = AtomicInteger()
        val request = awaitBatchConfirmation(listOf(testSong(91_001L), testSong(91_002L)), onStarted = started::incrementAndGet)
        assertEquals("the user can still say no", 0, started.get())

        withTimeout(10_000L) {
            runtimeWiring.downloadUserRequests.confirmTrafficRiskDownloadImpl(context, request)
            while (started.get() == 0) delay(10L)
        }
        assertEquals(1, fixture.batchDao.findOpenBatches().size)
        assertEquals(1, started.get())
    }

    /** 去掉 prepareBatchDownloadStartup 里 preparedSnapshot == null 的提前返回就会红：页面先听到“已开始”，启动协程随后抛异常 */
    @Test
    fun `a batch the full storage refuses is not announced and can be tried again`() = runBlocking {
        val song = testSong(99_131L)
        batchKeys.add(song.stableKey())
        val started = AtomicInteger()
        val startup = runtimeWiring.batchStartupForTest(this)
        suspend fun tryBatch() = requireNotNull(startup.startBatchDownload(
            context, listOf(song), skipTrafficRiskPrompt = true, onStarted = started::incrementAndGet
        )).join()
        val storage = fixture.database.openHelper.writableDatabase
        storage.execSQL(
            "CREATE TRIGGER storage_full BEFORE INSERT ON download_batch BEGIN SELECT RAISE(ABORT, 'disk full'); END"
        )

        tryBatch()

        assertEquals("the page must not say that the download started", 0, started.get())
        assertTrue(fixture.operationDao.findAll().isEmpty())
        assertTrue(manager.taskStore.currentTasks().isEmpty())
        assertTrue(manager.batchPresentations.presentations.value.isEmpty())

        storage.execSQL("DROP TRIGGER storage_full")
        tryBatch()

        assertEquals(1, started.get())
        assertEquals("QUEUED", fixture.operationDao.findAll().single().state)
    }

    @Test
    fun `wifi admission retains wifi policy when the network changes before staging`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val wifi = mock(NetworkCapabilities::class.java)
        `when`(wifi.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        `when`(wifi.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(wifi.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        `when`(connectivity.getNetworkCapabilities(network)).thenAnswer {
            // 批次提交后切换网络，精确覆盖确认门与 operation 入队之间的窗口
            val batchExists = fixture.database.openHelper.readableDatabase
                .query("SELECT COUNT(*) FROM download_batch").use { cursor ->
                    cursor.moveToFirst() && cursor.getInt(0) > 0
                }
            if (batchExists) capabilities else wifi
        }
        assertEquals(TrafficNetworkType.WIFI, context.currentDownloadNetworkTypeOrNull())
        val songs = listOf(testSong(91_001L), testSong(91_002L))

        withTimeout(10_000L) {
            val startup = checkNotNull(runtimeWiring.downloadBatchStartup.startBatchDownload(
                context = context,
                songs = songs,
                skipTrafficRiskPrompt = false,
                cleanupBeforeStart = false,
                deferForNetworkPolicy = true
            ))
            startup.join()
            assertFalse(startup.isCancelled)
            assertEquals(TrafficNetworkType.MOBILE, context.currentDownloadNetworkTypeOrNull())
            val operations = fixture.operationDao.findAll()
            assertEquals(songs.size, operations.size)
            operations.forEach { operation ->
                assertTrue("wifi admission must not authorize cellular transfer",
                    checkNotNull(DownloadExecutionRoomStore.read(context, operation.operationId, fixture.database))
                        .requiresWifiNetwork)
            }
            assertTrue(manager.taskStore.currentTasks().all { it.status == DownloadStatus.WAITING_NETWORK })
            verifyNoInteractions(sources)
        }
    }

    @Test
    fun `unconfirmed request does not promote or resume an existing owned operation`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val song = testSong(91_001L)
        val identity = fixture.createBatch(listOf(song))
        val existing = request(song, userInitiated = false, batch = identity)
        fixture.upsert(existing, "QUEUED")
        DownloadExecutionRoomStore.attachBatchIdentity(context, identity, listOf(existing), fixture.database)
        val batchesBefore = fixture.batchDao.findOpenBatches()
        val membersBefore = fixture.batchDao.listMembers(identity.batchId)
        val operationsBefore = fixture.operationDao.findAll()

        assertEquals(listOf(song), awaitBatchConfirmation(listOf(song)).songs)

        assertEquals(batchesBefore, fixture.batchDao.findOpenBatches())
        assertEquals(membersBefore, fixture.batchDao.listMembers(identity.batchId))
        assertEquals(operationsBefore, fixture.operationDao.findAll())
        assertTrue(manager.taskStore.currentTasks().isEmpty())
        assertTrue(manager.batchPresentations.presentations.value.isEmpty())
        verifyNoInteractions(sources)
    }

    @Test
    fun `delete cleanup timeout requests confirmation before persisting deferred work`() = runBlocking {
        useNetwork(TrafficNetworkType.MOBILE)
        val songs = listOf(testSong(91_001L), testSong(91_002L))
        val keys = songs.map(SongItem::stableKey)
        manager.catalogDeletion.beginDownloadedSongDeletion(keys)
        try {
            val timeoutMs = DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS + 5_000L
            assertEquals(songs, awaitBatchConfirmation(songs, timeoutMs).songs)
            assertNoPersistedWork()
            verifyNoInteractions(sources)
        } finally {
            manager.catalogDeletion.endDownloadedSongDeletion(keys)
        }
    }

    private fun assertUnconfirmedBatchLeavesNoWork(networkType: TrafficNetworkType) = runBlocking {
        useNetwork(networkType)
        val songs = listOf(testSong(91_001L), testSong(91_002L))
        val request = awaitBatchConfirmation(songs)
        assertTrue(request.isBatch)
        assertEquals(networkType, request.networkType)
        assertEquals(songs, request.songs)
        assertNoPersistedWork()
    }

    private fun useNetwork(networkType: TrafficNetworkType) {
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING))
            .thenReturn(networkType == TrafficNetworkType.MOBILE)
        assertEquals(networkType, context.currentDownloadNetworkTypeOrNull())
    }

    private suspend fun awaitBatchConfirmation(
        songs: List<SongItem>,
        timeoutMs: Long = 10_000L,
        onStarted: () -> Unit = {}
    ): TrafficRiskDownloadRequest =
        withTimeout(timeoutMs) {
            val confirmation = async(start = CoroutineStart.UNDISPATCHED) {
                manager.trafficRiskDownloadRequests.first()
            }
            val startup = checkNotNull(runtimeWiring.downloadBatchStartup.startBatchDownload(
                context = context,
                songs = songs,
                skipTrafficRiskPrompt = false,
                onStarted = onStarted
            ))
            val request = confirmation.await()
            startup.join()
            assertFalse("batch startup must complete without cancellation", startup.isCancelled)
            request
        }

    private suspend fun assertNoPersistedWork() {
        // 取消确认框只丢弃请求，不能依靠额外清理撤销已经落盘的批次
        val persistedBatches = fixture.batchDao.findOpenBatches()
        val persistedOperations = fixture.operationDao.findAll()
        runtimeWiring.downloadStartupStateRestore.restorePersistedBatchDownloadPresentations(context)

        assertTrue("unconfirmed batch must not be durable", persistedBatches.isEmpty())
        assertEquals("unconfirmed batch must not leave terminal rows either", null,
            fixture.batchDao.findMaxGeneration())
        assertTrue("unconfirmed batch must not create operations", persistedOperations.isEmpty())
        assertTrue("unconfirmed batch must not create tasks", manager.taskStore.currentTasks().isEmpty())
        assertTrue("restart must not restore an unconfirmed batch card",
            manager.batchPresentations.presentations.value.isEmpty())
    }
}
