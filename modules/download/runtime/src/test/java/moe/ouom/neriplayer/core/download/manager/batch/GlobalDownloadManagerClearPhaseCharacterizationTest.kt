package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility.ClearPhase
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility.ClearProgress
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearOwnership
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearProgressStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClear
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClearConvergence
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_HARD_DEADLINE_MS
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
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
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 锁定清空流程在 owner 捕获、快速阶段、硬截止和持久进度上的现有行为
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GlobalDownloadManagerClearPhaseCharacterizationTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager
    private val context: Context get() = harness.context
    private val gate get() = manager.downloadAdmissionGate
    private val visibility get() = manager.downloadClear.visibility
    private val progressStore = PersistentDownloadClearProgressStore
    private val usedSongKeys = linkedSetOf<String>()

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        usedSongKeys.forEach(manager::clearSongCancelled)
        harness.tearDown()
    }

    private fun CoroutineScope.clearWithoutTransfers(
        state: DownloadClearState<DownloadClearSettlement>,
        tasks: DownloadTaskStore,
        publication: DownloadCatalogPublication
    ): DownloadTaskClear {
        val admission = DownloadAdmissionGate()
        val fence = DownloadClearFence(manager.clearCoordinator, admission, state, tasks)
        return DownloadTaskClear(
            DownloadBatchPresentationRegistry(), publication,
            manager.clearCoordinator, fence, DownloadClearProgress(state) { context },
            mock(DownloadClearRecovery::class.java), admission, state,
            DownloadNetworkPolicyState(), DownloadProgressCheckpointState(),
            mock(DownloadScheduling::class.java), this, tasks,
            mock(DownloadTaskClearConvergence::class.java, Answer { false })
        )
    }

    @Test
    fun `cancellation after fence release ends the clearing banner and lets the same song appear again`() = runBlocking {
        val song = testSong(94_101L)
        val tasks = DownloadTaskStore(manager.scope, 0L)
        val state = DownloadClearState<DownloadClearSettlement>(this)
        val publication = mock(DownloadCatalogPublication::class.java)
        // 栅栏释放后才取消，仍有持久清空任务时横幅本就应该保留
        doThrow(CancellationException("reconcile cancelled")).`when`(publication)
            .scheduleCatalogReconcile(context, forceRefresh = true)
        val clear = clearWithoutTransfers(state, tasks, publication)
        val previous = requireNotNull(tasks.prepareDownloadTask(song))

        val job = clear.requestAllDownloadTaskCancellation(forceConvergence = true)
        assertTrue(state.visibility.isClearing.value)
        assertTrue(tasks.currentTasks().isEmpty())
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(PersistentDownloadClearFenceStore.isTaskProgressActive(context))
        assertFalse(state.visibility.isClearing.value)
        assertNull(state.visibility.progress.value)
        val next = requireNotNull(tasks.prepareDownloadTask(song))
        assertTrue(next > previous)
        assertEquals(next, tasks.findTask(song.stableKey())?.attemptId)
    }

    @Test
    fun `global clear keeps its fence until the batch cancellation commits`() = runBlocking {
        val fixture = harness.fixture
        val song = testSong(94_100L)
        val batch = fixture.createBatch(listOf(song))
        val sql = fixture.database.openHelper.writableDatabase
        val clear = clearWithoutTransfers(
            DownloadClearState(this), DownloadTaskStore(manager.scope, 1L), mock(DownloadCatalogPublication::class.java)
        )
        sql.execSQL(
            "CREATE TRIGGER block_cancel BEFORE UPDATE OF state_bits ON download_batch " +
                "WHEN NEW.state_bits = ${DownloadBatchState.CANCELLED} " +
                "BEGIN SELECT RAISE(ABORT, 'disk'); END"
        )
        try {
            clear.requestAllDownloadTaskCancellation(forceConvergence = true).join()
            assertTrue(fixture.batchStateBits(batch) and DownloadBatchState.CLEARING != 0)
            assertTrue(PersistentDownloadClearFenceStore.hasPersistedFence(context))
        } finally {
            sql.execSQL("DROP TRIGGER block_cancel")
            clear.requestAllDownloadTaskCancellation(forceConvergence = true).join()
        }
        assertEquals(DownloadBatchState.CANCELLED, fixture.batchStateBits(batch))
        assertFalse(PersistentDownloadClearFenceStore.hasPersistedFence(context))
    }

    @Test
    fun `ownership capture keeps only operations created before the clear started`() = runBlocking {
        val before = testSong(94_001L)
        val after = testSong(94_002L)
        harness.fixture.upsert(request(before), "QUEUED", createdAtMs = 1_000L)
        harness.fixture.upsert(request(after), "QUEUED", createdAtMs = 3_000L)

        val capture = captureDownloadClearOwnership(context, clearStartedAtMs = 2_000L)
        val unbounded = captureDownloadClearOwnership(context, clearStartedAtMs = 0L)

        assertEquals(setOf("op-94001"), capture.operationIds)
        assertEquals(setOf(before.stableKey()), capture.stableKeys)
        assertTrue(capture.pendingWorkingDownloads.isEmpty())
        assertEquals(setOf("op-94001", "op-94002"), unbounded.operationIds)
    }

    @Test
    fun `fast clear phase records durable cancellation for owners and persists progress`() = runBlocking {
        val song = testSong(94_011L)
        val key = song.stableKey().also(usedSongKeys::add)
        val operation = request(song)
        harness.fixture.upsert(operation, "QUEUED")
        // 先打开数据库，首次建库耗时不属于快速阶段的交互预算
        DownloadExecutionRoomStore.listOperationIdentitiesForStableKeys(context, setOf(key))
        val token = gate.beginClear()
        try {
            visibility.begin(token, affectedItemCount = 1)

            val completed = manager.clearCoordinator.runFastTaskClearPhase(
                context = context,
                token = token,
                visibleTasks = emptyList(),
                ownerStableKeys = listOf(" $key ", " ")
            )

            assertTrue("快速阶段应在交互预算内完成", completed)
            assertTrue(manager.isSongCancelled(key))
            assertEquals("CANCEL_REQUESTED", harness.fixture.state(operation.operationId))
            val expected = ClearProgress(
                phase = ClearPhase.CLEANING,
                completedSteps = 2,
                totalSteps = 4,
                affectedItemCount = 1,
                completedItemCount = 1,
                totalItemCount = 1
            )
            assertEquals(expected, visibility.progress.value)
            assertEquals(expected, progressStore.read(context))
        } finally {
            visibility.finish(token)
            gate.releaseFailedClear(token)
        }
    }

    @Test
    fun `fast clear phase leaves persistence to the caller when asked`() = runBlocking {
        val key = testSong(94_012L).stableKey().also(usedSongKeys::add)
        val token = gate.beginClear()
        try {
            visibility.begin(token)

            manager.clearCoordinator.runFastTaskClearPhase(
                context = context,
                token = token,
                visibleTasks = emptyList(),
                ownerStableKeys = listOf(key),
                persistProgress = false
            )

            assertTrue(manager.isSongCancelled(key))
            assertNull(progressStore.read(context))
        } finally {
            visibility.finish(token)
            gate.releaseFailedClear(token)
        }
    }

    @Test
    fun `hard deadline escalates an expired task clear once per epoch`() = runBlocking {
        val key = testSong(94_021L).stableKey().also(usedSongKeys::add)
        val ownedOperationId = "op-deadline-owned"
        val otherOperationId = "op-deadline-other"
        val coordinator = manager.assetEnrichmentCoordinator
        val previousEscalatedEpoch = manager.downloadClear.lastEscalatedTaskClearEpoch()
        try {
            assertFalse("没有任务清空时不能升级", manager.clearRecovery.escalateExpiredTaskClear(context))
            val ownership = DownloadClearOwnership(setOf(ownedOperationId), setOf(key))
            val epoch = PersistentDownloadClearFenceStore.beginClear(
                DownloadClearPurpose.TASK_PROGRESS,
                ownership
            )
            assertTrue(PersistentDownloadClearFenceStore.activate(context, ownership))
            assertTrue(PersistentDownloadClearFenceStore.setOwnership(context, epoch, ownership))
            assertFalse("未到硬截止时不能升级", manager.clearRecovery.escalateExpiredTaskClear(context))

            val owned = startEnrichment(ownedOperationId)
            val other = startEnrichment(otherOperationId)
            expireTaskClearDeadline()

            assertTrue(manager.clearRecovery.escalateExpiredTaskClear(context))
            withTimeout(2_000L) { owned.join() }
            assertTrue("只停止已捕获 owner 的执行", owned.isCancelled)
            assertTrue(other.isActive)
            assertEquals(epoch, manager.downloadClear.lastEscalatedTaskClearEpoch())

            awaitEnrichmentReleased(ownedOperationId)
            val replacement = startEnrichment(ownedOperationId)
            assertTrue(manager.clearRecovery.escalateExpiredTaskClear(context))
            assertTrue("同一 epoch 只升级一次", replacement.isActive)
        } finally {
            coordinator.cancelAndJoin(setOf(ownedOperationId, otherOperationId))
            manager.downloadClear.restoreLastEscalatedTaskClearEpochForTest(previousEscalatedEpoch)
        }
    }

    @Test
    fun `clear progress persists only for the owning token and restores after restart`() {
        val owner = gate.beginClear()
        val follower = gate.beginClear()
        val saved = try {
            assertFalse(follower.ownsClear)
            visibility.begin(owner, affectedItemCount = 3, totalItemCount = 3)
            visibility.update(
                token = owner,
                phase = ClearPhase.CLEANING,
                completedSteps = 2,
                affectedItemCount = 3,
                completedItemCount = 1,
                totalItemCount = 3
            )
            manager.clearProgress.persistDownloadClearProgress(context, follower)
            assertNull("非 owner 不能覆盖持久进度", progressStore.read(context))
            manager.clearProgress.persistDownloadClearProgress(context, owner)
            visibility.progress.value.also { progress ->
                assertEquals(progress, progressStore.read(context))
            }
        } finally {
            visibility.finish(owner)
            gate.releaseFailedClear(owner)
        }

        // 进程重启后由新的 owner 从持久进度恢复横幅
        val restarted = gate.beginClear()
        try {
            visibility.begin(restarted)
            manager.clearProgress.restoreDownloadClearProgress(context, restarted)
            assertEquals(saved, visibility.progress.value)
            clearPersistedDownloadClearProgress(context)
            assertNull(progressStore.read(context))
        } finally {
            visibility.finish(restarted)
            gate.releaseFailedClear(restarted)
        }
    }

    @Test
    fun `settlement progress counts residual work against the high water total`() {
        val token = gate.beginClear()
        try {
            visibility.begin(token, affectedItemCount = 10, totalItemCount = 10)

            manager.clearProgress.updateDownloadClearSettlementProgress(
                context = context,
                token = token,
                affectedItemCount = 4,
                settlement = DownloadClearSettlement(
                    activeSongKeys = setOf("a"),
                    activeOperationIds = setOf("op-a"),
                    batchJobsSettled = false,
                    residualWorkingSongKeys = setOf("a", "b"),
                    residualPendingArtifactSongKeys = setOf("c"),
                    residualPendingArtifactCount = 2
                )
            )

            // 剩余 = max(待清理产物 2, 残留歌曲 3 + 活动 operation 1 + 未收敛批量协程 1)
            val expected = ClearProgress(
                phase = ClearPhase.CLEANING,
                completedSteps = 2,
                totalSteps = 4,
                affectedItemCount = 10,
                completedItemCount = 5,
                totalItemCount = 10
            )
            assertEquals(expected, visibility.progress.value)
            assertEquals(expected, progressStore.read(context))
        } finally {
            visibility.finish(token)
            gate.releaseFailedClear(token)
        }
    }

    @Test
    fun `progress reporter publishes and persists the first and final counts`() {
        val token = gate.beginClear()
        try {
            visibility.begin(token, affectedItemCount = 20)
            val report = manager.clearProgress.createDownloadClearProgressReporter(token, affectedItemCount = 20)

            report(1, 20)
            assertEquals(1, visibility.progress.value?.completedItemCount)
            assertEquals(1, progressStore.read(context)?.completedItemCount)

            report(25, 20)
            assertEquals(20, visibility.progress.value?.completedItemCount)
            assertEquals(20, progressStore.read(context)?.completedItemCount)
            assertEquals(20, progressStore.read(context)?.totalItemCount)
        } finally {
            visibility.finish(token)
            gate.releaseFailedClear(token)
        }
    }

    private suspend fun startEnrichment(operationId: String): Job {
        val started = CompletableDeferred<Unit>()
        val job = manager.assetEnrichmentCoordinator.enqueue(operationId) {
            started.complete(Unit)
            awaitCancellation()
        }
        withTimeout(2_000L) { started.await() }
        return job
    }

    private suspend fun awaitEnrichmentReleased(operationId: String) {
        withTimeout(2_000L) {
            while (manager.assetEnrichmentCoordinator.isActive(operationId)) {
                delay(10L)
            }
        }
    }

    private fun expireTaskClearDeadline() {
        val expiredAtMs = System.currentTimeMillis() - DOWNLOAD_CLEAR_HARD_DEADLINE_MS - 1L
        assertTrue(
            context.getSharedPreferences(
                DownloadClearTestHarness.FENCE_PREFERENCES,
                Context.MODE_PRIVATE
            ).edit().putLong("requested_at_ms", expiredAtMs).commit()
        )
    }
}
