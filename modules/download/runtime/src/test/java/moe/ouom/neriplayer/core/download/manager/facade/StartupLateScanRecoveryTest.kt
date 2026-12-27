package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmissionPort
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScanPort
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogRefreshState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.PostponedArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        harness.tearDown()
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

    private suspend fun startUp() {
        DownloadStartup(
            activeDownloadOperationsFlow = manager.activeDownloadOperationsFlow,
            admission = admission,
            batchDownloadProgressFlow = manager.batchDownloadProgressFlow,
            catalogPublication = publication,
            catalogScan = scan,
            clearRecovery = manager.clearRecovery,
            commitArtifacts = manager.commitArtifacts,
            downloadAdmissionGate = gate,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            legacyPreviewClipRecovery = manager.legacyPreviewClipRecovery,
            progressController = manager.progressController,
            scheduling = manager.scheduling,
            scope = scope,
            startupRecoveryState = state,
            audioNetworkRecovery = audio.networkRecovery,
            downloadStartupStateRestore = wiring.downloadStartupStateRestore,
            downloadTaskClear = wiring.downloadTaskClear,
            downloadArtifactRecovery = wiring.downloadArtifactRecovery
        ).recoverAndScanStartupCatalog(context, checkNotNull(gate.openTicketOrNull()), null)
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

    private fun admissionWith(recoveryState: DownloadStartupRecoveryState) = DownloadAdmission(
        scope, gate, recoveryState, manager.networkPolicy, manager.downloadCancellation,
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
