package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import android.content.ContextWrapper
import androidx.work.ListenableWorker
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.DownloadStorageMutationDeferredException
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.manager.commit.PendingCoreAudio
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.migration.MigrationWorkerContext
import moe.ouom.neriplayer.core.download.storage.migration.runMigrationStep
import moe.ouom.neriplayer.core.download.storage.migration.sourceRequest
import moe.ouom.neriplayer.core.download.storage.migration.withMigrationWorker
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MigrationSourceRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val context get() = harness.context
    private val card get() = harness.card
    private val fixture get() = harness.fixture
    private val song = testSong(752L)
    private val fence = ManagedDownloadDirectoryMutationFence
    private val processing = ManagedLibraryProcessingCoordinator

    @Before
    fun setUp() {
        harness.setUp()
        card.renameWorks = true
    }

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `recovery promotes the source pair and records only the source song under its original root`() = runBlocking {
        val sourceRoot = requireNotNull(ManagedDownloadStorage.snapshotRootKeyForOperation(context, card.tree.toString()))
        val currentRoot = harness.rootKey()
        val source = PendingCoreAudio(card.file(""), song, "source")
        val other = PendingCoreAudio(harness.defaultFolder, testSong(753L), "other")
        val otherMetadata = other.pendingReceipt.readText()

        val result = fence.closeAndDrain().use {
            GlobalDownloadManager.recoverPendingAudioWritesFromRoot(
                context, directoryMutationLeaseOwned = true, directoryUri = card.tree.toString()
            )
        }

        assertEquals(1, result.attemptedAudioCount)
        assertEquals(0, result.failedAudioCount)
        assertEquals("complete audio", source.target.readText())
        assertEquals(song.stableKey(), JSONObject(source.receipt.readText()).getString("stableKey"))
        assertFalse(source.pending.exists())
        assertFalse(source.pendingReceipt.exists())
        val row = harness.fixture.database.managedDownloadArtifactDao().findAllByRootKey(sourceRoot).single()
        assertEquals(song.stableKey(), row.stableKey)
        assertEquals("CORE_COMMITTED", row.state)
        assertEquals(card.document(source.target.name).toString(), row.audioReference)
        assertTrue(harness.recordedArtifacts(currentRoot).isEmpty())
        assertEquals(otherMetadata, other.pendingReceipt.readText())
        assertTrue(other.pending.isFile)
        assertFalse(other.target.exists())
    }

    @Test
    fun `recovery commits a retryable operation before renaming its source files`() = runBlocking {
        val request = request(song, "retryable")
        val audio = PendingCoreAudio(card.file(""), song, request.operationId)
        fixture.upsert(request, "RETRYABLE")
        claimSource(request.artifactLeaseId)
        val states = mutableListOf<String?>()
        card.beforeRename = { states.add(runBlocking { fixture.state(request.operationId) }) }

        val result = try {
            recoverSource()
        } finally {
            card.beforeRename = {}
        }

        assertEquals(1, result.attemptedAudioCount)
        assertEquals(0, result.failedAudioCount)
        assertTrue(states.isNotEmpty() && states.all { it == "CORE_COMMITTED" })
        assertEquals("CORE_COMMITTED", fixture.state(request.operationId))
        assertEquals("complete audio", audio.target.readText())
        val artifact = fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).single()
        assertEquals("CORE_COMMITTED", artifact.state)
        assertEquals(card.document(audio.target.name).toString(), artifact.audioReference)
    }

    @Test
    fun `cancellation during the source scan prevents publication`() = runBlocking {
        val request = request(song, "cancelling")
        val audio = PendingCoreAudio(card.file(""), song, request.operationId)
        fixture.upsert(request, "RETRYABLE")
        card.afterListing = {
            card.afterListing = {}
            runBlocking { fixture.rewrite(request.operationId) { it.copy(state = "CANCEL_REQUESTED") } }
        }

        val result = recoverSource()

        assertEquals(1, result.failedAudioCount)
        assertEquals("CANCEL_REQUESTED", fixture.state(request.operationId))
        assertTrue(audio.pending.isFile)
        assertTrue(audio.pendingReceipt.isFile)
        assertFalse(audio.target.exists())
        assertTrue(fixture.database.managedDownloadArtifactDao().findAllByStableKey(song.stableKey()).isEmpty())
    }

    @Test
    fun `a stale lease leaves source recovery unresolved even after the audio is renamed`() = runBlocking {
        val request = request(song, "superseded")
        val audio = PendingCoreAudio(card.file(""), song, request.operationId)
        fixture.upsert(request, "CORE_COMMITTED")
        claimSource("new-owner")
        val dao = fixture.database.managedDownloadArtifactDao()
        val replacement = dao.findAllByStableKey(song.stableKey()).single()

        val result = recoverSource()

        assertEquals(1, result.attemptedAudioCount)
        assertEquals(1, result.failedAudioCount)
        assertEquals("complete audio", audio.target.readText())
        assertFalse(audio.pending.exists())
        assertEquals(replacement, dao.findAllByStableKey(song.stableKey()).single())
    }

    private suspend fun claimSource(lease: String) {
        harness.useCard()
        GlobalDownloadManager.managedDownloadArtifactCoordinator.claim(context, song, leaseOwnerId = lease)
        harness.useDefaultFolder()
    }

    private suspend fun recoverSource() = fence.closeAndDrain().use {
        GlobalDownloadManager.recoverPendingAudioWritesFromRoot(context, true, card.tree.toString())
    }

    @Test
    fun `losing source access after enumeration leaves every pending song unattempted`() = runBlocking {
        val source = PendingCoreAudio(card.file(""), song, "source")
        card.afterListing = harness::revokeCardPermission

        val result = fence.closeAndDrain().use {
            GlobalDownloadManager.recoverPendingAudioWritesFromRoot(context, true, card.tree.toString())
        }

        assertTrue(result.initialScanComplete)
        assertEquals(1, result.discoveredAudioCount)
        assertEquals(result.discoveredAudioCount, result.failedAudioCount)
        assertEquals(0, result.attemptedAudioCount)
        assertTrue(source.pending.isFile)
        assertTrue(source.pendingReceipt.isFile)
        assertFalse(source.target.exists())
    }

    @Test
    fun `migration drains active commits and keeps writes closed from preflight through processing start`() = runBlocking {
        harness.withMigrationWorker { worker, store ->
            val writer = requireNotNull(fence.acquireCommitLeaseOrNull(context, "old-download"))
            val scans = CopyOnWriteArrayList<Boolean>()
            card.afterListing = {
                scans += fence.isChangeRequested() && processing.state.value is ManagedLibraryProcessingState.WaitingForRetry
            }
            val started = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                processing.state.first { it is ManagedLibraryProcessingState.Running }
                val closed = fence.isChangeRequested()
                // 新请求接管，让旧任务在打开目标目录前退出
                store.recordRequest(requireNotNull(store.readRequest()).copy(workId = UUID.randomUUID().toString()))
                closed
            }
            try {
                val work = async { worker.doWork() }
                while (!fence.isChangeRequested() && !work.isCompleted &&
                    processing.state.value == ManagedLibraryProcessingState.Idle
                ) yield()
                assertTrue(fence.isChangeRequested())
                assertTrue(scans.isEmpty())
                writer.close()
                assertEquals(ListenableWorker.Result.success(), work.await())
                assertTrue(started.await())
                assertTrue(scans.isNotEmpty() && scans.all { it })
                assertFalse(fence.isChangeRequested())
            } finally {
                writer.close()
                started.cancelAndJoin()
            }
        }
    }

    @Test
    fun `a blocked migration releases the gate and rechecks its source before queuing ordinary recovery`() = runBlocking {
        val audio = PendingCoreAudio(card.file(""), song, "blocked")
        check(audio.pendingReceipt.delete())
        val listed = AtomicBoolean()
        val reopened = AtomicBoolean()
        val root = context
        val workerContext = object : ContextWrapper(root) {
            override fun getApplicationContext(): Context {
                if (listed.get()) {
                    // 持锁时拒绝再次进入，避免恢复等待自己的租约
                    check(!fence.isChangeRequested())
                    reopened.set(true)
                }
                return root
            }
        }
        val scope = GlobalDownloadManager.scope.coroutineContext.job
        val rechecks = CopyOnWriteArrayList<Set<Job>>()
        card.afterListing = {
            listed.set(true)
            if (reopened.get()) rechecks.add(scope.children.toSet())
        }

        // 普通恢复排队后留在槽位外，直到可以核对它与源目录复查的先后顺序
        GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot.withLock {
            harness.withMigrationWorker(workerContext) { worker, _ ->
                val previous = scope.children.toSet()
                assertEquals(ListenableWorker.Result.retry(), worker.doWork())
                val queued = scope.children.filterNot { it in previous }.single()
                assertTrue(rechecks.isNotEmpty())
                assertTrue(rechecks.none { queued in it })
                assertTrue(audio.pending.isFile)
                assertFalse(fence.isChangeRequested())
            }
        }
    }

    @Test
    fun `standalone preflight drains writers and stays waiting when its final scan loses access`() = runBlocking {
        val writer = requireNotNull(fence.acquireCommitLeaseOrNull(context, "finishing"))
        var waiting: String? = null
        try {
            waiting = requireNotNull(processing.ensureWaitingForRetry(context, ManagedLibraryProcessingReason.DIRECTORY_CHANGE))
            var listings = 0
            card.afterListing = {
                // 清理临时目录和首次扫描都已拿到列表，末次复查时授权失效
                if (++listings == 2) harness.revokeCardPermission()
            }
            withTimeout(10_000L) {
                val preflight = async(start = CoroutineStart.UNDISPATCHED) {
                    GlobalDownloadManager.reconcilePendingDownloadsBeforeMigrationDetailed(context, card.tree.toString())
                }
                try {
                    assertTrue(fence.isChangeRequested())
                    assertFalse(preflight.isCompleted)
                } finally {
                    writer.close()
                }
                val result = preflight.await()
                assertTrue(result.initialScanComplete)
                assertFalse(result.pendingScanComplete)
                assertFalse(result.isConverged)
            }
            assertFalse(fence.isChangeRequested())
            assertTrue(processing.state.value is ManagedLibraryProcessingState.WaitingForRetry)
            assertEquals(waiting, processing.state.value.operationId)
        } finally {
            writer.close()
            waiting?.let { processing.complete(context, it) }
        }
    }

    @Test
    fun `a stale migration waits for old writers before reopening the same operation for preflight`() = runBlocking {
        val audio = PendingCoreAudio(card.file(""), song, "blocked")
        check(audio.pendingReceipt.delete())
        harness.withMigrationWorker { worker, _ ->
            val writer = requireNotNull(fence.acquireCommitLeaseOrNull(context, "old-download"))
            try {
                val id = processing.begin(
                    context, ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
                    ManagedLibraryProcessingPhase.REBUILDING_INDEX
                )
                val running = processing.state.value
                val scans = CopyOnWriteArrayList<ManagedLibraryProcessingState>()
                card.afterListing = { scans += processing.state.value }
                val work = async { worker.doWork() }
                while (!fence.isChangeRequested() && processing.state.value == running && !work.isCompleted) yield()
                assertTrue(fence.isChangeRequested())
                assertEquals(running, processing.state.value)
                assertTrue(scans.isEmpty())
                writer.close()

                assertEquals(ListenableWorker.Result.retry(), work.await())
                assertTrue(scans.isNotEmpty())
                assertTrue(scans.all { it is ManagedLibraryProcessingState.WaitingForRetry && it.operationId == id })
                assertEquals(scans.first(), processing.state.value)
            } finally {
                writer.close()
            }
        }
    }

    @Test
    fun `a superseded migration leaves its deferred source untouched for the new owner`() = runBlocking {
        val audio = PendingCoreAudio(card.file(""), song, "superseded")
        val listed = AtomicBoolean()
        card.afterListing = { listed.set(true) }
        val workerContext = MigrationWorkerContext(context)
        harness.withMigrationWorker(workerContext) { worker, store ->
            val replacement = worker.sourceRequest().copy(workId = UUID.randomUUID().toString())
            workerContext.deferPreflight { store.recordRequest(replacement) }

            assertEquals(ListenableWorker.Result.retry(), worker.doWork())
            assertEquals(replacement, store.readRequest())
            assertFalse(listed.get())
            assertTrue(audio.pending.isFile && audio.pendingReceipt.isFile)
            assertFalse(audio.target.exists())
        }
    }

    @Test
    fun `a deferred migration recovers its source and stops retrying when the budget runs out`() = runBlocking {
        GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot.withLock {
            for (offset in listOf(1, 2)) {
                val workerContext = MigrationWorkerContext(context)
                val listed = AtomicBoolean()
                card.afterListing = { listed.set(true) }
                harness.withMigrationWorker(workerContext) { worker, store ->
                    val request = worker.sourceRequest().copy(retryAttemptOffset = offset)
                    store.recordRequest(request)
                    workerContext.deferPreflight()

                    val result = runMigrationStep { worker.doWork() }
                    assertTrue(listed.get())
                    assertFalse(fence.isChangeRequested())
                    if (offset == 1) {
                        assertEquals(ListenableWorker.Result.retry(), result)
                        assertEquals(request, store.readRequest())
                        assertTrue(processing.state.value is ManagedLibraryProcessingState.WaitingForRetry)
                    } else {
                        assertTrue(result is ListenableWorker.Result.Failure)
                        assertEquals(request.copy(autoResume = false), store.readRequest())
                        assertEquals(ManagedLibraryProcessingState.Idle, processing.state.value)
                    }
                }
            }
        }
    }

    private fun MigrationWorkerContext.deferPreflight(beforeDeferral: () -> Unit = {}) {
        // 预检首次取应用上下文时，等待状态已经落盘，源目录还没有打开
        onApplicationContext = {
            val state = processing.state.value
            if (state is ManagedLibraryProcessingState.WaitingForRetry && fence.isChangeRequested()) {
                onApplicationContext = {}
                beforeDeferral()
                throw DownloadStorageMutationDeferredException(state.operationId)
            }
        }
    }
}
