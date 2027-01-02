package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Environment
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import androidx.work.workDataOf
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.PreparedConfirmedDownload
import moe.ouom.neriplayer.core.download.TestBackgroundWork
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.execution.worker.DownloadStorageRecoveryWorker
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadConfirmedTransfer
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferPreparation
import moe.ouom.neriplayer.core.download.manager.runtime.captureNetworkPolicyBatchIdentities
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AutomaticDownloadQueueTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val fixture = DownloadExecutionRoomFixture()
    private val manager = GlobalDownloadManager
    private val sources = mock(DownloadSourceServices::class.java)
    private val capabilities = mock(NetworkCapabilities::class.java)
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private lateinit var backgroundWork: TestBackgroundWork
    private var onNetworkCheck: () -> Unit = {}
    private lateinit var context: Context
    private val transfers by lazy { ConfirmedDownloadTestSupport(context) }

    @Before
    fun prepareFixture() {
        backgroundWork = TestBackgroundWork()
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        val connectivity = mobileConnectivity()
        val files = directory.newFolder("files")
        val external = directory.newFolder("external")
        context = object : ContextWrapper(fixture.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getExternalFilesDir(type: String?): File = external
            override fun getSystemService(name: String): Any? =
                if (name == CONNECTIVITY_SERVICE) connectivity.also { onNetworkCheck() } else super.getSystemService(name)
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
            val tasks = manager.taskStore.currentTasks().associate { it.song.stableKey() to it.attemptId }
            manager.taskStore.removeDownloadTasks(tasks)
            tasks.keys.forEach(manager.executionState::dropArtifactLeaseForTest)
            AudioDownloadManager.operationRegistry.removeNetworkPolicyPaused(tasks.keys)
        } finally {
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    @Test
    fun `an obsolete attempt cannot acquire a download lease`() = runBlocking {
        val song = testSong(92_050L)
        transfers.withAttempt(song) { generation, attempt ->
            val prepared = transfers.wiring.downloadOperationPreparation.prepareConfirmedDownload(
                context, song, generation, attempt + 1L, null, "stale-lease",
                checkNotNull(manager.downloadAdmissionGate.openTicketOrNull())
            )

            assertNull(prepared)
            assertTrue(fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).isEmpty())
            assertEquals(attempt, manager.taskStore.findTask(song.stableKey())?.attemptId)
        }
    }

    @Test
    fun `a request superseded during network admission never starts transfer progress`() = runBlocking {
        val song = testSong(92_051L)
        val presentation = mock(DownloadBatchPresentation::class.java)
        transfers.withAttempt(song) { generation, attempt ->
            onNetworkCheck = { manager.requestGenerationTracker.invalidate(setOf(song.stableKey())) }

            runConfirmedTransfer(song, generation, attempt, presentation)

            assertNull(manager.taskStore.findTask(song.stableKey()))
            verifyNoInteractions(presentation)
        }
    }

    @Test
    fun `a request superseded after registration cannot finalize missing audio`() = runBlocking {
        val song = testSong(92_052L)
        val presentation = mock(DownloadBatchPresentation::class.java)
        transfers.withAttempt(song) { generation, attempt ->
            doAnswer {
                manager.requestGenerationTracker.invalidate(setOf(song.stableKey()))
                null
            }.`when`(presentation).clearInitialBatchDownloadPresentationOnTransferStart(song.stableKey(), attempt, null)

            runConfirmedTransfer(song, generation, attempt, presentation)

            verify(presentation).clearInitialBatchDownloadPresentationOnTransferStart(song.stableKey(), attempt, null)
            assertNull(manager.taskStore.findTask(song.stableKey()))
        }
    }

    private suspend fun runConfirmedTransfer(
        song: SongItem, generation: Long, attempt: Long, presentation: DownloadBatchPresentation
    ) {
        val finalization = mock(DownloadFinalization::class.java)
        val audio = mock(AudioDownloadSongExecution::class.java)
        val transfer = DownloadConfirmedTransfer(
            manager.admission, presentation, manager.catalogArtifacts, manager.downloadAdmissionGate,
            manager.downloadCancellation, manager.downloadRuntime, finalization, manager.progressCheckpoints,
            manager.progressController, manager.requestGenerationTracker, manager.taskStore, AudioDownloadManager.progressStore,
            audio, transfers.wiring.downloadOperationPreparation, transfers.wiring.downloadOperationSettlement,
            transfers.wiring.downloadTransferPreparation
        )
        transfer.startDownloadConfirmed(
            context, song, cleanupBeforeStart = false, requestGeneration = generation,
            deferForNetworkPolicy = false, preparedAttemptId = attempt
        )
        verifyNoInteractions(audio, finalization)
    }

    @Test
    fun `a missing finalization candidate keeps the task for recovery without a fresh transfer`() = runBlocking {
        val song = testSong(92_053L)
        val lookup = mock(DownloadBatchFinalizationLookup::class.java)
        val preparation = DownloadTransferPreparation(
            manager.batchRequests, manager.catalogArtifacts, manager.catalogPublication, manager.commitArtifacts,
            manager.downloadAdmissionGate, manager.downloadCancellation, manager.downloadRuntime,
            manager.downloadedAudioMetadataStore, manager.executionState, manager.finalization,
            manager.requestGenerationTracker, manager.taskStore, AudioDownloadManager.operationRegistry,
            transfers.wiring.downloadExistingAudio, transfers.dependencies.downloadTaskPresentationUpdates,
            lookup, transfers.dependencies.downloadOptimisticCatalogEntry, transfers.wiring.downloadTransferAdmission,
            transfers.wiring.downloadNetworkPolicy
        )

        assertNull(settleBeforeTransfer(song, recover = true, preparation = preparation))

        verify(lookup).findPendingAudioForFinalization(context, song, null, null, null)
        assertEquals(DownloadStatus.QUEUED, manager.taskStore.findTask(song.stableKey())?.status)
    }

    @Test
    fun `a local song leaves the queue without requesting a transfer`() = runBlocking {
        val song = testSong(92_054L).copy(localFilePath = "/storage/emulated/0/Music/local.mp3")

        assertNull(settleBeforeTransfer(song))

        assertNull(manager.taskStore.findTask(song.stableKey()))
    }

    @Test
    fun `a fast catalog hit finalizes the cached file without requesting a transfer`() = runBlocking {
        val song = testSong(92_055L)
        val root = ManagedDownloadRootResolver.defaultRootDirectory(context).apply { mkdirs() }
        val file = File(root, "cached.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val cached = DownloadedSong(
            song.id, song.name, song.artist, song.album, file.absolutePath, file.length(), 1L, stableKey = song.stableKey()
        )
        transfers.catalog.updateIndex(manager.buildDownloadedSongCatalogIndex(listOf(cached)))

        assertNull(settleBeforeTransfer(song))

        val artifact = fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).single()
        assertEquals("FINALIZED", artifact.state)
        assertEquals(file.absolutePath, artifact.audioReference)
        assertNull(manager.taskStore.findTask(song.stableKey()))
    }

    private suspend fun settleBeforeTransfer(
        song: SongItem,
        recover: Boolean = false,
        preparation: DownloadTransferPreparation = transfers.wiring.downloadTransferPreparation
    ): Boolean? =
        transfers.withAttempt(song) { generation, attempt ->
            val prepared = PreparedConfirmedDownload(
                artifactClaim = null, requiresFinalizationRecovery = recover, acquiredLeaseId = null,
                attemptId = attempt, userInitiated = false, isBatchOperation = false, requiresFreshTransfer = false
            )
            manager.downloadRuntime.withSongExecutionLock(song.stableKey(), releasable = true) {
                preparation.settleBeforeConfirmedTransfer(
                    context, song, song.stableKey(), null, generation, prepared, null,
                    cleanupBeforeStart = false, lock = this
                )
            }
        }

    @Test
    fun `wifi starts fetching the queued song`() = runBlocking {
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(false)

        withTimeout(10_000L) {
            AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_000L)))
            while (!fetching()) delay(20.milliseconds)
        }
    }

    @Test
    fun `mobile data keeps the songs queued for wifi without asking`() = runBlocking {
        val songs = listOf(testSong(92_001L), testSong(92_002L))

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, songs)) }
        delay(500.milliseconds)

        val operations = fixture.operationDao.findAll()
        assertEquals(songs.map { it.stableKey() }.toSet(), operations.map { it.stableKey }.toSet())
        assertEquals(setOf("QUEUED"), operations.map { it.state }.toSet())
        assertEquals(setOf(null), operations.map { it.batchId }.toSet())
        operations.forEach { operation ->
            val request = DownloadExecutionRoomStore.read(context, operation.operationId)
            assertEquals(false, request?.userInitiated)
            assertEquals(true, request?.requiresWifiNetwork)
        }
        assertEquals(
            songs.associate { it.stableKey() to DownloadStatus.WAITING_NETWORK },
            manager.taskStore.currentTasks().associate { it.song.stableKey() to it.status }
        )
        assertNull(manager.networkPolicy.currentInterruptionRequest)
        assertFalse("nothing is fetched", fetching())
    }

    @Test
    fun `existing favorites chosen on mobile data also wait for wifi`() = runBlocking {
        val song = testSong(92_005L)

        withTimeout(10_000L) {
            downloadExistingFavorites(context, listOf(song))
            while (fixture.operationDao.findAll().isEmpty()) delay(20.milliseconds)
        }
        delay(300.milliseconds)

        val operation = fixture.operationDao.findAll().single()
        assertEquals("QUEUED", operation.state)
        assertEquals(true, DownloadExecutionRoomStore.read(context, operation.operationId)?.requiresWifiNetwork)
        assertFalse("nothing is fetched", fetching())
    }

    @Test
    fun `existing favorites chosen on wifi are all listed and never ask for mobile data`() = runBlocking {
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(false)
        val songs = (0L until 12L).map { testSong(92_030L + it) }

        withTimeout(10_000L) {
            downloadExistingFavorites(context, songs)
            while (!fetching()) delay(20.milliseconds)
        }

        assertEquals(
            songs.map { it.stableKey() }.toSet(),
            manager.taskStore.currentTasks().map { it.song.stableKey() }.toSet()
        )
        fixture.operationDao.findAll().forEach { operation ->
            assertNull(operation.batchId)
            assertEquals(true, DownloadExecutionRoomStore.read(context, operation.operationId)?.wifiOnly)
        }
        assertNull(manager.networkPolicy.currentInterruptionRequest)
    }

    @Test
    fun `a reused download is listed under the attempt it was saved with`() = runBlocking {
        val song = testSong(92_045L)
        val interrupted = request(song, attemptId = 900_000L, userInitiated = false)
        fixture.upsert(interrupted, WAITING_STORAGE_MUTATION_OPERATION_STATE)

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }

        assertEquals("QUEUED", fixture.state(interrupted.operationId))
        assertEquals(900_000L, DownloadExecutionRoomStore.read(context, interrupted.operationId)?.attemptId)
        assertEquals(900_000L, manager.taskStore.findTask(song.stableKey())?.attemptId)
    }

    @Test
    fun `songs shown as waiting start once wifi is back`() = runBlocking {
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_008L)))) }
        assertFalse("nothing is fetched", fetching())
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(false)

        wakeUntilFetching(reason = "test_wifi_restored")
    }

    @Test
    fun `a stopped download that was allowed on mobile data comes back wifi only`() = runBlocking {
        val song = testSong(92_006L)
        val stopped = request(song, requiresWifiNetwork = false)
        fixture.upsert(stopped, "QUEUED")
        fixture.rewrite(stopped.operationId) { it.copy(state = "STOPPED", stopRequestedByUser = true) }

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }

        val operation = fixture.operationDao.findAll().single { it.stableKey == song.stableKey() && !it.stopRequestedByUser }
        val requeued = DownloadExecutionRoomStore.read(context, operation.operationId)
        assertEquals(true, requeued?.requiresWifiNetwork)
        assertEquals(true, requeued?.wifiOnly)
    }

    @Test
    fun `mobile data allowed for other downloads is not spent on automatic ones`() = runBlocking {
        val song = testSong(92_012L)
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }
        val operationId = fixture.operationDao.findAll().single().operationId
        manager.networkPolicy.overrideMobileDataAllowedForTest(true)

        try {
            manager.scheduling.wakeDownloadExecutionPump(context, reason = "test_manual_download")
            delay(500.milliseconds)
            assertEquals("QUEUED", fixture.state(operationId))

            // WIFI 在选中之后才断开时，由执行入口拦下
            DownloadExecutionRoomStore.updateState(context, operationId, "RUNNING")
            assertEquals(
                DownloadExecutionResult.NetworkPolicyWaiting,
                withTimeout(10_000L) { manager.executeDownloadOperation(context, song, operationId) }
            )
            assertTrue(manager.networkPolicy.mobileDataOverrideAllowed)
            assertNull(manager.networkPolicy.currentInterruptionRequest)
            assertFalse("nothing is fetched", fetching())
        } finally {
            manager.networkPolicy.overrideMobileDataAllowedForTest(false)
        }
    }

    @Test
    fun `waiting automatic songs do not hold up a download the user starts on mobile data`() = runBlocking {
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_016L)))) }
        val automatic = fixture.operationDao.findAll().single().operationId
        val own = request(testSong(92_017L), requiresWifiNetwork = false)
        fixture.upsert(own, "QUEUED", queueOrder = 100)

        wakeUntilFetching(reason = "test_manual_download")

        assertEquals("QUEUED", fixture.state(automatic))
    }

    @Test
    fun `automatic songs wait while the phone is short of space and do not hold up the user's own download`() = runBlocking {
        connectWifi()
        reportFreeSpace(gigabytes = 31)
        val song = testSong(92_060L)
        withTimeout(10_000L) {
            assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song)))
            AutomaticDownloadSpace.heldSongKeys.first { it == setOf(song.stableKey()) }
        }
        val automatic = fixture.operationDao.findAll().single().operationId
        assertEquals("QUEUED", fixture.state(automatic))
        assertFalse("nothing is fetched", fetching())

        fixture.upsert(request(testSong(92_061L), requiresWifiNetwork = false), "QUEUED", queueOrder = 100)
        wakeUntilFetching(reason = "test_manual_download")
        assertEquals("QUEUED", fixture.state(automatic))
    }

    @Test
    fun `automatic songs continue once there is enough space again`() = runBlocking {
        connectWifi()
        reportFreeSpace(gigabytes = 31)
        withTimeout(10_000L) {
            assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_062L))))
            AutomaticDownloadSpace.heldSongKeys.first { it.isNotEmpty() }
        }

        reportFreeSpace(gigabytes = 32)
        wakeUntilFetching(reason = "test_space_freed")

        assertEquals(emptySet<String>(), AutomaticDownloadSpace.heldSongKeys.value)
    }

    @Test
    fun `a song the user starts no longer counts as waiting for space`() = runBlocking<Unit> {
        connectWifi()
        reportFreeSpace(gigabytes = 31)
        val song = testSong(92_064L)
        withTimeout(10_000L) {
            assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song)))
            AutomaticDownloadSpace.heldSongKeys.first { it.isNotEmpty() }
        }

        val operation = fixture.operationDao.findAll().single().operationId
        assertNotNull(DownloadExecutionRoomStore.promoteUserInitiatedOperation(context, operation, song.stableKey(), fixture.database))
        wakeUntilFetching(reason = "test_taken_over")

        withTimeout(10_000L) { AutomaticDownloadSpace.heldSongKeys.first { it.isEmpty() } }
    }

    @Test
    fun `the space check wakes the queue only after space was freed`() = runBlocking {
        reportFreeSpace(gigabytes = 31)
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_063L)))) }

        assertEquals(ListenableWorker.Result.retry() to 0, checkSpace())
        reportFreeSpace(gigabytes = 32)
        assertEquals(ListenableWorker.Result.success() to 1, checkSpace())
    }

    @Test
    fun `a song that left its batch does not ask again about mobile data the batch already has`() = runBlocking {
        val song = testSong(92_018L)
        val other = testSong(92_019L)
        val batch = fixture.createBatch(listOf(song, other), networkGeneration = 0L)
        val stopped = fixture.enqueueBatchMembers(batch, listOf(song, other)).first()
        DownloadExecutionRoomStore.allowBatchesMobileData(
            context, listOf(batch), expectedNetworkGeneration = 0L, networkGeneration = 0L
        )
        fixture.rewrite(stopped.operationId) { it.copy(state = "STOPPED", stopRequestedByUser = true) }
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }

        assertEquals(1, captureNetworkPolicyBatchIdentities(context, listOf(other.stableKey())).size)
        assertTrue(captureNetworkPolicyBatchIdentities(context, listOf(song.stableKey())).isEmpty())
        try {
            manager.requestPendingDownloadRecoveryDecisionIfNeeded(context, reason = "test_reopen")
            delay(500.milliseconds)
            assertNull(manager.networkPolicy.currentInterruptionRequest)
        } finally {
            manager.networkPolicy.dismissInterruptionRequest()
        }
    }

    @Test
    fun `reopening the app on mobile data only asks about downloads the user started`() = runBlocking {
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(testSong(92_013L)))) }

        try {
            manager.requestPendingDownloadRecoveryDecisionIfNeeded(context, reason = "test_reopen")
            delay(500.milliseconds)
            assertNull(manager.networkPolicy.currentInterruptionRequest)

            fixture.upsert(request(testSong(92_014L)), "QUEUED")
            withTimeout(10_000L) {
                manager.requestPendingDownloadRecoveryDecisionIfNeeded(context, reason = "test_reopen_again")
                while (manager.networkPolicy.currentInterruptionRequest == null) delay(20.milliseconds)
            }
            assertEquals(1, manager.networkPolicy.currentInterruptionRequest?.taskCount)
        } finally {
            manager.networkPolicy.dismissInterruptionRequest()
        }
    }

    @Test
    fun `an automatic song the user downloads by hand stays the user's download`() = runBlocking {
        val song = testSong(92_015L)
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }
        val operationId = fixture.operationDao.findAll().single().operationId
        assertEquals(true, fixture.read(operationId)?.wifiOnly)

        withTimeout(10_000L) {
            manager.admission.stageAndPromotePendingDownloadQueue(context, listOf(song), userInitiated = true)
            assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song)))
        }

        val request = fixture.read(fixture.operationDao.findAll().single().operationId)
        assertEquals(true, request?.userInitiated)
        assertEquals(false, request?.wifiOnly)
        // 用户是在流量下点的，不能再被自动下载留下的 WIFI 限制拦住
        assertEquals(false, request?.requiresWifiNetwork)
    }

    @Test
    fun `songs chosen on wifi keep waiting for wifi when mobile data comes up before they are saved`() = runBlocking {
        val single = testSong(92_020L)
        val inBatch = testSong(92_021L)
        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(single, inBatch))) }
        val requests = fixture.operationDao.findAll().mapNotNull { fixture.read(it.operationId) }
        val ticket = manager.admission.awaitDownloadAdmissionTicketForStableKeys(context, listOf(inBatch.stableKey()))
        val audio = buildAudioDownloadCollaborators()
        val wiring = GlobalDownloadManagerRuntimeWiring(
            audio, DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog))
        )

        try {
            withTimeout(10_000L) {
                manager.admission.stageAndPromotePendingDownloadQueue(
                    context, listOf(single), userInitiated = true, requiresWifiNetworkOverride = true
                )
                wiring.downloadBatchHostScheduling.resumeOwnedBatchDownloadRequests(
                    context = context,
                    requests = requests.filter { it.song.stableKey() == inBatch.stableKey() },
                    admissionTicket = ticket,
                    userInitiated = true,
                    requiresWifiNetwork = true
                )
            }

            assertEquals(2, requests.size)
            requests.map { checkNotNull(fixture.read(it.operationId)) }.forEach { request ->
                assertEquals(true, request.userInitiated)
                assertEquals(false, request.wifiOnly)
                assertEquals(true, request.requiresWifiNetwork)
            }
            assertFalse("nothing is fetched", fetching())
        } finally {
            manager.networkPolicy.dismissInterruptionRequest()
        }
    }

    @Test
    fun `a stopped song does not bring back the mobile data its batch was allowed`() = runBlocking {
        val song = testSong(92_009L)
        val other = testSong(92_010L)
        val batch = fixture.createBatch(listOf(song, other), networkGeneration = 0L)
        val stopped = fixture.enqueueBatchMembers(batch, listOf(song, other)).first()
        DownloadExecutionRoomStore.allowBatchesMobileData(
            context, listOf(batch), expectedNetworkGeneration = 0L, networkGeneration = 0L
        )
        assertEquals(false, fixture.read(stopped.operationId)?.requiresWifiNetwork)
        fixture.rewrite(stopped.operationId) { it.copy(state = "STOPPED", stopRequestedByUser = true) }

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }

        val requeued = fixture.operationDao.findAll().single { it.stableKey == song.stableKey() && !it.stopRequestedByUser }
        // 执行器之后还会改写载荷，限制必须留得住
        fixture.upsert(checkNotNull(fixture.read(requeued.operationId)), requeued.state)
        assertEquals(true, fixture.read(requeued.operationId)?.requiresWifiNetwork)
        assertEquals(false, fixture.read("op-${other.id}")?.requiresWifiNetwork)

        fixture.rewrite(requeued.operationId) { it.copy(state = "CORE_COMMITTED") }
        assertTrue(DownloadExecutionRoomStore.isArtifactRecoveryAllowed(context, requeued.operationId))
        DownloadExecutionRoomStore.updateState(context, requeued.operationId, "COMPLETED")
        assertEquals(DownloadBatchMemberTerminal.COMPLETED, fixture.member(batch, song).terminalBits)
    }

    @Test
    fun `a cancelled submission still starts what it queued`() = runBlocking {
        val song = testSong(92_011L)
        val submission = launch(Dispatchers.Default) { AutomaticDownloadQueue.enqueue(context, listOf(song)) }
        withTimeout(10_000L) {
            while (fixture.operationDao.findAll().isEmpty()) delay(1.milliseconds)
            submission.cancelAndJoin()
        }

        assertEquals("QUEUED", fixture.operationDao.findAll().single().state)
        assertEquals(DownloadStatus.WAITING_NETWORK, manager.taskStore.findTask(song.stableKey())?.status)
    }

    @Test
    fun `songs whose submission was cleared before it was saved are not submitted again`() = runBlocking {
        val song = testSong(92_046L)
        manager.downloadedSongDeletes.beginDeletion(song.stableKey())
        val submission = async(start = CoroutineStart.UNDISPATCHED) { AutomaticDownloadQueue.enqueue(context, listOf(song)) }
        clearAllTasks()
        manager.downloadedSongDeletes.endDeletion(song.stableKey())

        assertTrue(withTimeout(10_000L) { submission.await() })
        assertEquals(emptyList<String>(), fixture.operationDao.findAll().map { it.stableKey })
    }

    @Test
    fun `tasks cleared right after they were saved are not listed again`() = runBlocking {
        val song = testSong(92_047L)
        var cleared = false
        onNetworkCheck = {
            if (!cleared && runBlocking { fixture.operationDao.findAll() }.any { it.state == "QUEUED" }) {
                cleared = true
                clearAllTasks()
            }
        }

        assertTrue(withTimeout(10_000L) { AutomaticDownloadQueue.enqueue(context, listOf(song)) })

        assertTrue(cleared)
        assertNull(manager.taskStore.findTask(song.stableKey()))
    }

    @Test
    fun `a download the user already started on mobile data is left alone`() = runBlocking {
        val song = testSong(92_007L)
        val started = request(song, requiresWifiNetwork = false)
        fixture.upsert(started, "QUEUED")

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }

        val operation = fixture.operationDao.findAll().single()
        assertEquals(started.operationId, operation.operationId)
        assertTrue(manager.taskStore.currentTasks().none { it.song.stableKey() == song.stableKey() })
        assertEquals(false, DownloadExecutionRoomStore.read(context, operation.operationId)?.requiresWifiNetwork)
    }

    @Test
    fun `asking twice keeps one queued operation and local files are skipped`() = runBlocking {
        val song = testSong(92_003L)
        val localFile = testSong(92_004L).copy(localFilePath = "/storage/emulated/0/Music/a.mp3")

        withTimeout(10_000L) {
            AutomaticDownloadQueue.enqueue(context, listOf(song, localFile))
            AutomaticDownloadQueue.enqueue(context, listOf(song))
            AutomaticDownloadQueue.enqueue(context, listOf(localFile))
        }

        assertEquals(listOf(song.stableKey()), fixture.operationDao.findAll().map { it.stableKey })
    }

    @Test
    fun `cancelling every download while a mod is thinking ends the submission`() = runBlocking {
        val song = testSong(92_016L)
        val gate = SlowGate()
        `when`(sources.modGate).thenReturn(gate)
        val submission = async(Dispatchers.Default) { AutomaticDownloadQueue.enqueue(context, listOf(song)) }
        withTimeout(10_000L) {
            gate.asked.await()
            val admission = manager.downloadAdmissionGate
            admission.runClear(admission.beginClear()) {}
            gate.answer.complete(true)
            assertTrue("handled, so the caller does not try again", submission.await())
        }
        assertEquals(emptyList<String>(), fixture.operationDao.findAll().map { it.stableKey })

        withTimeout(10_000L) { assertTrue(AutomaticDownloadQueue.enqueue(context, listOf(song))) }
        assertEquals("a later one counts", listOf(song.stableKey()), fixture.operationDao.findAll().map { it.stableKey })
    }

    private class SlowGate : ModGate {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Boolean>()
        override val asksBeforePlay = false
        override val asksBeforeDownload = true
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem): Boolean {
            asked.complete(Unit)
            return answer.await()
        }

        override fun downloaded(song: SongItem) = Unit
    }

    /** 排队前会先问有没有模组要过问，那一次不算开始下载 */
    private fun fetching(): Boolean = mockingDetails(sources).invocations.any { it.method.name != "getModGate" }

    /** 上一轮调度还没收尾时，漏掉的唤醒由系统的后台任务补上；测试里没有它，所以没开始就再唤醒一次 */
    private suspend fun wakeUntilFetching(reason: String) = withTimeout(10_000L) {
        while (!fetching()) {
            manager.scheduling.wakeDownloadExecutionPump(context, reason = reason)
            delay(20.milliseconds)
        }
    }

    private fun connectWifi() {
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(false)
    }

    private fun reportFreeSpace(gigabytes: Int) {
        val blocks = gigabytes * ((1 shl 30) / ShadowStatFs.BLOCK_SIZE)
        ShadowStatFs.registerStats(Environment.getDataDirectory().path, 2 * blocks, blocks, blocks)
    }

    /** 跑一次空间检查，返回结果和它登记了几次下载 */
    private suspend fun checkSpace(): Pair<ListenableWorker.Result, Int> {
        val coordinator = DownloadStorageRecoveryWorker.scheduleCoordinator
        coordinator.invalidate()
        val generation = checkNotNull(coordinator.request())
        assertTrue(coordinator.markWorkEnqueueStarted(generation))
        val params = mock(WorkerParameters::class.java)
        `when`(params.inputData).thenReturn(workDataOf("storage_recovery_generation" to generation))
        var pumps = 0
        val work = mock(WorkManagerImpl::class.java) { call ->
            if (call.method.name == "enqueueUniqueWork" && call.arguments.first() == ForegroundDownloadWorker.PUMP_WORK_NAME) pumps++
            RETURNS_DEEP_STUBS.answer(call)
        }
        val previous = if (WorkManager.isInitialized()) WorkManagerImpl.getInstance(context) else null
        WorkManagerImpl.setDelegate(work)
        return try {
            withTimeout(10_000L) { DownloadStorageRecoveryWorker(context, params).doWork() } to pumps
        } finally {
            ForegroundDownloadWorker.cancelAllOwned(context)
            WorkManagerImpl.setDelegate(previous)
            coordinator.invalidate()
        }
    }

    /** 清空开始时只作废旧票据，不等正在进行的提交 */
    private fun clearAllTasks() {
        val gate = manager.downloadAdmissionGate
        gate.releaseFailedClear(gate.beginClear())
    }

    private fun managerJobs(): Set<Job> = checkNotNull(manager.scope.coroutineContext[Job]).children.toSet()

    private fun mobileConnectivity(): ConnectivityManager {
        val network = mock(Network::class.java)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        return mock(ConnectivityManager::class.java).also { connectivity ->
            `when`(connectivity.activeNetwork).thenReturn(network)
            `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        }
    }
}
