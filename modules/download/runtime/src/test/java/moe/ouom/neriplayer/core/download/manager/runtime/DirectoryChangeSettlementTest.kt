package moe.ouom.neriplayer.core.download.manager.runtime

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.clear.DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
import moe.ouom.neriplayer.core.download.storage.queue.DownloadRecoveryRoomStore
import moe.ouom.neriplayer.data.identity.stableKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DirectoryChangeSettlementTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val manager = harness.manager
    private val wiring by lazy { DownloadRuntimeTestSupport().wiring }
    private val song = testSong(758L)
    private val key = song.stableKey()
    private val attempt = 41L
    private val waiting = request(song, attemptId = attempt)
    private val lease = waiting.artifactLeaseId

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        try {
            manager.executionState.releaseArtifactLease(key, lease)
            manager.taskStore.removeDownloadTask(key)
        } finally {
            harness.tearDown()
        }
    }

    @Test
    fun `storage exhaustion marks every operation even when background clearing is already scheduled`() = runBlocking {
        val other = request(testSong(759L))
        harness.fixture.upsert(waiting, "RUNNING")
        harness.fixture.upsert(other, "QUEUED")
        val clearing = manager.startupRecoveryState.storageExhaustionCancellation
        check(clearing.tryBegin())
        try {
            wiring.downloadOperationSettlement.requestStorageExhaustionCancellation(
                harness.context, waiting.operationId, DownloadStorageSpaceFailureKind.PROVIDER_FAILURE
            )

            assertEquals("CANCEL_REQUESTED", harness.fixture.state(waiting.operationId))
            assertEquals("CANCEL_REQUESTED", harness.fixture.state(other.operationId))
        } finally {
            clearing.finish()
        }
    }

    @Test
    fun `a directory change keeps the waiting request and releases its transfer for retry`() = runBlocking {
        val context = harness.context
        val queue = DownloadRecoveryRoomStore(context)
        DownloadExecutionRoomStore.upsert(context, waiting, WAITING_STORAGE_MUTATION_OPERATION_STATE)
        val original = queue.listWaitingStorageMutations().single().request
        manager.managedDownloadArtifactCoordinator.claim(context, song, leaseOwnerId = lease)
        manager.executionState.bindArtifactLease(key, lease)
        manager.taskStore.ensureDownloadTasks(listOf(song), durableAttemptIds = mapOf(key to attempt))
        assertEquals(attempt, manager.taskStore.findTask(key)?.attemptId)

        wiring.downloadOperationSettlement.settleDownloadWaitingForDirectoryMutation(
            context, song, key, waiting.operationId, lease, attempt
        )

        assertEquals(original, queue.listWaitingStorageMutations().single().request)
        val artifact = harness.fixture.database.managedDownloadArtifactDao().findAllByStableKey(key).single()
        assertEquals("FAILED_RETRYABLE", artifact.state)
        assertEquals(DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR, artifact.lastErrorCode)
        assertNull(artifact.leaseId)
        assertFalse(manager.executionState.releaseArtifactLease(key, lease))
        assertNull(manager.taskStore.findTask(key))
    }
}
