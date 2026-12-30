package moe.ouom.neriplayer.core.download.manager.batch

import android.content.SharedPreferences
import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearOwnership
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.TerminalCleanupFixture
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceDeferredException
import moe.ouom.neriplayer.core.download.resource.DownloadStorageSpaceFailureKind
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.root.DownloadDirectoryGrants
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttemptFailure
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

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

    private fun attemptFailure(cancelled: Boolean): AudioDownloadAttemptFailure {
        val registry = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
        val progress = AudioDownloadProgressStore(2)
        return with(AudioDownloadManager) {
            val batch = AudioDownloadCancellation(registry, progress, hlsResumeStore)
            if (cancelled) batch.cancelDownload()
            AudioDownloadAttemptFailure(
                batch, mock(AudioDownloadProgressPublisher::class.java), retrySignal,
                references, httpClient, registry, progress, hlsResumeStore
            )
        }
    }

    @Test
    fun `a provider out of space error requests cancellation of every download`() = runBlocking {
        val song = testSong(93_103L)
        val failure = attemptFailure(cancelled = false)
        val error = runCatching {
            failure.handleDownloadAttemptFailure(
                harness.context, song, null, null, "full-disk", false,
                DownloadExecutionAttemptState(), IOException("ENOSPC")
            )
        }.exceptionOrNull()

        check(error is DownloadStorageSpaceDeferredException)
        assertEquals(DownloadStorageSpaceFailureKind.PROVIDER_FAILURE, error.failureKind)
        assertTrue(error.cancelAllDownloads)
    }

    @Test
    fun `a cancelled attempt and its song cleanup scan pending files only once`() = runBlocking {
        val song = testSong(93_101L)
        val key = song.stableKey()
        usedSongKeys += key
        val context = harness.context
        val card = PieDocumentsProvider.insert(directory.newFolder("card"))
        val previous = ManagedDownloadStorage.configuredDirectoryUri()
        val hadGrant = context.contentResolver.persistedUriPermissions.any { it.uri == card.tree }
        var scans = 0
        card.afterListing = { scans++ }
        val state = DownloadExecutionAttemptState()
        val failure = attemptFailure(cancelled = true)
        if (!hadGrant) DownloadDirectoryGrants.take(context, card.tree)
        try {
            ManagedDownloadStorage.updateConfiguredTreeUri(card.tree.toString())
            val cancelled = runCatching {
                failure.handleDownloadAttemptFailure(
                    context, song, null, null, "cancel-once", false, state, CancellationException()
                )
            }.exceptionOrNull()
            check(cancelled is CancellationException)
            assertEquals(1, scans)

            val propagated = runCatching {
                failure.handleDownloadSongFailure(
                    context, song, key, "cancel-once", null, state, cancelled
                )
            }.exceptionOrNull()
            assertTrue(propagated is CancellationException)
            assertEquals(1, scans)
        } finally {
            card.afterListing = {}
            ManagedDownloadStorage.updateConfiguredTreeUri(previous)
            ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
            if (!hadGrant) DownloadDirectoryGrants.release(context, card.tree.toString())
        }
    }

    @Test
    fun `a song cancellation leaves the cancellation marker to its durable clear owner`() = runBlocking {
        val song = testSong(93_102L)
        val key = song.stableKey()
        usedSongKeys += key
        val fence = PersistentDownloadClearFenceStore
        val epoch = harness.beginTaskClear()
        try {
            assertTrue(fence.activate(harness.context))
            assertTrue(fence.setOwnership(harness.context, epoch, DownloadClearOwnership(setOf("owned"))))
            manager.downloadCancellation.markCancelled(key)

            val error = runCatching {
                AudioDownloadManager.failure.handleDownloadSongFailure(
                    harness.context, song, key, "owned", null, DownloadExecutionAttemptState(),
                    CancellationException()
                )
            }.exceptionOrNull()

            assertTrue(error is CancellationException)
            assertTrue(manager.isSongCancelled(key))
        } finally {
            fence.clear(harness.context)
        }
    }

    @After
    fun tearDown() {
        usedSongKeys.forEach(manager::clearSongCancelled)
        manager.invalidateDownloadRequestGenerations(usedSongKeys)
        harness.tearDown()
    }

    @Test
    fun `a failed fence write leaves the batch and its members open`() = runBlocking {
        val song = testSong(93_071L)
        val batch = harness.fixture.createBatch(listOf(song))
        val before = harness.fixture.batchStateBits(batch)
        val failedRetry = mock(DownloadClearFence::class.java) { false }
        val clear = harness.singleClearRound(retryFence = failedRetry)
        val preferences = mock(SharedPreferences::class.java)
        `when`(preferences.edit()).thenReturn(mock(SharedPreferences.Editor::class.java, RETURNS_SELF))
        harness.fencePreferences = preferences
        try {
            clear.requestAllDownloadTaskCancellation(forceConvergence = true).awaitClearRound()
        } finally {
            harness.fencePreferences = null
        }

        assertEquals(before, harness.fixture.batchStateBits(batch))
        assertEquals(DownloadBatchMemberTerminal.NONE, harness.fixture.member(batch, song).terminalBits)
        assertFalse(PersistentDownloadClearFenceStore.isTaskClearActive(harness.context))
    }

    @Test
    fun `a previous provider cleanup keeps cancelled operations and their fence until the next round`() = runBlocking {
        val song = testSong(93_072L)
        usedSongKeys += song.stableKey()
        val operation = request(song)
        harness.fixture.upsert(operation, "QUEUED", createdAtMs = 1L)
        val clear = harness.singleClearRound()
        val release = CompletableDeferred<Unit>()
        val previous = coordinator.getOrStart(key = -1L) {
            release.await()
            settled()
        }
        try {
            clear.requestAllDownloadTaskCancellation(forceConvergence = true).awaitClearRound()

            assertEquals("CANCELLED", harness.fixture.state(operation.operationId))
            assertTrue(PersistentDownloadClearFenceStore.hasPersistedFence(harness.context))
        } finally {
            release.complete(Unit)
            withTimeout(10_000L) { previous.operation.await() }
        }

        clear.requestAllDownloadTaskCancellation(forceConvergence = true).awaitClearRound()
        assertNull(harness.fixture.state(operation.operationId))
        assertFalse(PersistentDownloadClearFenceStore.hasPersistedFence(harness.context))
    }
    @Test
    fun `cancelling an artifact release outside a clear propagates without a warning`() = runBlocking {
        val song = testSong(93_021L)
        val leases = mock(ManagedDownloadArtifactCoordinator::class.java)
        val artifacts = DownloadCatalogArtifacts(manager.executionState, leases)
        val cancellation = CancellationException("release cancelled")
        `when`(leases.settleLeaseAnyRoot(
            harness.context, song, "held", ManagedDownloadArtifactState.CANCELLED, "USER_CANCELLED"
        )).thenThrow(cancellation)
        assertFalse(PersistentDownloadClearFenceStore.isActive(harness.context))
        val before = ShadowLog.getLogs().size

        val failure = runCatching {
            artifacts.releaseDownloadArtifactClaim(harness.context, song, "held")
        }.exceptionOrNull()

        assertSame(cancellation, failure)
        assertFalse(ShadowLog.getLogs().drop(before).any { it.type >= Log.WARN && it.throwable === cancellation })
    }
    @Test
    fun `a failed single cancellation wakes the cleanup journal even without a new filename`() = runTest {
        val cleanup = TerminalCleanupFixture(harness.context, this)
        val operation = request(testSong(93_081L))
        harness.fixture.upsert(operation, "CANCELLED")
        cleanup.record()
        val root = ManagedDownloadRootResolver.defaultRootDirectory(cleanup.context)
        assertTrue(root.createNewFile())

        assertFalse(cleanup.artifacts.cleanupCancelledPendingDownloadArtifacts(
            cleanup.context, operation.song, operation.operationId
        ))
        cleanup.awaitCleanup()
        assertTrue(cleanup.pendingNames().isEmpty())

        assertTrue(root.delete())
        cleanup.record()
        assertTrue(cleanup.artifacts.cleanupCancelledPendingDownloadArtifacts(
            cleanup.context, operation.song, operation.operationId
        ))
        cleanup.awaitCleanup()
        assertEquals(listOf("song.mp3"), cleanup.pendingNames())
    }

    @Test
    fun `a failed batch cancellation reports every affected operation and wakes the cleanup journal`() = runTest {
        val cleanup = TerminalCleanupFixture(harness.context, this)
        val requests = listOf(93_082L, 93_083L).map { request(testSong(it)) }
        val generations = requests.flatMap { operation ->
            harness.fixture.upsert(operation, "CANCEL_REQUESTED")
            val key = operation.song.stableKey().also(usedSongKeys::add)
            harness.captureCancellation(key).toList()
        }.toMap()
        cleanup.record()
        assertTrue(ManagedDownloadRootResolver.defaultRootDirectory(cleanup.context).createNewFile())

        val outcome = cleanup.artifacts.cleanupCancelledPendingDownloadArtifacts(
            cleanup.context, requests, generations
        )
        cleanup.awaitCleanup()

        assertEquals(requests.size, outcome.failedCount)
        assertTrue(cleanup.pendingNames().isEmpty())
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
