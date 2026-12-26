package moe.ouom.neriplayer.core.download

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 换目录时没扫成、后来某次扫描才收尾的，这期间排队的下载也要接着下 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GlobalDownloadManagerLateDirectoryScanTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val harness by lazy { DownloadClearTestHarness(directory) }

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = runBlocking {
        endDirectoryChange()
        harness.tearDown()
    }

    @Test
    fun `a scan that ends a waiting folder change wakes the downloads that waited for it`() = runBlocking {
        val operationId = checkNotNull(ManagedLibraryProcessingCoordinator.tryBeginExclusive(
            harness.context,
            ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            ManagedLibraryProcessingPhase.REBUILDING_INDEX
        ))
        ManagedLibraryProcessingCoordinator.waitingForRetry(harness.context, operationId)
        val waiting = request(testSong(93_101L))
        harness.fixture.upsert(waiting, WAITING_STORAGE_MUTATION_OPERATION_STATE)

        withTimeout(WAIT_LIMIT_MS) {
            while (ManagedLibraryProcessingCoordinator.state.value != ManagedLibraryProcessingState.Idle) {
                harness.manager.scanLocalFilesAwait(harness.context, forceRefresh = true)
            }
        }
        withTimeoutOrNull(WAIT_LIMIT_MS) {
            while (harness.fixture.state(waiting.operationId) == WAITING_STORAGE_MUTATION_OPERATION_STATE) delay(20L)
        }

        assertEquals(ManagedLibraryProcessingState.Idle, ManagedLibraryProcessingCoordinator.state.value)
        assertNotEquals(WAITING_STORAGE_MUTATION_OPERATION_STATE, harness.fixture.state(waiting.operationId))
    }

    private suspend fun endDirectoryChange() {
        ManagedLibraryProcessingCoordinator.restore(harness.context).operationId?.let { operationId ->
            ManagedLibraryProcessingCoordinator.complete(harness.context, operationId)
        }
    }

    private companion object {
        const val WAIT_LIMIT_MS = 10_000L
    }
}
