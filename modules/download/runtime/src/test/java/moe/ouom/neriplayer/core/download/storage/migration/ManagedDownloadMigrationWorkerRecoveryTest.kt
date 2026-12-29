package moe.ouom.neriplayer.core.download.storage.migration

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.core.download.storage.operation.copyToMigrationTree
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason.DIRECTORY_CHANGE
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.Idle
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.Running
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.WaitingForRetry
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
class ManagedDownloadMigrationWorkerRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val processing = ManagedLibraryProcessingCoordinator
    private val workerContext by lazy { MigrationWorkerContext(harness.migrationContext) }

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `a worker starting from a stale snapshot preserves the newer retry budget`() = runBlocking {
        val starting = AtomicBoolean()
        val listed = AtomicBoolean()
        harness.card.afterListing = { listed.set(true) }
        harness.withMigrationWorker(workerContext, onForeground = { starting.set(true) }) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest())
            val updated = request.copy(retryAttemptOffset = 1)
            workerContext.readCheckpoint = { key, value ->
                if (key == ManagedDownloadMigrationCheckpointStore.ACTIVE_REQUEST_KEY &&
                    starting.compareAndSet(true, false)
                ) {
                    store.recordRequest(updated)
                    harness.beginTaskClear()
                }
                value
            }

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertEquals(updated, store.readRequest())
            assertFalse(listed.get())
            assertEquals(Idle, processing.state.value)
        }
    }

    @Test
    fun `an exhausted worker persists the terminal request before dismissing processing`() = runBlocking {
        harness.withMigrationWorker(workerContext) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest().copy(retryAttemptOffset = 2))
            var atDismissal: ManagedMigrationRequest? = null
            workerContext.onProcessingAccess = {
                if (processing.state.value is Running) atDismissal = store.readRequest()
            }
            failJournalRead()

            assertTrue(worker.doWork() is ListenableWorker.Result.Failure)
            assertEquals(request.copy(autoResume = false), atDismissal)
            assertEquals(atDismissal, store.readRequest())
            assertEquals(Idle, processing.state.value)
        }
    }

    @Test
    fun `a rejected terminal write leaves processing open for the replacement request`() = runBlocking {
        harness.withMigrationWorker(workerContext) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest().copy(retryAttemptOffset = 2))
            val replacement = request.copy(workId = UUID.randomUUID().toString(), retryAttemptOffset = 0)
            var running: Running? = null
            failJournalRead {
                running = it
                store.recordRequest(replacement)
            }

            assertTrue(worker.doWork() is ListenableWorker.Result.Failure)
            assertEquals(replacement, store.readRequest())
            assertEquals(requireNotNull(running), processing.state.value)
        }
    }

    @Test
    fun `cancellation during a journal failure still leaves the same operation waiting for retry`() = runBlocking {
        harness.withMigrationWorker(workerContext) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest().copy(retryAttemptOffset = 1))
            val task = launch(start = CoroutineStart.LAZY) { worker.doWork() }
            var operation: String? = null
            failJournalRead {
                operation = it.operationId
                task.cancel()
            }

            task.join()
            assertTrue(task.isCancelled)
            val waiting = processing.state.value
            assertTrue(waiting is WaitingForRetry)
            assertEquals(requireNotNull(operation), waiting.operationId)
            assertEquals(DIRECTORY_CHANGE, waiting.reason)
            assertEquals(request, store.readRequest())
        }
    }

    // 启动时读取正常，拿到目录操作后才读到截断的替换日志
    private fun failJournalRead(beforeFailure: (Running) -> Unit = {}) {
        workerContext.readCheckpoint = { key, value ->
            val state = processing.state.value
            if (key == ManagedDownloadMigrationCheckpointStore.ACTIVE_REPLACEMENT_JOURNAL_KEY && state is Running) {
                beforeFailure(state)
                "{"
            } else {
                value
            }
        }
    }

    @Test
    fun `only the sole current terminal worker can dismiss a restored directory wait`() = runBlocking {
        checkRestoredWait(DIRECTORY_CHANGE, shouldComplete = true)
        checkRestoredWait(LEGACY_DATABASE_UPGRADE)
        checkRestoredWait(DIRECTORY_CHANGE, anotherWorker = true)
        checkRestoredWait(DIRECTORY_CHANGE, replacedDuringRestore = true)
    }

    private suspend fun checkRestoredWait(
        reason: ManagedLibraryProcessingReason,
        shouldComplete: Boolean = false,
        anotherWorker: Boolean = false,
        replacedDuringRestore: Boolean = false
    ) {
        harness.withMigrationWorker(workerContext) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest().copy(autoResume = false))
            val newer = request.copy(workId = UUID.randomUUID().toString(), autoResume = true)
            val active = mutableListOf(migrationWorkInfo(request.workId))
            if (anotherWorker) active += migrationWorkInfo(newer.workId)
            val preferences = harness.migrationContext.getSharedPreferences("managed_library_processing", Context.MODE_PRIVATE)
            check(preferences.all.isEmpty())
            try {
                check(preferences.edit()
                    .putString("operation_id", "previous")
                    .putString("reason", reason.name)
                    .putString("phase", ManagedLibraryProcessingPhase.WAITING_FOR_RETRY.name)
                    .putString("state_kind", "waiting")
                    // 没有进度的升级状态恢复时会直接清掉，这里要的是真的做到一半的
                    .putInt("processed", 1)
                    .putInt("total", 2)
                    .commit())
                workerContext.onProcessingAccess = {
                    workerContext.onProcessingAccess = {}
                    if (replacedDuringRestore) store.recordRequest(newer)
                }

                val result = withMigrationWork(harness.context, *active.toTypedArray()) { worker.doWork() }
                assertTrue(result is ListenableWorker.Result.Failure)
                assertEquals(if (replacedDuringRestore) newer else request, store.readRequest())
                assertEquals(if (shouldComplete) Idle else WaitingForRetry("previous", reason, processed = 1, total = 2), processing.state.value)
                assertEquals(shouldComplete, preferences.all.isEmpty())
            } finally {
                workerContext.onProcessingAccess = {}
            }
        }
    }

    @Test
    fun `a mismatched copy blocks the switch and keeps the terminal migration journal`() = runBlocking {
        harness.withMigrationWorker(workerContext, sourceDirectory = null) { worker, store ->
            val request = store.recordRequest(worker.sourceRequest().copy(toDirectoryUri = harness.card.tree.toString()))
            val copy = harness.copyToMigrationTree(null, "song.mp3", targetContent = "modified")
            val receipt = copy.toCopyReceipt()
            check(store.readReplacementJournal() == null)
            try {
                store.recordCopyReceipt(request.workId, receipt)
                store.recordTargetNames(request.workId, mapOf(receipt.sourceReference to receipt.targetEntry.name))

                val result = worker.doWork()

                assertEquals(ListenableWorker.Result.failure(workDataOf(
                    ManagedDownloadMigrationWorker.KEY_SKIPPED_FILES to 1,
                    ManagedDownloadMigrationWorker.KEY_CLEANUP_FAILED_FILES to 0
                )), result)
                assertEquals(request.copy(autoResume = false), store.readRequest())
                assertEquals(request.workId, store.readReplacementJournal()?.workId)
                assertEquals("original", harness.defaultFolder.resolve(receipt.sourceName).readText())
                assertEquals(Idle, processing.state.value)
            } finally {
                store.clearCompleted(listOf(request.workId))
            }
        }
    }

    @Test
    fun `an exhausted final scan retains the terminal request and releases the directory wait`() = runBlocking {
        harness.withMigrationWorker(workerContext) { worker, store ->
            val input = worker.sourceRequest()
            val request = store.recordRequest(input.copy(toDirectoryUri = input.fromDirectoryUri, retryAttemptOffset = 2))
            // 同一目录无需复制，清空栅栏阻止最后的扫描发布空目录
            workerContext.readCheckpoint = { key, value ->
                if (key == ManagedDownloadMigrationCheckpointStore.ACTIVE_REPLACEMENT_JOURNAL_KEY &&
                    processing.state.value is Running
                ) harness.beginTaskClear()
                value
            }

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.failure(workDataOf(
                ManagedDownloadMigrationWorker.KEY_ERROR_MESSAGE to "迁移后下载目录扫描未发布"
            )), result)
            assertEquals(request.copy(autoResume = false), store.readRequest())
            assertEquals(Idle, processing.state.value)
        }
    }
}
