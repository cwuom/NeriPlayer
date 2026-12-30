package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import android.content.ContextWrapper
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryTriggersPort
import moe.ouom.neriplayer.core.download.manager.facade.recoveryTriggersForTest
import moe.ouom.neriplayer.core.download.manager.facade.withValidatedNetwork
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadPendingRecovery
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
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
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadNetworkRecoveryTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val fixture get() = harness.fixture
    private val manager get() = harness.manager
    private val context get() = harness.context
    private val runtime by lazy { DownloadRuntimeTestSupport() }
    private val audio get() = runtime.audio
    private val dependencies get() = runtime.dependencies
    private val wiring get() = runtime.wiring
    private val policyState = DownloadNetworkPolicyState()
    private val currentPrompt = MobileDataDownloadInterruptionRequest(1L, TrafficNetworkType.MOBILE, 1)

    @Before
    fun setUp() {
        harness.setUp()
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    @After
    fun tearDown() {
        ManagedDownloadStorage.invalidateSnapshotForTest()
        harness.tearDown()
    }

    @Test
    fun `recovery with only cancelled operations does not wake the pump`() = runBlocking {
        val cancelled = request(testSong(101L))
        harness.fixture.upsert(cancelled, "CANCELLED")
        val scheduling = mock(DownloadScheduling::class.java)
        val recovery = DownloadPendingRecovery(
            admission = manager.admission,
            batchPresentation = manager.batchPresentation,
            batchRequests = manager.batchRequests,
            downloadAdmissionGate = manager.downloadAdmissionGate,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            scheduling = scheduling,
            startupRecoveryState = manager.startupRecoveryState,
            taskStore = manager.taskStore,
            downloadBatchHostScheduling = wiring.downloadBatchHostScheduling,
            downloadBatchStartup = wiring.downloadBatchStartup,
            downloadBatchFinalizationLookup = wiring.downloadBatchFinalizationLookup
        )

        val ticket = checkNotNull(manager.downloadAdmissionGate.openTicketOrNull())
        assertFalse(recovery.recoverPendingResumableDownloadsLocked(context, "startup", emptySet(), ticket))

        assertNull(harness.fixture.state(cancelled.operationId))
        verifyNoInteractions(scheduling)
    }

    @Test
    fun `offline recovery without candidates preserves an active download card`() = runBlocking {
        val offline = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
        }
        val song = testSong(102L)
        val wasPaused = audio.operationRegistry.isNetworkPolicyPaused(song.stableKey())
        val prompt = manager.networkPolicy.currentInterruptionRequest
        val attempts = manager.taskStore.ensureDownloadTasks(listOf(song), DownloadStatus.DOWNLOADING)
        try {
            val active = checkNotNull(manager.taskStore.findTask(song.stableKey()))
            assertEquals(DownloadStatus.DOWNLOADING, active.status)

            val deferred = wiring.downloadNetworkPolicy.deferPendingDownloadRecoveryForNetworkPolicyIfNeeded(
                offline, "startup", checkNotNull(manager.downloadAdmissionGate.openTicketOrNull())
            )

            assertTrue(deferred.isEmpty())
            assertEquals(active, manager.taskStore.findTask(song.stableKey()))
            assertEquals(prompt, manager.networkPolicy.currentInterruptionRequest)
        } finally {
            if (!wasPaused) audio.operationRegistry.removeNetworkPolicyPaused(song.stableKey())
            manager.taskStore.removeDownloadTasks(attempts)
        }
    }

    @Test
    fun `a mobile data prompt update waits for the shared publication lock`() = runBlocking {
        policyState.publishInterruptionRequest(currentPrompt)
        val policy = policyWithNetworkCheck {}

        val update = policyState.interruptionRequestMutex.withLock {
            async(start = CoroutineStart.UNDISPATCHED) {
                policy.publishMobileDataDownloadInterruptionRequestIfNeeded(
                    context, TrafficNetworkType.MOBILE, 2, "startup",
                    authoritativeTaskCount = 2, networkGeneration = currentPrompt.networkGeneration
                )
            }.also { assertEquals(currentPrompt, policyState.currentInterruptionRequest) }
        }
        update.await()

        assertEquals(currentPrompt.copy(taskCount = 2), policyState.currentInterruptionRequest)
    }

    @Test
    fun `a stale zero count cannot dismiss a newer mobile data prompt`() = runBlocking {
        policyState.publishInterruptionRequest(currentPrompt)
        val newer = currentPrompt.copy(id = 2L, networkGeneration = 1L)
        var checks = 0
        val policy = policyWithNetworkCheck {
            // 发布前复查网络时，用户已关闭旧提示并收到新提示
            if (++checks == 2) {
                policyState.dismissInterruptionRequest()
                policyState.publishInterruptionRequest(newer)
            }
        }

        policy.publishMobileDataDownloadInterruptionRequestIfNeeded(
            context, TrafficNetworkType.MOBILE, 1, "startup",
            authoritativeTaskCount = 0, networkGeneration = currentPrompt.networkGeneration
        )

        assertEquals(newer, policyState.currentInterruptionRequest)
    }

    @Test
    fun `a pump wake exception after core commit returns false`() = runBlocking {
        val operation = request(testSong(103L))
        harness.fixture.upsert(operation, "CORE_COMMITTED")
        var wakeAttempted = false
        val triggers = recoveryTriggersForTest(this) {
            wakeAttempted = true
            error("pump unavailable")
        }

        assertFalse(triggers.wakeDownloadExecutionPumpAfterCoreCommitImpl(context))
        assertTrue(wakeAttempted)
        assertEquals("CORE_COMMITTED", harness.fixture.state(operation.operationId))
    }

    @Test
    fun `wifi releases eligible batches and clears retry deadlines before waking downloads`() = runTest {
        val waiting = fixture.createBatch(listOf(testSong(1L)))
        val newer = fixture.createBatch(listOf(testSong(2L)))
        for ((batch, generation) in listOf(waiting to 4L, newer to 6L)) {
            assertEquals(1, DownloadExecutionRoomStore.markBatchesNetworkWaiting(
                harness.context, listOf(batch), networkGeneration = generation, expectedNetworkGeneration = null
            ))
        }

        val operation = request(testSong(3L))
        fixture.upsert(operation, "RETRYABLE")
        fixture.rewrite(operation.operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }

        recover(NetworkCapabilities.TRANSPORT_WIFI) {
            assertEquals(DownloadBatchState.OPEN, fixture.batchStateBits(waiting))
            assertEquals(DownloadBatchState.OPEN or DownloadBatchState.NETWORK_WAIT, fixture.batchStateBits(newer))
            assertNull(fixture.row(operation.operationId).nextRetryAtMs)
        }
    }

    @Test
    fun `mobile recovery clears retry deadlines before waking downloads and keeps wifi restrictions`() = runTest {
        val waiting = fixture.createBatch(listOf(testSong(5L)))
        assertEquals(1, DownloadExecutionRoomStore.markBatchesNetworkWaiting(
            harness.context, listOf(waiting), networkGeneration = 4L, expectedNetworkGeneration = null
        ))
        val operation = request(testSong(4L), requiresWifiNetwork = false)
        fixture.upsert(operation, "RETRYABLE")
        fixture.rewrite(operation.operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }

        recover(NetworkCapabilities.TRANSPORT_CELLULAR) {
            assertNull(fixture.row(operation.operationId).nextRetryAtMs)
            assertEquals(DownloadBatchState.OPEN or DownloadBatchState.NETWORK_WAIT, fixture.batchStateBits(waiting))
        }
    }

    private suspend fun recover(transport: Int, atWake: suspend () -> Unit) {
        val context = harness.context.withValidatedNetwork(transport)
        var wakes = 0
        // 阻止共享 Worker 在断言前接管队列
        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            coroutineScope {
                val triggers = recoveryTriggersForTest(this) {
                    wakes++
                    runBlocking { atWake() }
                }
                if (transport == NetworkCapabilities.TRANSPORT_WIFI) {
                    assertTrue(triggers.onWifiBoundDownloadNetworkRestoredImpl(context, "wifi"))
                } else {
                    triggers.recoverPendingDownloadsForNetworkRestoredImpl(context, "mobile")
                }
            }
        }
        assertEquals(1, wakes)
    }

    private fun policyWithNetworkCheck(onCheck: () -> Unit) = DownloadNetworkPolicy(
        admission = manager.admission,
        batchRequests = manager.batchRequests,
        networkPolicy = policyState,
        networkPolicyPause = manager.networkPolicyPause,
        requestGenerationTracker = manager.requestGenerationTracker,
        taskStore = manager.taskStore,
        audioCancellation = audio.cancellation,
        audioNetworkRecovery = audio.networkRecovery,
        downloadTaskPresentationUpdates = dependencies.downloadTaskPresentationUpdates,
        downloadRecoveryTriggersPort = object : DownloadRecoveryTriggersPort {
            override fun onWifiBoundDownloadNetworkRestoredImpl(
                context: Context,
                reason: String,
                networkGeneration: Long
            ): Boolean {
                onCheck()
                return false
            }
        },
        downloadPendingRecovery = wiring.downloadPendingRecovery
    )
}
