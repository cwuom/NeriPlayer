package moe.ouom.neriplayer.core.download.manager.batch

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.DownloadTaskCancellationEntry
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.cleanup.DownloadedSongDeleteVisibility
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeleteFiles
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.wiring.buildDownloadTaskCancellation
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadDeletionCancellationTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() {
        harness.tearDown()
    }

    @Test
    fun `deletion cancels all active songs together and retains files while a writer is active`() = runBlocking {
        val songs = (1L..3L).map { testSong(it) }
        val keys = songs.mapTo(linkedSetOf()) { it.stableKey() }
        val targets = songs.map { song ->
            val audio = writeFormalAudio(harness.context, song)
            DownloadedSong(song.id, song.name, song.artist, song.album, audio.reference, audio.sizeBytes, 1L)
        }
        val visibility = DownloadedSongDeleteVisibility()
        val session = DownloadedSongDeleteSession(
            1L, targets, targets, keys, visibility.begin(targets), null,
            fullLibraryDelete = false, deleteIntentDurable = false
        )
        val active = mock(AudioDownloadOperationRegistry::class.java)
        keys.forEach { `when`(active.isSongDownloadActive(it)).thenReturn(true) }
        val cancellation = mock(DownloadTaskCancellation::class.java)
        val clear = mock(DownloadClearCoordinator::class.java)
        `when`(clear.awaitDownloadCancellationsSettled(keys)).thenReturn(setOf(keys.first()))
        val catalog = mock(DownloadCatalogDeletion::class.java)
        val deletion = DownloadCatalogDeleteFiles(
            active, catalog, manager.catalogPersistence, mock(DownloadCatalogPublication::class.java),
            manager.catalogScan, clear, manager.clearFence, manager.clearRecovery, manager.downloadedSongCatalog,
            manager.managedDownloadArtifactCoordinator, manager.taskStore, cancellation
        )

        val result = deletion.deleteDownloadedSongsOnIo(harness.context, session)

        verify(cancellation).requestDownloadTaskCancellation(keys)
        verifyNoMoreInteractions(cancellation)
        verify(catalog).updateDownloadedSongDeleteProgress(session, DownloadedSongDeletePhase.WAITING_FOR_DOWNLOADS)
        assertEquals(targets, result.failedSongs)
        assertTrue(result.deletedSongs.isEmpty())
        assertTrue(targets.all { File(it.filePath).isFile })
    }

    @Test
    fun `a settled cancellation wakes the queue only once even while still current`() = runTest {
        val key = testSong(94_201L).stableKey()
        val generation = 1L
        val state = DownloadCancellationState()
        state.markCancelled(key)
        state.markSnapshotResolved(key)
        // 已确认没有旧操作，清理结束后取消请求仍然有效
        val recovery = mock(DownloadCancellationRecovery::class.java)
        `when`(recovery.isCancellationCleanupStillCurrent(key, generation)).thenReturn(true)
        `when`(recovery.hasCancellationSnapshotBoundary(key)).thenReturn(true)
        `when`(recovery.captureCancellationOperationIds(harness.context, key)).thenReturn(emptySet())
        val scheduling = mock(DownloadScheduling::class.java)
        val audio = buildAudioDownloadCollaborators()
        val cancellation = DownloadTaskCancellation(
            manager.batchPresentation, recovery, manager.catalogArtifacts, manager.clearCoordinator,
            manager.commitArtifacts, state, manager.downloadRuntime, manager.downloadedSongDeletes,
            manager.requestGenerationTracker, scheduling, this, manager.taskStore,
            audio.cancellation, audio.operationRegistry
        )

        val job = launch { cancellation.runCancellationConvergence(harness.context, key, generation, emptySet()) }
        try {
            testScheduler.runCurrent()
            assertFalse(state.isCancelled(key))
            verify(scheduling).wakeDownloadExecutionPump(harness.context, "single_cancel_converged")
            verifyNoMoreInteractions(scheduling)
            assertTrue(job.isCompleted)
            assertFalse(job.isCancelled)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `durable cancellation waits for at most four operation snapshots at once`() = runBlocking {
        val cancellation = buildDownloadTaskCancellation(
            buildAudioDownloadCollaborators(), manager.catalogArtifacts, manager.clearCoordinator, manager.commitArtifacts
        )
        val entries = (1..9).map { DownloadTaskCancellationEntry("${directory.root.name}-$it", null, null) }
        val release = entries.associate { it.songKey to CompletableDeferred<Set<String>>() }
        val started = Channel<String>(Channel.UNLIMITED)
        val waiting = AtomicInteger()
        val mostWaiting = AtomicInteger()
        // 延迟启动的快照只有在清理协程等待它时才会开始
        val snapshots = release.mapValues { (key, result) ->
            async(start = CoroutineStart.LAZY) {
                mostWaiting.accumulateAndGet(waiting.incrementAndGet(), ::maxOf)
                started.send(key)
                result.await().also { waiting.decrementAndGet() }
            }
        }
        val state = manager.downloadCancellation
        snapshots.forEach { (key, snapshot) -> check(state.putSnapshotJobIfAbsent(key, snapshot) == null) }
        val job = launch { cancellation.cancelDownloadTasksDurably(harness.context, entries) }
        try {
            withTimeout(10_000L) {
                val queue = ArrayDeque(List(4) { started.receive() })
                // 每放行一个，才轮到下一个
                repeat(entries.size - 4) {
                    release.getValue(queue.removeFirst()).complete(emptySet())
                    queue.add(started.receive())
                }
            }
            assertEquals(4, mostWaiting.get())
        } finally {
            job.cancelAndJoin()
            snapshots.forEach { (key, snapshot) ->
                state.removeSnapshotJob(key, snapshot)
                state.clearSnapshotResolved(key)
                snapshot.cancelAndJoin()
            }
        }
    }
}
