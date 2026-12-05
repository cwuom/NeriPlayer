package moe.ouom.neriplayer.core.download.manager.batch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.data.identity.stableKey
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 锁定 cancelDownloadTasksInBackground 各阶段的现有行为，结构拆分前后结果必须一致
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GlobalDownloadManagerClearSettlementCharacterizationTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager
    private val coordinator get() = manager.downloadClear.providerCleanupCoordinator
    private val usedSongKeys = linkedSetOf<String>()

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        usedSongKeys.forEach(manager::clearSongCancelled)
        manager.invalidateDownloadRequestGenerations(usedSongKeys)
        harness.tearDown()
    }

    @Test
    fun `inactive fence settles immediately without touching artifacts`() = runBlocking {
        val key = songKey(93_001L)
        val workingFile = harness.workingFile("inactive")

        val settlement = manager.clearCoordinator.cancelDownloadTasksInBackground(
            context = harness.context,
            tasks = emptyList(),
            batchJobs = emptyList(),
            additionalSongKeys = setOf(key),
            cancellationGenerations = harness.captureCancellation(key),
            workingFilesBySongKey = mapOf(key to listOf(workingFile))
        )

        assertEquals(settled(), settlement)
        assertTrue("fence 未激活时不能删除工作文件", workingFile.exists())
        assertNull(coordinator.activeOrNull())
    }

    @Test
    fun `provider cleanup deletes only working files still owned by this clear`() = runBlocking {
        harness.beginTaskClear()
        val currentKey = songKey(93_011L)
        val newRequestSong = testSong(93_012L)
        val newRequestKey = newRequestSong.stableKey()
        usedSongKeys += newRequestKey
        val generations = harness.captureCancellation(currentKey)
        // 新请求在清空捕获之后登记了代次，旧清空不能再处理它
        manager.requestGenerationTracker.begin(listOf(newRequestSong))
        val currentFile = harness.workingFile("current")
        val newRequestFile = harness.workingFile("new-request")

        val settlement = withTimeout(10_000L) {
            manager.clearCoordinator.cancelDownloadTasksInBackground(
                context = harness.context,
                tasks = emptyList(),
                batchJobs = emptyList(),
                additionalSongKeys = setOf(currentKey, newRequestKey),
                cancellationGenerations = generations + (newRequestKey to null),
                workingFilesBySongKey = mapOf(
                    currentKey to listOf(currentFile),
                    newRequestKey to listOf(newRequestFile)
                )
            )
        }

        assertEquals(settled(), settlement)
        assertFalse("本轮 owner 的工作文件必须删除", currentFile.exists())
        assertTrue("新请求接管的工作文件不能被旧清空删除", newRequestFile.exists())
        assertTrue(manager.isSongCancelled(currentKey))
        assertFalse(manager.isSongCancelled(newRequestKey))
        assertNull("同 epoch 清理完成后要被确认", coordinator.activeOrNull())
    }

    @Test
    fun `full library delete skips provider artifact cleanup`() = runBlocking {
        harness.beginTaskClear()
        val key = songKey(93_021L)
        val workingFile = harness.workingFile("full-delete")

        val settlement = withTimeout(10_000L) {
            manager.clearCoordinator.cancelDownloadTasksInBackground(
                context = harness.context,
                tasks = emptyList(),
                batchJobs = emptyList(),
                additionalSongKeys = setOf(key),
                cancellationGenerations = harness.captureCancellation(key),
                workingFilesBySongKey = mapOf(key to listOf(workingFile)),
                skipProviderArtifactCleanup = true
            )
        }

        assertEquals(settled(), settlement)
        assertTrue("全库删除由快照删除收尾，这里不能逐个删除工作文件", workingFile.exists())
        assertNull(coordinator.activeOrNull())
    }

    @Test
    fun `earlier epoch provider cleanup defers the round until it completes`() = runBlocking {
        val epoch = harness.beginTaskClear()
        val key = songKey(93_031L)
        val operationSong = testSong(93_032L)
        usedSongKeys += operationSong.stableKey()
        val generations = harness.captureCancellation(key)
        val workingFile = harness.workingFile("earlier-epoch")
        val release = CompletableDeferred<Unit>()
        val earlier = coordinator.getOrStart(key = epoch - 1L) {
            release.await()
            settled()
        }

        val deferred = manager.clearCoordinator.cancelDownloadTasksInBackground(
            context = harness.context,
            tasks = emptyList(),
            batchJobs = emptyList(),
            additionalSongKeys = setOf(key),
            cancellationGenerations = generations,
            operationRequests = listOf(request(operationSong)),
            executionOperationIds = emptySet(),
            workingFilesBySongKey = mapOf(key to listOf(workingFile))
        )

        assertTrue(deferred.providerCleanupInFlight)
        assertEquals(setOf(key, operationSong.stableKey()), deferred.residualPendingArtifactSongKeys)
        assertEquals(2, deferred.residualPendingArtifactCount)
        assertTrue(workingFile.exists())
        assertTrue(earlier === coordinator.activeOrNull())

        release.complete(Unit)
        earlier.operation.await()
        val settlement = withTimeout(10_000L) {
            manager.clearCoordinator.cancelDownloadTasksInBackground(
                context = harness.context,
                tasks = emptyList(),
                batchJobs = emptyList(),
                additionalSongKeys = setOf(key),
                cancellationGenerations = generations,
                workingFilesBySongKey = mapOf(key to listOf(workingFile))
            )
        }

        assertEquals(settled(), settlement)
        assertFalse(workingFile.exists())
        assertNull(coordinator.activeOrNull())
    }

    @Test
    fun `same epoch provider cleanup over budget is collected by a later round`() = runBlocking {
        val epoch = harness.beginTaskClear()
        val key = songKey(93_041L)
        val release = CompletableDeferred<Unit>()
        val residual = DownloadClearSettlement(
            activeSongKeys = emptySet(),
            activeOperationIds = emptySet(),
            batchJobsSettled = true,
            residualWorkingSongKeys = setOf(key)
        )
        val running = coordinator.getOrStart(key = epoch) {
            release.await()
            residual
        }

        val overBudget = manager.clearCoordinator.cancelDownloadTasksInBackground(
            context = harness.context,
            tasks = emptyList(),
            batchJobs = emptyList(),
            additionalSongKeys = setOf(key)
        )

        assertTrue(overBudget.providerCleanupInFlight)
        assertEquals(setOf(key), overBudget.residualPendingArtifactSongKeys)
        assertEquals(1, overBudget.residualPendingArtifactCount)
        assertTrue("超时只解除调用方，清理协程继续运行", running.operation.isActive)

        release.complete(Unit)
        val collected = manager.clearCoordinator.cancelDownloadTasksInBackground(
            context = harness.context,
            tasks = emptyList(),
            batchJobs = emptyList(),
            additionalSongKeys = setOf(key)
        )

        assertEquals(residual, collected)
        assertNull(coordinator.activeOrNull())
    }

    @Test
    fun `directory mutation keeps every artifact for the next round`() = runBlocking {
        harness.beginTaskClear()
        val key = songKey(93_051L)
        val workingFile = harness.workingFile("directory-mutation")
        val mutation = ManagedDownloadDirectoryMutationFence.closeAndDrain()
        val settlement = try {
            manager.clearCoordinator.cancelDownloadTasksInBackground(
                context = harness.context,
                tasks = emptyList(),
                batchJobs = emptyList(),
                additionalSongKeys = setOf(key),
                cancellationGenerations = harness.captureCancellation(key),
                workingFilesBySongKey = mapOf(key to listOf(workingFile)),
                awaitProviderCleanup = false
            )
        } finally {
            mutation.close()
        }

        assertEquals(
            DownloadClearSettlement(
                activeSongKeys = emptySet(),
                activeOperationIds = emptySet(),
                batchJobsSettled = true,
                residualPendingArtifactSongKeys = setOf(key),
                residualPendingArtifactCount = 1
            ),
            settlement
        )
        assertTrue(workingFile.exists())
    }

    @Test
    fun `unsettled batch job blocks physical cleanup`() = runBlocking {
        harness.beginTaskClear()
        val key = songKey(93_061L)
        val workingFile = harness.workingFile("batch-job")
        val batchJob = Job()

        val settlement = try {
            manager.clearCoordinator.cancelDownloadTasksInBackground(
                context = harness.context,
                tasks = emptyList(),
                batchJobs = listOf(batchJob),
                additionalSongKeys = setOf(key),
                cancellationGenerations = harness.captureCancellation(key),
                workingFilesBySongKey = mapOf(key to listOf(workingFile)),
                awaitProviderCleanup = false
            )
        } finally {
            batchJob.cancel()
        }

        assertEquals(
            DownloadClearSettlement(
                activeSongKeys = emptySet(),
                activeOperationIds = emptySet(),
                batchJobsSettled = false
            ),
            settlement
        )
        assertTrue("执行未退出前不能进入物理清理", workingFile.exists())
        assertTrue(PersistentDownloadClearFenceStore.isTaskClearActive(harness.context))
    }

    private fun songKey(id: Long): String = testSong(id).stableKey().also(usedSongKeys::add)

    private fun settled() = DownloadClearSettlement(
        activeSongKeys = emptySet(),
        activeOperationIds = emptySet(),
        batchJobsSettled = true
    )
}
