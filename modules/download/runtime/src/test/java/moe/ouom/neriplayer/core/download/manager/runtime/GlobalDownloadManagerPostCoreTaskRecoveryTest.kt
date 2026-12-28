package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.TestBackgroundWork
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactMutationResult
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.batch.restoreRecoverySnapshot
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCoreCommit
import moe.ouom.neriplayer.core.download.manager.commit.DownloadEnrichment
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.commit.ensureCoreRecoveryOperation
import moe.ouom.neriplayer.core.download.manager.commit.grantCoreCommit
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskInteraction
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.facade.withValidatedNetwork
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadInvalidCoreRecovery
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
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
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GlobalDownloadManagerPostCoreTaskRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val fixture = DownloadExecutionRoomFixture()
    private val manager = GlobalDownloadManager
    private val runtimeWiring by lazy {
        val audio = buildAudioDownloadCollaborators()
        val catalogEntry = DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog)
        GlobalDownloadManagerRuntimeWiring(audio, DownloadRuntimeDependencies(audio, catalogEntry))
    }
    private val song = testSong(637L)
    private val operationId = "post-core-task-recovery"
    private val transfer = request(song, operationId = operationId, attemptId = 71L)
    private val callback by lazy { CoreCommitTestSupport(fixture.context, transfer, directory.newFile("Song.mp3")) }
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private lateinit var backgroundWork: TestBackgroundWork

    @Test
    fun `finalization prefers the queued song alias over an older copy on disk`() = runBlocking<Unit> {
        val context = fixture.context
        val queued = song.copy(mediaUri = "content://downloads/new")
        val completed = StoredEntry("new.mp3", "content://downloads/new", "content://downloads/new", null, 20L, 2L)
        val old = StoredEntry("old.mp3", "/old.mp3", "file:///old.mp3", "/old.mp3", 10L, 1L)
        val bridge = AudioDownloadReferenceRegistry(60_000L, 4)
        bridge.rememberCompletedAudioReference("previous-key", completed)
        assertNull(bridge.peekCompletedAudioReference(queued.stableKey()))
        assertEquals(completed, bridge.peekCompletedAudioReference(queued))
        val runtime = mock(DownloadRuntime::class.java)
        `when`(runtime.resolveStoredAudio(context, queued)).thenReturn(old)
        val commit = mock(DownloadCoreCommit::class.java)
        val finalization = DownloadFinalization(
            admission = manager.admission,
            catalogArtifacts = manager.catalogArtifacts,
            catalogPublication = manager.catalogPublication,
            commitArtifacts = manager.commitArtifacts,
            completedAudioReferences = bridge,
            coreCommit = commit,
            downloadCancellation = manager.downloadCancellation,
            downloadRuntime = runtime,
            downloadedAudioMetadataStore = mock(DownloadedAudioMetadataStore::class.java),
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            scheduling = manager.scheduling,
            taskStore = manager.taskStore,
            taskPresentationUpdates = mock(DownloadTaskPresentationUpdates::class.java)
        )

        finalization.finalizeCompletedDownload(
            context, queued, allowMissingTask = true, admissionAlreadyHeld = true, directoryMutationLeaseOwned = true
        )

        verify(commit).completeCoreDownloadAndEnqueueEnrichment(
            context, queued, completed, null, null, null, null, true, true, null, null, false
        )
    }

    @Before
    fun installFixture() {
        backgroundWork = TestBackgroundWork()
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        val environment = mock(DownloadEnvironment::class.java)
        `when`(environment.applicationContext).thenReturn(fixture.context)
        `when`(environment.instrumentationTestActive).thenReturn(true)
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            environment, mock(DownloadSourceServices::class.java),
            mock(DownloadLyricServices::class.java), mock(DownloadCredentials::class.java),
            mock(DownloadedPlaybackHost::class.java)))
    }

    @After
    fun restoreFixture() = runBlocking<Unit> {
        try {
            manager.assetEnrichmentCoordinator.cancelAndJoin(setOf(operationId), "test cleanup", 5_000L)
            backgroundWork.cancelNew()
            manager.progressCheckpoints.latestProgressStore.remove(operationId)
            manager.taskStore.removeDownloadTask(song.stableKey())
            AudioDownloadManager.operationRegistry.clearCoreCommitted(operationId)
            manager.clearSongCancelled(song.stableKey())
            AudioDownloadManager.operationRegistry.removeNetworkPolicyPaused(setOf(song.stableKey()))
        } finally {
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    @Test
    fun `the network host leaves committed audio to enrichment without closing the operation`() = runBlocking {
        for (state in listOf("CORE_COMMITTED", "ASSETS_ENRICHING")) {
            val id = "$operationId-$state"
            fixture.upsert(request(song, id, attemptId = 71L), state)
            val result = runtimeWiring.downloadPostCoreOperationRecovery.executionResultForOperation(
                fixture.context, id, song.stableKey(), 71L
            )

            assertEquals(DownloadExecutionResult.AlreadyHandled, result)
            assertEquals(state, fixture.state(id))
        }
    }

    @Test
    fun `recovery waiting for the song lock yields to enrichment that took ownership`() = runBlocking {
        val key = song.stableKey()
        val context = onNetworkRead(wifiConnection()) {}
        val ticket = requireNotNull(manager.downloadAdmissionGate.openTicketOrNull())
        val original = request(song, operationId, attemptId = 71L)
        fixture.upsert(original, "ASSETS_ENRICHING")
        AudioDownloadManager.operationRegistry.addNetworkPolicyPaused(setOf(key))
        val release = CompletableDeferred<Unit>()
        try {
            val recovery = manager.withSongExecutionLock(key) {
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    manager.recoverPostCoreDownloadOperation(context, song, operationId, 71L, ticket)
                }
                val started = CompletableDeferred<Unit>()
                manager.assetEnrichmentCoordinator.enqueue(operationId) {
                    started.complete(Unit)
                    release.await()
                }
                withTimeout(10_000L) { started.await() }
                waiting
            }
            withTimeout(10_000L) { recovery.await() }

            assertEquals(DownloadStage.ASSETS_ENRICHING, manager.taskStore.findTask(key)?.progress?.stage)
            assertTrue(AudioDownloadManager.operationRegistry.isNetworkPolicyPaused(key))
            assertEquals(original.artifactLeaseId, fixture.read(operationId)?.artifactLeaseId)
            assertTrue(fixture.database.managedDownloadArtifactDao().findAllByStableKey(key).isEmpty())
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `manual resume keeps the card until cancellation settles and retires the old operation before admission`() = runBlocking {
        val key = song.stableKey()
        fixture.upsert(request(song, operationId, attemptId = 71L), "CANCELLED")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.CANCELLED,
            durableAttemptIds = mapOf(key to 71L))
        val card = requireNotNull(manager.taskStore.findTask(key))
        val started = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val submitted = CompletableDeferred<Pair<Boolean, String?>>()
        val requests = mock(DownloadUserRequests::class.java) { call ->
            submitted.complete(call.getArgument<Boolean>(6) to runBlocking { fixture.state(operationId) })
            null
        }
        val interaction = DownloadTaskInteraction(manager.downloadAdmissionGate, manager.downloadCancellation,
            manager.downloadRuntime, this, manager.taskStore, requests)
        val previous = manager.downloadCancellation.putOperationIds(key, setOf(operationId))
        manager.downloadCancellation.markCancelled(key)
        val job = manager.assetEnrichmentCoordinator.enqueue(operationId) {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    cleaning.complete(Unit)
                    release.await()
                }
            }
        }
        try {
            withTimeout(10_000L) { started.await() }
            interaction.resumeDownloadTaskImpl(fixture.context, key)
            assertEquals(card, manager.taskStore.findTask(key))
            withTimeout(10_000L) {
                select<Unit> {
                    cleaning.onAwait {}
                    submitted.onAwait { error("resume overtook cancellation") }
                }
            }
            assertEquals("CANCELLED", fixture.state(operationId))
            release.complete(Unit)
            assertEquals(true to null, withTimeout(10_000L) { submitted.await() })
            assertEquals(card, manager.taskStore.findTask(key))
        } finally {
            release.complete(Unit)
            job.cancelAndJoin()
            if (previous == null) manager.downloadCancellation.removeOperationIds(key)
            else manager.downloadCancellation.putOperationIds(key, previous)
        }
    }

    private fun wifiConnection(): ConnectivityManager {
        val connectivity = mock(ConnectivityManager::class.java)
        val network = mock(Network::class.java)
        val capabilities = mock(NetworkCapabilities::class.java)
        `when`(connectivity.activeNetwork).thenReturn(network)
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        return connectivity
    }

    @Test
    fun `the host leaves active enrichment and its progress with the existing owner`() = runBlocking {
        withActiveEnrichment {
            manager.managedDownloadArtifactCoordinator.claim(fixture.context, song, leaseOwnerId = "enrichment-owner")
            try {
                val result = manager.executeDownloadOperation(fixture.context, song, operationId, preparedAttemptId = 71L)

                assertEquals(DownloadExecutionResult.AlreadyHandled, result)
                assertEquals("ASSETS_ENRICHING", fixture.state(operationId))
                val task = requireNotNull(manager.taskStore.findTask(song.stableKey()))
                assertEquals(71L, task.attemptId)
                assertEquals(DownloadStage.ASSETS_ENRICHING, task.progress?.stage)
                assertEquals(operationId, task.progress?.operationId)
            } finally {
                manager.progressCheckpoints.latestProgressStore.remove(operationId)
            }
        }
    }

    @Test
    fun `missing core audio reopens the same transfer before waiting for wifi`() = runBlocking {
        fixture.upsert(request(song, operationId, attemptId = 71L), "CORE_COMMITTED")
        val previousSnapshots = ManagedDownloadStorage.snapshotJobsForTest()
        val previousRecoverySnapshot = manager.startupRecoveryState.finalizationRecoverySnapshotCache
        val previousOverride = manager.networkPolicy.mobileDataOverrideAllowed
        manager.networkPolicy.overrideMobileDataAllowedForTest(false)
        var reopened = false
        val offline = onNetworkRead {
            if (!reopened) {
                val row = runBlocking { fixture.row(operationId) }
                reopened = row.state == "RUNNING" && row.lastErrorCode == "CORE_AUDIO_REFERENCE_MISSING"
            }
        }
        try {
            val result = manager.executeDownloadOperation(offline, song, operationId, preparedAttemptId = 71L)

            assertTrue(reopened)
            assertEquals(DownloadExecutionResult.NetworkPolicyWaiting, result)
            assertEquals("NETWORK_POLICY_WAITING", fixture.row(operationId).lastErrorCode)
            assertEquals(71L, fixture.read(operationId)?.attemptId)
            assertEquals(DownloadStatus.WAITING_NETWORK, manager.taskStore.findTask(song.stableKey())?.status)
        } finally {
            manager.networkPolicy.overrideMobileDataAllowedForTest(previousOverride)
            manager.executionState.dropArtifactLeaseForTest(song.stableKey())
            manager.progressCheckpoints.latestProgressStore.remove(operationId)
            (ManagedDownloadStorage.snapshotJobsForTest() - previousSnapshots).forEach { it.cancelAndJoin() }
            ManagedDownloadStorage.invalidateSnapshotForTest()
            restoreRecoverySnapshot(previousRecoverySnapshot)
        }
    }

    @Test
    fun `a full enrichment queue leaves a waiting card and durable work for the shared worker`() = runBlocking {
        callback.commit()

        assertTrue(callback.queued)
        assertEquals("ASSETS_ENRICHING", fixture.state(operationId))
        assertEquals(DownloadStatus.QUEUED, callback.task.status)
        assertEquals(DownloadStage.WAITING_HOST, callback.task.progress?.stage)
        assertEquals(operationId, callback.task.progress?.operationId)
        assertFalse(callback.ownsCore)
        assertFalse(callback.releaseLease())
    }

    @Test
    fun `clearing after task publication prevents a late callback from recreating the operation`() = runBlocking {
        callback.commit { callback.task.progress?.stage != DownloadStage.ASSETS_ENRICHING }

        assertEquals(DownloadStage.ASSETS_ENRICHING, callback.task.progress?.stage)
        assertNull(fixture.state(operationId))
        assertFalse(callback.releaseLease())
        assertFalse(callback.queued)
    }

    @Test
    fun `a rejected enrichment update releases the audio lease when the ticket expires`() = runBlocking {
        fixture.upsert(transfer, "CORE_COMMITTED")
        val db = fixture.database.openHelper.writableDatabase
        // 只有实际尝试登记增强时才让取消抢先落库，并拒绝原更新
        db.execSQL("""
            CREATE TRIGGER cancel_before_enrichment BEFORE UPDATE OF state ON download_operation
            WHEN OLD.operation_id = '$operationId' AND NEW.state = 'ASSETS_ENRICHING'
            BEGIN
                UPDATE download_operation SET state = 'CANCELLED', last_error_code = 'USER_CANCELLED'
                WHERE operation_id = OLD.operation_id;
                SELECT RAISE(IGNORE);
            END
        """.trimIndent())
        fun cancelled() = db.query(
            "SELECT state FROM download_operation WHERE operation_id = ?", arrayOf(operationId)
        ).use { it.moveToFirst() && it.getString(0) == "CANCELLED" }

        var expired = false
        callback.commit {
            expired = cancelled()
            !expired
        }

        assertTrue(expired)
        val rejected = fixture.row(operationId)
        assertEquals("USER_CANCELLED", rejected.lastErrorCode)
        assertEquals("CANCELLED", rejected.state)
        assertFalse(callback.releaseLease())
        assertFalse(callback.ownsCore)
        assertFalse(callback.queued)
    }

    @Test
    fun `clearing just after enrichment takes ownership leaves no in memory owner`() = runBlocking {
        var tookOwnership = false
        callback.commit {
            tookOwnership = callback.ownsCore
            !tookOwnership
        }

        assertTrue(tookOwnership)
        assertFalse(callback.ownsCore)
        assertFalse(callback.releaseLease())
        assertFalse(callback.queued)
    }

    @Test
    fun `an unconfirmed audio commit keeps the file and requests recovery after releasing the transfer`() = runBlocking {
        val leasesAtRecovery = mutableListOf<Boolean>()
        doAnswer {
            leasesAtRecovery.add(callback.releaseLease())
            null
        }.`when`(callback.admission).scheduleStartupArtifactRecovery(fixture.context)

        callback.commit(ManagedDownloadArtifactMutationResult.EXPECTED_LEASE_NOT_FOUND)

        assertEquals(listOf(false), leasesAtRecovery)
        assertEquals(64L, callback.file.length())
        assertEquals("CORE_COMMITTED", fixture.state(operationId))
        assertEquals(DownloadStatus.QUEUED, callback.task.status)
        assertEquals(DownloadStage.WAITING_RETRY, callback.task.progress?.stage)
        assertFalse(callback.releaseLease())
        assertFalse(callback.queued)
        verify(callback.admission).scheduleStartupArtifactRecovery(fixture.context)
    }

    @Test
    fun `a missing operation is rebuilt with its original identity and needs no new transfer`() = runBlocking {
        val recovered = ensureCoreRecoveryOperation(fixture.context, song, operationId, "original", 71L)

        assertEquals(operationId, recovered)
        assertEquals("CORE_COMMITTED", fixture.state(operationId))
        val restored = requireNotNull(fixture.read(operationId))
        assertEquals(song.stableKey(), restored.song.stableKey())
        assertEquals(71L, restored.attemptId)
        assertEquals("original", restored.artifactLeaseId)
    }

    @Test
    fun `recovery transfers the audio and its operation to the same new owner`() = runBlocking {
        val original = storeLeasedAudio("CORE_COMMITTED")

        val claim = requireNotNull(manager.recoveryLease.claimArtifactForRecovery(fixture.context, song, operationId))

        assertTrue(claim.leaseOwnerId != original.leaseId)
        assertEquals(claim.leaseOwnerId, fixture.read(operationId)?.artifactLeaseId)
        assertEquals(claim.leaseOwnerId, fixture.database.managedDownloadArtifactDao()
            .find(original.rootKey, original.stableKey)?.leaseId)
        val afterRestart = manager.recoveryLease.claimArtifactForRecovery(fixture.context, song, operationId)
        assertEquals(claim.leaseOwnerId, afterRestart?.leaseOwnerId)
    }

    @Test
    fun `a running transfer keeps its audio lease when recovery cannot take over the operation`() = runBlocking {
        val original = storeLeasedAudio("RUNNING")

        assertNull(manager.recoveryLease.claimArtifactForRecovery(fixture.context, song, operationId))

        assertEquals(original.leaseId, fixture.read(operationId)?.artifactLeaseId)
        assertEquals(original, fixture.database.managedDownloadArtifactDao().find(original.rootKey, original.stableKey))
    }

    private suspend fun storeLeasedAudio(state: String): ManagedDownloadArtifactEntity {
        fixture.upsert(transfer, state)
        val rootKey = fixture.row(operationId).libraryId
        val file = directory.newFile("recovery.mp3")
        file.writeBytes(ByteArray(64))
        return ManagedDownloadArtifactEntity(
            rootKey = rootKey, stableKey = song.stableKey(), artifactId = "managed:$rootKey:${song.stableKey()}",
            state = "CORE_COMMITTED", leaseId = transfer.artifactLeaseId, audioReference = file.absolutePath,
            audioName = file.name, fileSize = file.length(), updatedAtMs = 1L, needsReconcile = true
        ).also { fixture.database.managedDownloadArtifactDao().upsert(it) }
    }

    @Test
    fun `clearing during sidecar download leaves no enrichment retry`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "CORE_COMMITTED")
        val fence = PersistentDownloadClearFenceStore
        var epoch: Long? = null
        val cancellation = CancellationException("sidecar interrupted")
        val sidecars = mock(AudioDownloadSidecars::class.java) {
            epoch = fence.beginClear()
            throw cancellation
        }
        val enrichment = DownloadEnrichment(
            admission = manager.admission,
            audioSidecars = sidecars,
            commitArtifacts = manager.commitArtifacts,
            corePublicationCoordinator = manager.corePublicationCoordinator,
            corePublicationRecovery = manager.corePublicationRecovery,
            downloadCancellation = manager.downloadCancellation,
            downloadedAudioMetadataStore = manager.downloadedAudioMetadataStore,
            executionState = manager.executionState,
            finalizedPublication = manager.finalizedPublication,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            invalidCoreRecovery = mock(DownloadInvalidCoreRecovery::class.java)
        )
        try {
            val failure = runCatching {
                enrichment.enrichCoreCommittedDownload(
                    context = fixture.context, song = song,
                    storedAudio = StoredEntry("Song.mp3", "/song", "/song", null, 512L, 1L),
                    existingMetadataHint = null, operationId = operationId, artifactLeaseId = null,
                    expectedAttemptId = 71L, traceToken = null, allowMissingTask = true,
                    directoryMutationLeaseOwned = true, admissionTicket = null
                )
            }.exceptionOrNull()

            assertTrue(failure === cancellation)
            val row = fixture.row(operationId)
            assertEquals("ASSETS_ENRICHING", row.state)
            assertNull(row.nextRetryAtMs)
        } finally {
            epoch?.let { fence.abandonUnpersistedRequestIfCurrent(fixture.context, it) }
        }
    }

    @Test
    fun `only the matching song and attempt can resume a retryable commit`() = runBlocking {
        fixture.upsert(request(song, operationId, attemptId = 71L), "RETRYABLE")
        val other = testSong(song.id + 1)
        val original = fixture.row(operationId)

        for ((callbackSong, attempt) in listOf(other to 71L, song to 70L)) {
            val granted = grantCoreCommit(
                fixture.context, callbackSong, callbackSong.stableKey(), operationId, original.state, attempt
            )
            assertFalse(granted)
            assertEquals(original, fixture.row(operationId))
        }

        assertTrue(grantCoreCommit(fixture.context, song, song.stableKey(), operationId, original.state, 71L))
        assertEquals("COMMITTING", fixture.state(operationId))
    }

    @Test
    fun `a finalized operation returns to its host without waiting for a new download to be allowed`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "FINALIZED")
        val keys = setOf(song.stableKey())
        manager.catalogDeletion.beginDownloadedSongDeletion(keys)
        try {
            val result = withTimeout(10_000L) {
                manager.executeDownloadOperation(fixture.context, song, operationId, preparedAttemptId = 71L)
            }

            assertEquals(DownloadExecutionResult.Accepted, result)
            assertEquals("FINALIZED", fixture.row(operationId).state)
            assertNull(manager.taskStore.findTask(song.stableKey()))
        } finally {
            manager.catalogDeletion.endDownloadedSongDeletion(keys)
        }
    }

    @Test
    fun `a new user request cannot reclaim an old lease during active enrichment`() = runBlocking {
        withActiveEnrichment {
            val owner = checkNotNull(fixture.read(operationId))
            val key = song.stableKey()
            val artifact = manager.managedDownloadArtifactCoordinator.prepareMissingArtifacts(
                fixture.context, listOf(song), mapOf(key to owner.artifactLeaseId)
            ).getValue(key).artifact.copy(updatedAtMs = 1L)
            val dao = fixture.database.managedDownloadArtifactDao()
            dao.upsert(artifact)
            val claim = ManagedDownloadArtifactClaim.InFlight(artifact)

            val result = runtimeWiring.downloadTransferAdmission.reclaimOrphanedTransferLeaseIfSafe(
                fixture.context, song, "replacement", "new-lease", claim, userInitiated = true
            )

            assertEquals(claim, result)
            assertEquals(artifact, dao.find(artifact.rootKey, key))
        }
    }

    @Test
    fun `reused active enrichment restores a missing task with its durable attempt`() = runBlocking {
        withActiveEnrichment {
            recover()

            val task = manager.taskStore.findTask(song.stableKey())
            assertEquals(71L, task?.attemptId)
            assertEquals(DownloadStatus.QUEUED, task?.status)
            assertEquals(operationId, task?.progress?.operationId)
            assertEquals(DownloadStage.ASSETS_ENRICHING, task?.progress?.stage)
        }
    }

    @Test
    fun `ordinary download click restores progress while its recovery worker is still pending`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        fixture.rewrite(operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE, bytesWritten = 512L, totalBytes = 1024L) }

        runtimeWiring.downloadUserRequests.scheduleUserDownload(fixture.context, song, skipTrafficRiskPrompt = true)

        withTimeout(5_000L) {
            while (manager.taskStore.findTask(song.stableKey())?.progress == null) delay(10L)
        }
        val task = manager.taskStore.findTask(song.stableKey())
        assertEquals(71L, task?.attemptId)
        assertEquals(DownloadStage.WAITING_RETRY, task?.progress?.stage)
        assertEquals(operationId, task?.progress?.operationId)
        assertEquals(512L, task?.progress?.bytesRead)
        assertEquals(1024L, task?.progress?.totalBytes)
        assertEquals(Long.MAX_VALUE, fixture.row(operationId).nextRetryAtMs)
    }

    @Test
    fun `worker recovery restores a waiting card without consuming a future retry deadline`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "DEGRADED_COMPLETE")
        fixture.rewrite(operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }

        recover()

        val task = manager.taskStore.findTask(song.stableKey())
        assertEquals(71L, task?.attemptId)
        assertEquals(DownloadStage.WAITING_RETRY, task?.progress?.stage)
        assertEquals(Long.MAX_VALUE, fixture.row(operationId).nextRetryAtMs)
        assertEquals(0, fixture.row(operationId).retryCount)
    }

    @Test
    fun `enrichment ending during task restoration publishes its latest retry wait`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        manager.assetEnrichmentCoordinator.enqueue(operationId) {
            entered.complete(Unit)
            release.await()
        }
        entered.await()
        try {
            val settlingContext = onNetworkRead {
                release.complete(Unit)
                runBlocking {
                    assertTrue(manager.assetEnrichmentCoordinator.awaitCompletion(setOf(operationId), 5_000L))
                    fixture.rewrite(operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }
                }
            }

            runtimeWiring.downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(settlingContext, requireNotNull(fixture.read(operationId)),
                requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

            assertEquals(DownloadStage.WAITING_RETRY,
                manager.taskStore.findTask(song.stableKey())?.progress?.stage)
            assertEquals(DownloadStatus.WAITING_NETWORK,
                manager.taskStore.findTask(song.stableKey())?.status)
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `a retry taking over after network approval keeps its own artifact lease`() = runBlocking {
        val replacement = transfer.copy(attemptId = 72L, artifactLeaseId = "retry-lease")
        fixture.upsert(transfer, "CORE_COMMITTED")
        val cancellation = mock(AudioDownloadCancellation::class.java)
        // 网络检查通过后解除暂停，此时新请求接管同一条记录
        org.mockito.Mockito.doAnswer {
            runBlocking {
                fixture.operationDao.delete(operationId)
                fixture.upsert(replacement, "CORE_COMMITTED")
            }
            null
        }.`when`(cancellation).clearOperationPauseForExecutionHost(operationId)
        val recovery = DownloadRuntimeTestSupport().postCoreRecovery(cancellation = cancellation)
        val startup = manager.startupRecoveryState.startupArtifactRecovery
        check(startup.tryBegin())
        try {
            val settled = recovery.recoverPostCoreDownloadOperation(
                fixture.context.withValidatedNetwork(NetworkCapabilities.TRANSPORT_WIFI),
                song, operationId, 71L, manager.downloadAdmissionGate.ticket()
            )

            assertFalse(settled)
            val current = requireNotNull(fixture.read(operationId))
            assertEquals(72L, current.attemptId)
            assertEquals(replacement.artifactLeaseId, current.artifactLeaseId)
            assertTrue(fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).isEmpty())
        } finally {
            startup.finish()
        }
    }

    @Test
    fun `replaced durable attempt cannot acquire a recovery artifact lease`() = runBlocking {
        val original = request(song, operationId = operationId, attemptId = 71L, userInitiated = false)
        fixture.upsert(original, "CORE_COMMITTED")
        val connectivity = wifiConnection()
        var networkReads = 0
        val replacingContext = onNetworkRead(connectivity) {
            // 每次网络快照读取两次系统服务，第三次已越过恢复任务的二次身份检查
            if (++networkReads == 3) {
                runBlocking { fixture.upsert(original.copy(attemptId = 72L), "CORE_COMMITTED") }
            }
        }

        manager.recoverPostCoreDownloadOperation(replacingContext, song, operationId, 71L,
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

        assertEquals(72L, fixture.read(operationId)?.attemptId)
        assertEquals(original.artifactLeaseId, fixture.read(operationId)?.artifactLeaseId)
        assertTrue(fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).isEmpty())
    }

    @Test
    fun `legacy post core operation persists its restored progress attempt`() = runBlocking {
        withActiveEnrichment(attemptId = null) {
            manager.recoverPostCoreDownloadOperation(fixture.context, song, operationId, null,
                requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

            val attemptId = requireNotNull(manager.taskStore.findTask(song.stableKey())).attemptId
            assertTrue(attemptId > 0L)
            assertEquals(attemptId, fixture.read(operationId)?.attemptId)
        }
    }

    @Test
    fun `explicit retry binds an unbound legacy operation to its failed task attempt`() = runBlocking {
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        withActiveEnrichment(attemptId = null) {
            runtimeWiring.downloadUserRequests.scheduleUserDownload(fixture.context, song, skipTrafficRiskPrompt = true,
                replacingAttemptId = 71L, manualRetry = true)

            withTimeout(5_000L) {
                while (manager.taskStore.findTask(song.stableKey())?.progress == null) delay(10L)
            }
            val task = manager.taskStore.findTask(song.stableKey())
            assertEquals(71L, task?.attemptId)
            assertEquals(operationId, task?.progress?.operationId)
            assertEquals(71L, fixture.read(operationId)?.attemptId)
        }
    }

    @Test
    fun `automatic legacy recovery cannot adopt an unbound failed task without ownership evidence`() = runBlocking {
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val task = manager.taskStore.findTask(song.stableKey())
        withActiveEnrichment(attemptId = null) {
            manager.recoverPostCoreDownloadOperation(fixture.context, song, operationId, null,
                requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

            assertEquals(task, manager.taskStore.findTask(song.stableKey()))
            assertNull(fixture.read(operationId)?.attemptId)
        }
    }

    @Test
    fun `durably settled recovery removes its matching restored task`() {
        manager.taskStore.ensureDownloadTasks(listOf(song),
            durableAttemptIds = mapOf(song.stableKey() to 71L))

        assertEquals(71L, runtimeWiring.downloadPostCoreOperationRecovery.settleAndRemoveRecoveredTask(song.stableKey(), 71L, promoteStatus = true))
        assertNull(manager.taskStore.findTask(song.stableKey()))
    }

    @Test
    fun `durably settled old recovery preserves a newer task`() {
        manager.taskStore.ensureDownloadTasks(listOf(song),
            durableAttemptIds = mapOf(song.stableKey() to 72L))
        val newer = manager.taskStore.findTask(song.stableKey())

        assertNull(runtimeWiring.downloadPostCoreOperationRecovery.settleAndRemoveRecoveredTask(song.stableKey(), 71L, promoteStatus = true))
        assertEquals(newer, manager.taskStore.findTask(song.stableKey()))
    }

    @Test
    fun `old post core recovery cannot replace a newer failed task`() = runBlocking {
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 72L))
        val newer = manager.taskStore.findTask(song.stableKey())
        withActiveEnrichment {
            recover()
            assertEquals(newer, manager.taskStore.findTask(song.stableKey()))
        }
    }

    @Test
    fun `cancellation during post core task restoration cannot recreate the removed task`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val cancellingContext = onNetworkRead {
            manager.downloadCancellation.markCancelled(song.stableKey())
            manager.taskStore.removeDownloadTask(song.stableKey(), 71L)
        }

        runtimeWiring.downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(cancellingContext, requireNotNull(fixture.read(operationId)),
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

        assertNull(manager.taskStore.findTask(song.stableKey()))
    }

    @Test
    fun `replacement during post core task restoration keeps the newer failed attempt`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val replacingContext = onNetworkRead {
            manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
                durableAttemptIds = mapOf(song.stableKey() to 72L))
        }

        runtimeWiring.downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(replacingContext, requireNotNull(fixture.read(operationId)),
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

        val task = manager.taskStore.findTask(song.stableKey())
        assertEquals(72L, task?.attemptId)
        assertEquals(DownloadStatus.FAILED, task?.status)
        assertNull(task?.progress)
    }

    @Test
    fun `completion during post core task restoration preserves the completed task`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val finalizingContext = onNetworkRead {
            runBlocking { fixture.rewrite(operationId) { it.copy(state = "FINALIZED") } }
            manager.taskStore.updateTaskStatus(song.stableKey(), DownloadStatus.COMPLETED, 71L)
        }

        runtimeWiring.downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(finalizingContext, requireNotNull(fixture.read(operationId)),
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

        assertEquals(DownloadStatus.COMPLETED, manager.taskStore.findTask(song.stableKey())?.status)
        assertEquals("FINALIZED", fixture.row(operationId).state)
    }

    @Test
    fun `completion during post core task restoration cannot recreate an already removed task`() = runBlocking {
        fixture.upsert(request(song, operationId = operationId, attemptId = 71L), "ASSETS_ENRICHING")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val finalizingContext = onNetworkRead {
            runBlocking { fixture.rewrite(operationId) { it.copy(state = "FINALIZED") } }
            manager.taskStore.removeDownloadTask(song.stableKey(), 71L)
        }

        runtimeWiring.downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(finalizingContext, requireNotNull(fixture.read(operationId)),
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))

        assertNull(manager.taskStore.findTask(song.stableKey()))
        assertEquals("FINALIZED", fixture.row(operationId).state)
    }

    @Test
    fun `post core recovery does not revive a cancelled task`() = runBlocking {
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.CANCELLED,
            durableAttemptIds = mapOf(song.stableKey() to 71L))
        val cancelled = manager.taskStore.findTask(song.stableKey())
        withActiveEnrichment {
            recover()
            assertEquals(cancelled, manager.taskStore.findTask(song.stableKey()))
        }
    }

    @Test
    fun `stopped post core operation cannot recreate its missing task`() = runBlocking {
        withActiveEnrichment {
            fixture.rewrite(operationId) { it.copy(stopRequestedByUser = true) }
            recover()
            assertNull(manager.taskStore.findTask(song.stableKey()))
        }
    }

    private suspend fun withActiveEnrichment(attemptId: Long? = 71L, block: suspend () -> Unit) {
        fixture.upsert(request(song, operationId = operationId, attemptId = attemptId), "ASSETS_ENRICHING")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        manager.assetEnrichmentCoordinator.enqueue(operationId) {
            entered.complete(Unit)
            release.await()
        }
        entered.await()
        try {
            block()
        } finally {
            release.complete(Unit)
            manager.assetEnrichmentCoordinator.awaitCompletion(setOf(operationId), 5_000L)
        }
    }

    private suspend fun recover() {
        manager.recoverPostCoreDownloadOperation(fixture.context, song, operationId, 71L,
            requireNotNull(manager.downloadAdmissionGate.openTicketOrNull()))
    }

    private fun onNetworkRead(
        connectivity: ConnectivityManager? = null,
        action: () -> Unit
    ): Context = object : ContextWrapper(fixture.context) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? {
            if (name != CONNECTIVITY_SERVICE) return super.getSystemService(name)
            action()
            return connectivity
        }
    }
}
