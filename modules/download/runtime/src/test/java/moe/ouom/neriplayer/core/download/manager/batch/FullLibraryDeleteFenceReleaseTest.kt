package moe.ouom.neriplayer.core.download.manager.batch

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.facade.StartupAttemptTestSupport
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class FullLibraryDeleteFenceReleaseTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val fence = PersistentDownloadClearFenceStore

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `startup replays a full delete after fence release without requeueing old transfers`() = runBlocking {
        val context = harness.context
        val old = request(testSong(93_082L))
        harness.fixture.upsert(old, "RETRYABLE")
        harness.fixture.rewrite(old.operationId) { it.copy(nextRetryAtMs = Long.MAX_VALUE) }
        FullDeleteTestSupport(harness).use { library ->
            persistFullLibraryDeleteFence()
            library.saveIntent()
            check(fence.clear(context))
            assertFalse(fence.hasPersistedFence(context))
            `when`(library.scan.restorePersistedDownloadedSongs(context)).thenAnswer {
                assertTrue(library.file.isFile)
                library.catalog.publishSongs(listOf(library.song))
                true
            }
            `when`(library.scan.persistConfirmedEmptyDownloadedSongsCatalog(context)).thenReturn(true)
            var wakes = 0

            withTimeout(10_000L) {
                StartupAttemptTestSupport(harness, library.scope, library.scan, library.recoveryIn(this))
                    .run(context) { wakes++ }
                assertEquals(listOf(library.song), library.catalog.songs.value)
            }

            assertEquals(0, wakes)
            assertEquals("RETRYABLE", harness.fixture.state(old.operationId))
            assertEquals(Long.MAX_VALUE, harness.fixture.row(old.operationId).nextRetryAtMs)
            assertEquals(listOf(DownloadClearPurpose.FULL_LIBRARY_DELETE to true), library.cancellations)
            assertFalse(library.file.exists())
            assertTrue(library.catalog.songs.value.isEmpty())
            assertFalse(library.intents.hasPending(context))
            assertFalse(fence.isActive(context))
        }
    }

    @Test
    fun `an audio file that cannot be deleted keeps its song and the intent`() = runBlocking {
        FullDeleteTestSupport(harness).use { library ->
            val songs = listOf(library.song)
            library.catalog.publishSongs(songs)
            library.keepAudioUndeletable()

            val result = library.deletion.deleteDownloadedSongsWithResultImpl(harness.context, songs, true)

            assertTrue(library.file.exists())
            assertEquals(songs, result.failedSongs)
            assertTrue(result.deletedSongs.isEmpty())
            assertTrue(library.intents.hasPending(harness.context))
        }
    }

    @Test
    fun `the final sweep preserves newly discovered files when the intent cannot be extended`() = runBlocking {
        FullDeleteTestSupport(harness).use { library ->
            val late = library.blockIntentUpdateAt(DownloadedSongDeletePhase.VERIFYING_REFERENCES)
            val songs = listOf(library.song)
            library.catalog.publishSongs(songs)

            val result = library.deletion.deleteDownloadedSongsWithResultImpl(harness.context, songs, true)

            assertFalse(library.file.exists())
            assertTrue(result.physicalCleanupPending)
            assertPreservedPair(late)
        }
    }

    @Test
    fun `replay preserves owned files when the intent cannot be extended`() = runBlocking {
        FullDeleteTestSupport(harness).use { library ->
            library.saveIntent()
            val late = library.blockIntentUpdateAt(DownloadedSongDeletePhase.READING_DELETE_PLAN)

            assertFalse(library.recovery.replayFullLibraryDeleteWithoutCatalog(harness.context))

            assertTrue(library.file.isFile)
            assertPreservedPair(late)
        }
    }

    private suspend fun assertPreservedPair(files: List<File>) {
        assertEquals("{", File(harness.context.filesDir, INTENT_FILE_NAME).readText())
        assertTrue(files.all(File::isFile))
        val plan = ManagedDownloadStorage.buildFullLibraryDeletePlan(harness.context)
        assertTrue(plan.snapshotComplete)
        assertTrue(plan.requestedReferences.containsAll(files.map { it.absolutePath }))
    }

    @Test
    fun `an intent without a fence starts cancellation of the active batch immediately`() = runBlocking {
        val song = testSong(93_081L)
        val batch = harness.fixture.createBatch(listOf(song))
        harness.fixture.enqueueBatchMembers(batch, listOf(song))
        FullDeleteTestSupport(harness).use { library ->
            library.saveIntent()
            val epoch = fence.currentEpoch(harness.context)
            assertFalse(fence.hasPersistedFence(harness.context))
            try {
                val job = harness.singleClearRound().requestAllDownloadTaskCancellation(
                    purpose = DownloadClearPurpose.FULL_LIBRARY_DELETE
                )
                assertTrue(fence.currentEpoch(harness.context) > epoch)
                job.awaitClearRound()
                assertEquals(DownloadBatchMemberTerminal.CANCELLED, harness.fixture.member(batch, song).terminalBits)
            } finally {
                harness.manager.clearSongCancelled(song.stableKey())
                harness.manager.invalidateDownloadRequestGenerations(setOf(song.stableKey()))
            }
        }
    }

    @Test
    fun `replay waits for outstanding provider writes even after cancellation returns`() {
        FullDeleteTestSupport(harness).use { library ->
            library.saveIntent()
            val release = CompletableDeferred<Unit>()
            library.clear.providerCleanupCoordinator.getOrStart(1L) {
                release.await()
                settledDownloadClear()
            }
            library.recovery.scheduleDeferredFullLibraryDeleteRecovery(harness.context)
            library.runRecovery()

            assertEquals(listOf(DownloadClearPurpose.FULL_LIBRARY_DELETE to true), library.cancellations)
            assertTrue(library.file.isFile)
            assertTrue(library.intents.hasPending(harness.context))
            assertFalse(library.clear.isDeferredFullDeleteRecoveryScheduled())
            release.complete(Unit)
            library.runReadyWork()
            assertTrue(library.clear.isDeferredFullDeleteRecoveryScheduled())
        }
    }

    @Test
    fun `a deferred full delete restores the song and schedules recovery after migration`() = runBlocking {
        FullDeleteTestSupport(harness).use { library ->
            val songs = listOf(library.song)
            library.catalog.publishSongs(songs)
            val lease = withTimeout(10_000L) { ManagedDownloadDirectoryMutationFence.closeAndDrain() }
            val result = lease.use {
                library.deletion.deleteDownloadedSongsWithResultImpl(harness.context, songs, deleteEntireLibrary = true)
            }

            assertTrue(result.physicalCleanupPending)
            assertEquals(songs, library.catalog.songs.value)
            assertTrue(library.file.isFile)
            assertTrue(library.intents.hasPending(harness.context))
            assertTrue(library.clear.isDeferredFullDeleteRecoveryScheduled())
        }
    }

    @Test
    fun `full deletion records the intent before hiding songs and keeps it if saving the empty catalog fails`() = runBlocking {
        FullDeleteTestSupport(harness).use { library ->
            `when`(library.scan.persistConfirmedEmptyDownloadedSongsCatalog(harness.context)).thenReturn(false)
            val songs = listOf(library.song)
            library.catalog.publishSongs(songs)
            val atHide = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                library.catalog.songs.first { it.isEmpty() }
                library.intents.read(harness.context)?.resolveSongs(songs)
            }
            val result = library.deletion.deleteDownloadedSongsWithResultImpl(
                harness.context, songs, deleteEntireLibrary = true
            )

            assertEquals(songs, withTimeout(10_000L) { atHide.await() })
            assertFalse(library.file.exists())
            verify(library.scan).persistConfirmedEmptyDownloadedSongsCatalog(harness.context)
            assertTrue(result.physicalCleanupPending)
            assertEquals(songs, library.intents.read(harness.context)?.resolveSongs(songs))
            assertTrue(library.clear.isDeferredFullDeleteRecoveryScheduled())
            withTimeout(10_000L) { ManagedDownloadDirectoryMutationFence.closeAndDrain().close() }
        }
    }

    @Test
    fun `in-process recovery releases a full delete fence whose intent is already cleared`() = runBlocking {
        val context = harness.context
        persistFullLibraryDeleteFence()

        // 进程内的非强制清空请求会复用 FULL 恢复流程，而不是走启动时的强制收敛
        harness.manager.requestAllDownloadTaskCancellation(DownloadClearPurpose.FULL_LIBRARY_DELETE)

        val released = withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
            while (fence.hasPersistedFence(context)) delay(POLL_MS)
            true
        } == true
        assertTrue("finished full delete must not keep blocking downloads", released)
        assertFalse(fence.isActive(context))
        assertFalse(fence.isBlocked(context, stableKey = SONG_KEY))
    }

    @Test
    fun `in-process recovery keeps the full delete fence while the intent is unreadable`() = runBlocking {
        val context = harness.context
        persistFullLibraryDeleteFence()
        File(context.filesDir, INTENT_FILE_NAME).writeText("not json")

        runFullLibraryDeleteRecovery()

        assertTrue(fence.hasPersistedFence(context))
        assertTrue(fence.isBlocked(context, stableKey = SONG_KEY))
    }

    @Test
    fun `full delete recovery leaves a task clear fence to its own recovery`() = runBlocking {
        val context = harness.context
        persistFence(DownloadClearPurpose.TASK_PROGRESS)

        runFullLibraryDeleteRecovery()

        assertTrue(fence.hasPersistedFence(context))
        assertEquals(DownloadClearPurpose.TASK_PROGRESS, fence.activePurpose(context))
    }

    private suspend fun runFullLibraryDeleteRecovery() {
        harness.manager.clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(harness.context)
        withTimeoutOrNull(RELEASE_TIMEOUT_MS) {
            while (harness.manager.downloadClear.isDeferredFullDeleteRecoveryScheduled()) delay(POLL_MS)
        }
        assertFalse(harness.manager.downloadClear.isDeferredFullDeleteRecoveryScheduled())
    }

    private fun persistFullLibraryDeleteFence() {
        persistFence(DownloadClearPurpose.FULL_LIBRARY_DELETE)
        check(fence.isBlocked(harness.context, stableKey = SONG_KEY))
    }

    private fun persistFence(purpose: DownloadClearPurpose) {
        val context = harness.context
        fence.beginClear(purpose)
        check(fence.activate(context))
        check(fence.activePurpose(context) == purpose)
    }

    private companion object {
        const val SONG_KEY = "netease:1"
        const val INTENT_FILE_NAME = "downloaded_song_delete_intent_v1.json"
        const val RELEASE_TIMEOUT_MS = 10_000L
        const val POLL_MS = 25L
    }
}
