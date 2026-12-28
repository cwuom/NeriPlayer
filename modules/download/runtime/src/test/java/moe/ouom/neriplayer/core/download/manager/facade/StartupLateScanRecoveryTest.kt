package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.NetworkCapabilities
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmissionPort
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberStallSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchMemberSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.captureCatalogForTest
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScanPort
import moe.ouom.neriplayer.core.download.manager.commit.TerminalCleanupFixture
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadStartupStateRestore
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogRefreshState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.PostponedArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.storage.migration.migrationWorkInfo
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.core.download.storage.migration.withMigrationWork
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * 启动扫描拖过等待时间后，残留下载的收尾由后来发布的扫描补上
 *
 * [runTest] 的虚拟时钟让 3 秒等待立刻到期，扫描则卡在 [scanMayFinish] 上，相当于一台很慢的手机
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class StartupLateScanRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> }
    )
    private val state = DownloadStartupRecoveryState()
    private val gate = DownloadAdmissionGate()
    private val scanMayFinish = CompletableDeferred<Unit>()
    private val scansToOvertake = AtomicInteger()
    private val catalogRefresh = DownloadCatalogRefreshState()
    private val recoverySteps = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var context: Context
    private lateinit var musicFolder: File

    @Volatile
    private var deletionsSettle = true

    @Volatile
    private var duringPendingAudio: () -> Unit = {}

    @Volatile
    private var betweenScanRounds: () -> Unit = {}

    private val restoreCatalog = captureCatalogForTest()
    private val admission by lazy {
        DownloadAdmission(
            scope = scope,
            downloadAdmissionGate = gate,
            startupRecoveryState = state,
            networkPolicy = manager.networkPolicy,
            downloadCancellation = manager.downloadCancellation,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            port = RecordingAdmissionPort()
        )
    }
    private val publication by lazy {
        DownloadCatalogPublication(
            scope = scope,
            downloadedSongCatalog = manager.downloadedSongCatalog,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            catalogPersistence = DownloadCatalogPersistenceState(),
            downloadedSongCatalogStore = manager.downloadedSongCatalogStore,
            port = LocalPublicationPort()
        )
    }
    private val scan: DownloadCatalogScan by lazy {
        DownloadCatalogScan(
            scope = scope,
            catalogPersistence = DownloadCatalogPersistenceState(),
            catalogPublication = publication,
            catalogRefresh = catalogRefresh,
            downloadedSongBuildDispatcher = manager.downloadedSongBuildDispatcher,
            downloadedSongBuilder = manager.downloadedSongBuilder,
            downloadedSongCatalog = manager.downloadedSongCatalog,
            downloadedSongCatalogStore = manager.downloadedSongCatalogStore,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            managedLibraryReconciler = manager.managedLibraryReconciler,
            port = SlowScanPort()
        )
    }
    private val audio by lazy { buildAudioDownloadCollaborators() }
    private val dependencies by lazy {
        DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog))
    }
    private val wiring by lazy { GlobalDownloadManagerRuntimeWiring(audio, dependencies) }

    @Before
    fun setUp() {
        harness.setUp()
        musicFolder = directory.newFolder("music")
        context = object : ContextWrapper(harness.context) {
            override fun getApplicationContext(): Context = this
            override fun getExternalFilesDir(type: String?): File {
                overtakeScanBeforePublication()
                return musicFolder
            }
        }
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    @After
    fun tearDown() {
        scanMayFinish.complete(Unit)
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        ManagedDownloadStorage.invalidateSnapshotForTest()
        try {
            harness.tearDown()
        } finally {
            restoreCatalog()
        }
    }

    @Test
    fun `a failed startup scan saves the recovery ticket without touching either kind of audio`() = runTest {
        val ticket = checkNotNull(gate.openTicketOrNull())

        startUpWithScan(ManagedLibraryRefreshOutcome.Failed("offline"), ticket)

        assertEquals(PostponedArtifactRecovery(currentRootKey(), ticket), state.postponedArtifactRecovery.current())
        assertTrue(recoverySteps.isEmpty())
    }

    @Test
    fun `an empty published startup scan still recovers pending and unfinished audio in order`() = runTest {
        startUpWithScan(ManagedLibraryRefreshOutcome.Published(currentRootKey(), 0))

        assertEquals(RECOVERY, recoverySteps)
        assertEquals(null, state.postponedArtifactRecovery.current())
    }

    @Test
    fun `startup passes its captured ticket to pending recovery after a clear`() = runBlocking {
        val ticket = gate.ticket()
        clearDownloads()
        val restore = mock(DownloadStartupStateRestore::class.java)
        scanMayFinish.complete(Unit)

        startUp(ticket, restore)

        verify(restore).recoverPendingDownloadsForStartup(context, ticket)
    }

    @Test
    fun `a scan that publishes after the wait still finishes left over downloads`() = runTest {
        startUp()
        assertEquals("startup must not wait longer for the scan", 3_000L, testScheduler.currentTime)
        assertEquals(emptyList<String>(), recoverySteps)

        scanMayFinish.complete(Unit)

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `later scans in the same start do not run the recovery again`() = runTest {
        startUp()
        scanMayFinish.complete(Unit)
        awaitRecovery()

        repeat(2) { assertPublished() }

        awaitIdle()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a scan of another folder does not run the recovery`() = runTest {
        startUp()
        val startupFolder = musicFolder
        musicFolder = directory.newFolder("other-music")
        scanMayFinish.complete(Unit)
        assertPublished()

        musicFolder = startupFolder
        assertPublished()

        awaitIdle()
        assertEquals(emptyList<String>(), recoverySteps)
    }

    @Test
    fun `clearing the downloads during the scan drops the recovery`() = runTest {
        startUp()
        clearDownloads()
        scanMayFinish.complete(Unit)

        assertPublished()

        awaitIdle()
        assertEquals(emptyList<String>(), recoverySteps)
    }

    @Test
    fun `a scan that publishes in time hands over once`() = runBlocking {
        scanMayFinish.complete(Unit)
        startUp()
        awaitRecovery()

        assertPublished()

        awaitIdle()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a scan that was discarded in time leaves the recovery to the next one`() = runBlocking {
        deletionsSettle = false
        startUp()
        assertEquals(emptyList<String>(), recoverySteps)

        scanMayFinish.complete(Unit)
        deletionsSettle = true
        assertPublished()

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a late scan that was overtaken and listed the folder again hands over once`() = runTest {
        startUp()
        val lateScan = scope.async(start = CoroutineStart.UNDISPATCHED) {
            scan.scanLocalFilesAwaitImpl(context, forceRefresh = true)
        }
        scansToOvertake.set(1)
        scanMayFinish.complete(Unit)

        val outcome = lateScan.await()
        assertEquals("the first listing must be overtaken", 0, scansToOvertake.get())
        assertTrue(outcome.toString(), outcome is ManagedLibraryRefreshOutcome.Published)
        awaitRecovery()
        assertPublished()

        awaitIdle()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a scan overtaken until it gave up leaves the recovery to the next one`() = runBlocking {
        scanMayFinish.complete(Unit)
        scansToOvertake.set(LISTINGS_PER_SCAN)
        startUp()
        assertEquals("every listing must be overtaken", 0, scansToOvertake.get())
        assertEquals(emptyList<String>(), recoverySteps)

        assertPublished()

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a startup scan that gave up behind a published one leaves the recovery to the next one`() = runBlocking {
        scan.scanLocalFiles(context, forceRefresh = false)
        val startup = scope.async { startUp() }
        awaitUntil { catalogRefresh.pendingForceRefresh }
        // 前一轮照常发布，这时启动还没登记；排在后面的强刷再一直被抢先
        betweenScanRounds = {
            betweenScanRounds = {}
            scansToOvertake.set(LISTINGS_PER_SCAN)
        }
        scanMayFinish.complete(Unit)
        startup.await()
        assertEquals("the forced scan must give up", 0, scansToOvertake.get())
        assertEquals(emptyList<String>(), recoverySteps)

        assertPublished()

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a published scan counts even when the forced one queued behind it is discarded`() = runBlocking {
        postponeRecovery()
        scan.scanLocalFiles(context, forceRefresh = false)
        val forced = scope.async(start = CoroutineStart.UNDISPATCHED) {
            scan.scanLocalFilesAwaitImpl(context, forceRefresh = true)
        }
        betweenScanRounds = { deletionsSettle = false }
        scanMayFinish.complete(Unit)

        val outcome = forced.await()
        assertTrue(outcome.toString(), outcome is ManagedLibraryRefreshOutcome.Preserved)

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `migration preflight releases the directory for the next recovery`() = runBlocking {
        val summary = manager.reconcilePendingDownloadsBeforeMigrationDetailed(context)

        assertTrue(summary.leaseAcquired)
        ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(context).use { lease ->
            assertNotNull(lease)
        }
    }
    @Test
    fun `overlapping startup requests recover the audio only once`() = runTest {
        coroutineScope {
            val startup = admissionWith(state, this)
            repeat(2) { startup.scheduleStartupArtifactRecovery(context) }
        }

        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a failed pending scan leaves startup running and allows a later recovery`() = runTest {
        duringPendingAudio = { error("cannot read pending audio") }

        coroutineScope { admissionWith(state, this).scheduleStartupArtifactRecovery(context) }

        assertEquals(listOf(PENDING_AUDIO), recoverySteps)
        duringPendingAudio = {}
        coroutineScope { admissionWith(state, this).scheduleStartupArtifactRecovery(context) }
        assertEquals(listOf(PENDING_AUDIO) + RECOVERY, recoverySteps)
    }

    @Test
    fun `a directory migration in progress leaves the turn to the next scan`() = runBlocking {
        postponeRecovery()
        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            admission.schedulePostponedArtifactRecovery(context, currentRootKey())
            awaitIdle()
        }
        assertEquals(emptyList<String>(), recoverySteps)

        admission.schedulePostponedArtifactRecovery(context, currentRootKey())

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `a recovery that could not start leaves its turn to the next scan`() = runTest {
        startUp()
        // 别的下载正在用同一个收尾入口，这次发布排不上
        assertTrue(state.startupArtifactRecovery.tryBegin())
        scanMayFinish.complete(Unit)
        assertPublished()
        assertEquals(emptyList<String>(), recoverySteps)

        state.startupArtifactRecovery.finish()
        assertPublished()

        awaitRecovery()
        assertEquals(RECOVERY, recoverySteps)
    }

    @Test
    fun `changing the folder during the first step skips the second one`() = runBlocking {
        postponeRecovery()
        val otherFolder = directory.newFolder("other-music")
        duringPendingAudio = { musicFolder = otherFolder }

        admission.schedulePostponedArtifactRecovery(context, currentRootKey())

        awaitUntil { recoverySteps.isNotEmpty() }
        awaitIdle()
        assertEquals(listOf(PENDING_AUDIO), recoverySteps)
    }

    @Test
    fun `an active clear fence drops the recovery`() = runBlocking {
        postponeRecovery()
        val epoch = harness.beginTaskClear()

        admission.schedulePostponedArtifactRecovery(context, currentRootKey())

        awaitIdle()
        assertEquals(emptyList<String>(), recoverySteps)

        // 栅栏解除、票据仍有效，已经作废的收尾也不能再回来
        assertTrue(PersistentDownloadClearFenceStore.abandonUnpersistedRequestIfCurrent(context, epoch))
        scanMayFinish.complete(Unit)
        assertPublished()

        awaitIdle()
        assertEquals(emptyList<String>(), recoverySteps)
    }

    @Test
    fun `changes made while the recovery waits its turn still stop it`() = runBlocking {
        val changes = listOf<suspend () -> Unit>(
            { clearDownloads() },
            { musicFolder = directory.newFolder("moved-music") }
        )
        changes.forEach { change ->
            val freshState = DownloadStartupRecoveryState()
            val rootKey = currentRootKey()
            val waiting = admissionWith(freshState)
            postponeRecovery(freshState)
            freshState.startupRecoveryMutex.lock()
            waiting.schedulePostponedArtifactRecovery(context, rootKey)
            assertTrue(freshState.startupArtifactRecovery.isActive)

            change()
            freshState.startupRecoveryMutex.unlock()

            awaitUntil { !freshState.startupArtifactRecovery.isActive }
            assertEquals(emptyList<String>(), recoverySteps)
        }
    }

    @Test
    fun `wifi restored during startup queues the retry and shows its card before the first wake`() = runBlocking {
        val fixture = harness.fixture
        val wifi = harness.context.withValidatedNetwork(NetworkCapabilities.TRANSPORT_WIFI)
        val songs = listOf(testSong(42L))
        val batch = fixture.createBatch(songs)
        val operation = fixture.enqueueBatchMembers(batch, songs, "RETRYABLE", attemptId = 7L).single()
        fixture.rewrite(operation.operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }
        assertEquals(1, DownloadExecutionRoomStore.markBatchesNetworkWaiting(
            wifi, listOf(batch), networkGeneration = 4L, expectedNetworkGeneration = null
        ))
        val startup = StartupAttemptTestSupport(harness, scope)
        // 批次恢复时的网络代次还不够新，直到恢复卡片前才追上
        `when`(startup.network.currentDownloadNetworkGeneration()).thenReturn(3L, 4L)
        var wakes = 0

        withMigrationWork(wifi, migrationWorkInfo(UUID.randomUUID().toString())) {
            startup.run(wifi) {
                wakes++
                runBlocking {
                    assertEquals(DownloadBatchState.OPEN, fixture.batchStateBits(batch))
                    assertEquals("QUEUED", fixture.state(operation.operationId))
                    assertNull(fixture.row(operation.operationId).nextRetryAtMs)
                }
                assertEquals(batch.batchId, startup.batches.presentations.value.values.single().batchId)
                val card = startup.tasks.currentTasks().single()
                assertEquals(songs.single().id, card.song.id)
                assertEquals(7L, card.attemptId)
                assertEquals(DownloadStatus.QUEUED, card.status)
            }
        }

        assertEquals(1, wakes)
    }

    @Test
    fun `an active migration keeps startup out of the library`() = runBlocking {
        val startup = StartupAttemptTestSupport(harness, scope)
        var queried = false

        withMigrationWork(context, migrationWorkInfo(UUID.randomUUID().toString()), onQuery = { queried = true }) {
            startup.run(context)
        }

        assertTrue(queried)
        verifyNoInteractions(startup.scan)
    }

    @Test
    fun `a failed checkpoint read defers both migration scheduling and library access`() = runBlocking {
        val startup = StartupAttemptTestSupport(harness, scope)
        var failed = false
        val unavailable = object : ContextWrapper(harness.context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                if (name == ManagedDownloadMigrationCheckpointStore.PREFERENCES_NAME && !failed) {
                    failed = true
                    throw IOException("checkpoint unavailable")
                }
                return super.getSharedPreferences(name, mode)
            }
        }
        var queries = 0

        withMigrationWork(unavailable, onQuery = { queries++ }) { startup.run(unavailable) }

        assertTrue(failed)
        assertEquals(0, queries)
        verifyNoInteractions(startup.scan)
    }

    @Test
    fun `a failed migration work query keeps startup out of the library`() = runBlocking {
        val startup = StartupAttemptTestSupport(harness, scope)
        var queried = false

        withMigrationWork(context, onQuery = {
            queried = true
            throw IOException("work database unavailable")
        }) { startup.run(context) }

        assertTrue(queried)
        verifyNoInteractions(startup.scan)
    }

    private suspend fun startUpWithScan(
        outcome: ManagedLibraryRefreshOutcome,
        ticket: Long = checkNotNull(gate.openTicketOrNull())
    ) = coroutineScope {
        val initial = mock(DownloadCatalogScan::class.java)
        doReturn(false).`when`(initial).restorePersistedDownloadedSongs(context)
        doReturn(outcome).`when`(initial).scanLocalFilesAwaitImpl(context, true)
        startUp(ticket, initialScan = initial, startupAdmission = admissionWith(state, this))
    }

    private suspend fun startUp(
        ticket: Long = checkNotNull(gate.openTicketOrNull()),
        restore: DownloadStartupStateRestore = wiring.downloadStartupStateRestore,
        cleanup: TerminalCleanupFixture? = null,
        initialScan: DownloadCatalogScan = scan,
        startupAdmission: DownloadAdmission = admission
    ) {
        DownloadStartup(
            activeDownloadOperationsFlow = manager.activeDownloadOperationsFlow,
            admission = startupAdmission,
            batchDownloadProgressFlow = manager.batchDownloadProgressFlow,
            catalogPublication = publication,
            catalogScan = initialScan,
            clearRecovery = manager.clearRecovery,
            commitArtifacts = cleanup?.artifacts ?: manager.commitArtifacts,
            downloadAdmissionGate = gate,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            legacyPreviewClipRecovery = manager.legacyPreviewClipRecovery,
            progressController = manager.progressController,
            scheduling = manager.scheduling,
            scope = scope,
            startupRecoveryState = state,
            audioNetworkRecovery = audio.networkRecovery,
            downloadStartupStateRestore = restore,
            downloadTaskClear = wiring.downloadTaskClear,
            downloadArtifactRecovery = wiring.downloadArtifactRecovery
        ).recoverAndScanStartupCatalog(cleanup?.context ?: context, ticket, null)
    }

    @Implements(value = ManagedDownloadStartupRecovery::class, isInAndroidSdk = false)
    class StorageResults {
        @Implementation
        fun consume() = StartupRecoveryResult(failedCount = 1)

        @Implementation
        fun getResults(): SharedFlow<StartupRecoveryResult> = events

        companion object {
            val events = MutableSharedFlow<StartupRecoveryResult>()
        }
    }

    @Test
    @Config(shadows = [StorageResults::class])
    fun `startup storage failure drains the existing temporary write journal`() = runTest {
        val cleanup = TerminalCleanupFixture(context, this)
        cleanup.record()

        startUp(cleanup = cleanup)
        cleanup.awaitCleanup()

        assertTrue(cleanup.pendingNames().isEmpty())
    }

    @Test
    @Config(shadows = [StorageResults::class])
    fun `late storage recovery reconciles the catalog and retries cleanup only on failure`() = runTest {
        val cleanup = TerminalCleanupFixture(context, this)
        cleanup.record()
        val catalog = mock(DownloadCatalogPublication::class.java)
        val restore = DownloadStartupStateRestore(
            admission, BatchMemberStallSettlement(
                DownloadBatchMemberSettlement(manager.batchPresentations, manager.taskStore, manager.batchPresentation)
            ),
            manager.batchPresentation, manager.batchPresentations, catalog, cleanup.artifacts, gate,
            manager.managedDownloadArtifactCoordinator, manager.progressCheckpoints, backgroundScope,
            state, manager.taskStore, audio.cancellation, audio.networkRecovery, wiring.downloadNetworkPolicy,
            wiring.downloadPendingRecovery, dependencies.downloadRecoveryCandidates
        )
        restore.observeStorageStartupRecovery(cleanup.context)
        yield()
        assertEquals(1, StorageResults.events.subscriptionCount.value)

        StorageResults.events.emit(StartupRecoveryResult(cleanedCount = 1))
        cleanup.awaitCleanup()
        assertEquals(listOf("song.mp3"), cleanup.pendingNames())
        verify(catalog).scheduleCatalogReconcile(cleanup.context, forceRefresh = true)

        StorageResults.events.emit(StartupRecoveryResult(failedCount = 1))
        cleanup.awaitCleanup()
        assertTrue(cleanup.pendingNames().isEmpty())
        verify(catalog, times(2)).scheduleCatalogReconcile(cleanup.context, forceRefresh = true)
    }

    /** 扫描发布索引前会再确认一次当前目录，趁这时改一下索引，这遍扫描就被抢先了 */
    private fun overtakeScanBeforePublication() {
        val callers = Throwable().stackTrace.map(StackTraceElement::getMethodName)
        // 改索引时也会来问目录，那次不能再算
        val nested = callers.count { it == "overtakeScanBeforePublication" } > 1
        if (nested || "publishSnapshotIfUnchanged" !in callers) return
        if (scansToOvertake.getAndUpdate { left -> maxOf(left - 1, 0) } == 0) return
        val index = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val incomplete = index.currentSnapshotOrPartial(context).copy(rootEntriesComplete = false)
        index.putSnapshot(context, index.currentKey(context), incomplete)
    }

    private suspend fun assertPublished() {
        val outcome = scan.scanLocalFilesAwaitImpl(context, forceRefresh = true)
        assertTrue(outcome.toString(), outcome is ManagedLibraryRefreshOutcome.Published)
    }

    private suspend fun clearDownloads() {
        gate.runClear(gate.beginClear()) {}
    }

    private suspend fun currentRootKey(): String = ManagedDownloadStorage.currentSnapshotRootKey(context)

    private suspend fun postponeRecovery(recoveryState: DownloadStartupRecoveryState = state) {
        recoveryState.postponedArtifactRecovery.postpone(
            PostponedArtifactRecovery(currentRootKey(), checkNotNull(gate.openTicketOrNull()))
        )
    }

    private suspend fun awaitRecovery() {
        awaitUntil { recoverySteps.size >= RECOVERY.size }
        awaitIdle()
    }

    private suspend fun awaitIdle() = awaitUntil { !state.startupArtifactRecovery.isActive }

    private suspend fun awaitUntil(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(WAIT_LIMIT_MS) { while (!condition()) delay(10L) }
    }

    private fun admissionWith(
        recoveryState: DownloadStartupRecoveryState,
        recoveryScope: CoroutineScope = scope
    ) = DownloadAdmission(
        recoveryScope, gate, recoveryState, manager.networkPolicy, manager.downloadCancellation,
        manager.downloadedSongDeletes, RecordingAdmissionPort()
    )

    private inner class RecordingAdmissionPort : DownloadAdmissionPort {
        override suspend fun recoverPendingAudioWritesFromRoot(context: Context, admissionTicket: Long) {
            recoverySteps += PENDING_AUDIO
            duringPendingAudio()
        }

        override suspend fun recoverUnfinalizedPublishedAudioFromRoot(context: Context, admissionTicket: Long) {
            recoverySteps += PUBLISHED_AUDIO
        }

        override fun recoverPendingDownloadsForNetworkRestored(context: Context, reason: String) = Unit

        override fun wakeDownloadExecutionPump(context: Context, reason: String): Boolean = false
    }

    private inner class LocalPublicationPort : DownloadCatalogPublicationPort {
        override suspend fun awaitAllDownloadedSongDeletions(): Boolean = true

        override fun persistDownloadedSongsCatalog(context: Context, songs: List<DownloadedSong>): Boolean = true

        override fun scanLocalFiles(context: Context, forceRefresh: Boolean) =
            scan.scanLocalFiles(context, forceRefresh)
    }

    private inner class SlowScanPort : DownloadCatalogScanPort {
        private val monitor = Any()

        override suspend fun awaitAllDownloadedSongDeletions(): Boolean {
            if (deletionsSettle) scanMayFinish.await()
            return deletionsSettle
        }

        override fun isDownloadedSongDeletionActive(): Boolean = !scanMayFinish.isCompleted || !deletionsSettle

        override suspend fun isFullLibraryDeleteCancellationSettled(context: Context): Boolean = true

        override fun schedulePostponedArtifactRecovery(context: Context, publishedRootKey: String?) =
            admission.schedulePostponedArtifactRecovery(context, publishedRootKey)

        override suspend fun endDirectoryChange(context: Context, operationId: String) = Unit

        override fun <T> withCatalogRefreshMonitor(block: () -> T): T {
            betweenScanRounds()
            return synchronized(monitor, block)
        }
    }

    private companion object {
        const val PENDING_AUDIO = "pending audio"
        const val PUBLISHED_AUDIO = "published audio"
        val RECOVERY = listOf(PENDING_AUDIO, PUBLISHED_AUDIO)
        const val WAIT_LIMIT_MS = 30_000L
        const val LISTINGS_PER_SCAN = 3
    }
}
