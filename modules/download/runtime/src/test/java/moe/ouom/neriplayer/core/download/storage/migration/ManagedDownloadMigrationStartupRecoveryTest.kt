package moe.ouom.neriplayer.core.download.storage.migration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import java.util.UUID
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason.DIRECTORY_CHANGE
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.Idle
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState.WaitingForRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ManagedDownloadMigrationStartupRecoveryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = ManagedDownloadMigrationCheckpointStore(context)
    private val processing = ManagedLibraryProcessingCoordinator
    private val request = ManagedMigrationRequest(
        workId = UUID.randomUUID().toString(),
        fromDirectoryUri = null,
        toDirectoryUri = "content://provider/tree/music",
        targetLabel = "Music",
        releasePreviousPermission = false,
        minimumSourceEntryCount = 3
    )

    @Test
    fun `replacing mismatched active work preserves a newer request`() = recoveryTest {
        val active = migrationWorkInfo(UUID.randomUUID().toString())
        val newer = request.copy(workId = UUID.randomUUID().toString(), toDirectoryUri = "content://provider/tree/new")

        val resumed = resume(active, onQuery = { store.recordRequest(newer) })

        assertEquals(active.id.toString(), resumed)
        assertEquals(newer, store.readRequest())
    }

    @Test
    fun `resetting backoff cannot reopen a request that just became terminal`() = recoveryTest {
        val retry = migrationWorkInfo(request.workId, WorkInfo.State.ENQUEUED, attempts = 1)

        val resumed = resume(retry, onQuery = { assertTrue(store.markRequestTerminal(request.workId)) })

        assertEquals(request.workId, resumed)
        assertEquals(request.copy(autoResume = false), store.readRequest())
    }

    @Test
    fun `recovery without active work preserves a raised source count for the same request`() = recoveryTest {
        val updated = request.copy(minimumSourceEntryCount = 8)

        val resumed = resume(onQuery = { store.recordRequest(updated) })

        assertNull(resumed)
        assertEquals(updated, store.readRequest())
    }

    @Test
    fun `terminal startup keeps the directory wait while migration work is active`() = recoveryTest {
        assertTrue(store.markRequestTerminal(request.workId))
        val id = checkNotNull(processing.ensureWaitingForRetry(context, DIRECTORY_CHANGE))

        assertNull(resume(migrationWorkInfo(request.workId)))

        assertEquals(WaitingForRetry(id, DIRECTORY_CHANGE), processing.state.value)
    }

    @Test
    fun `terminal startup clears an orphaned directory wait`() = recoveryTest {
        assertTrue(store.markRequestTerminal(request.workId))
        checkNotNull(processing.ensureWaitingForRetry(context, DIRECTORY_CHANGE))

        assertNull(resume())

        assertEquals(Idle, processing.state.value)
        assertEquals(Idle, processing.restoreImmediately(context))
    }

    @Test
    fun `terminal startup retains the full request for manual retry`() = recoveryTest {
        assertTrue(store.markRequestTerminal(request.workId))

        assertNull(resume())

        assertEquals(request.copy(autoResume = false), store.readRequest())
    }

    // 查询发生在读取持久请求之后，能在恢复写回前确定地插入另一笔提交
    private suspend fun resume(vararg work: WorkInfo, onQuery: () -> Unit = {}): String? =
        withMigrationWork(context, *work, onQuery = onQuery) {
            ManagedDownloadMigrationWorker.resumePersistedRequestIfNeeded(context)
        }

    private fun recoveryTest(block: suspend () -> Unit) = runBlocking {
        check(store.readRequest() == null && processing.restoreImmediately(context) == Idle)
        try {
            store.recordRequest(request)
            block()
        } finally {
            processing.state.value.operationId?.let { processing.complete(context, it) }
            check(store.clearRequest())
        }
    }
}
