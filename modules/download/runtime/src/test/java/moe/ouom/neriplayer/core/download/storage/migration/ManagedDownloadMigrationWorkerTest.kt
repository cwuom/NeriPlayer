package moe.ouom.neriplayer.core.download.storage.migration

import android.app.Application
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.root.DownloadDirectoryGrants
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ManagedDownloadMigrationWorkerTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val migration by lazy { MigrationWorkerTestSupport(directory) }

    @Before
    fun setUp() = migration.setUp()

    @After
    fun tearDown() = migration.tearDown()

    @Test
    fun `a final scan missing a song leaves the migration available for manual retry`() = runBlocking {
        migration.checkpoints.recordMinimumAudioCount(migration.workerId, 1)

        val result = migration.worker(attempts = 2).doWork()

        assertTrue(migration.scannedCatalog)
        assertEquals(ListenableWorker.Result.failure(result.outputData), result)
        assertEquals(false, migration.checkpoints.readRequest()?.autoResume)
        assertEquals(1, migration.checkpoints.readMinimumAudioCount(migration.workerId))
    }

    @Test
    fun `cancelling a migration waiting for a download consumes one retry`() = runBlocking {
        val fence = ManagedDownloadDirectoryMutationFence
        val worker = migration.worker()
        val lease = checkNotNull(fence.acquireRecoveryLeaseOrNull(migration.context))
        val work = launch { worker.doWork() }
        try {
            withTimeout(10_000L) {
                while (!fence.isChangeRequested()) {
                    check(work.isActive)
                    yield()
                }
            }
        } finally {
            work.cancel()
            lease.close()
            withContext(NonCancellable) { work.join() }
        }

        val request = checkNotNull(migration.checkpoints.readRequest())
        assertEquals(migration.workerId, request.workId)
        assertTrue(request.autoResume)
        assertEquals(1, request.retryAttemptOffset)
    }

    @Test
    fun `a worker waits for the previous progress owner before saving its request`() = runBlocking {
        assertTrue(ManagedDownloadStorage.beginMigrationProgressSession(migration.otherId, null))
        migration.beginTaskClear()

        val result = migration.worker().doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        assertNull(migration.checkpoints.readRequest())
        assertTrue(ManagedDownloadStorage.migrationProgressSessionForTest().isOwner(migration.otherId))
    }

    @Test
    fun `a clear that outlasts the retry budget leaves the migration for manual restart`() = runBlocking {
        migration.beginTaskClear()

        val result = migration.worker(attempts = 2).doWork()

        assertTrue(result is ListenableWorker.Result.Failure)
        val request = requireNotNull(migration.checkpoints.readRequest())
        assertEquals(migration.workerId, request.workId)
        assertEquals(false, request.autoResume)
    }

    @Test
    fun `a migration deferred by a clear releases progress for the next worker`() = runBlocking {
        migration.beginTaskClear()

        val result = migration.worker().doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        assertEquals(migration.workerId, migration.checkpoints.readRequest()?.workId)
        assertTrue(ManagedDownloadStorage.beginMigrationProgressSession(migration.otherId, null))
    }

    @Test
    fun `a replaced worker keeps the old folder permission for its successor`() = runBlocking {
        val settings = SettingsRepository(migration.context)
        val previousUri = settings.downloadDirectoryUriFlow.first()
        val previousLabel = settings.downloadDirectoryLabelFlow.first()
        val folder = PieDocumentsProvider.insert(directory.newFolder("card")).tree
        DownloadDirectoryGrants.take(migration.context, folder)
        val input = workDataOf(
            ManagedDownloadMigrationWorker.KEY_FROM_DIRECTORY_URI to folder.toString(),
            ManagedDownloadMigrationWorker.KEY_RELEASE_PREVIOUS_PERMISSION to true
        )
        // 处理状态释放时立即接管，旧任务还没有清除凭据
        val takeover = launch(Dispatchers.Unconfined) {
            ManagedLibraryProcessingCoordinator.state.drop(1).first { it == ManagedLibraryProcessingState.Idle }
            val current = checkNotNull(migration.checkpoints.readRequest())
            migration.checkpoints.recordRequest(current.copy(workId = migration.otherId))
        }
        try {
            val result = migration.worker(input).doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(migration.otherId, migration.checkpoints.readRequest()?.workId)
            assertTrue(migration.context.contentResolver.persistedUriPermissions.any { it.uri == folder })
        } finally {
            takeover.cancelAndJoin()
            DownloadDirectoryGrants.release(migration.context, folder.toString())
            ManagedDownloadStorage.updateCustomDirectoryLabel(previousLabel)
            settings.setDownloadDirectory(previousUri, previousLabel)
        }
    }
}
