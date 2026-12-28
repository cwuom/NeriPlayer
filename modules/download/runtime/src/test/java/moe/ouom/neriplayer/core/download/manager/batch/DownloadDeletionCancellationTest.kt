package moe.ouom.neriplayer.core.download.manager.batch

import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.DownloadTaskCancellationEntry
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.cleanup.DownloadedSongDeleteVisibility
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeleteFiles
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.wiring.buildDownloadTaskCancellation
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `durable cancellation waits for at most four operation snapshots at once`() = runTest(timeout = 10.seconds) {
        val cancellation = buildDownloadTaskCancellation(
            buildAudioDownloadCollaborators(), manager.catalogArtifacts, manager.clearCoordinator, manager.commitArtifacts
        )
        val entries = (1..9).map { DownloadTaskCancellationEntry("${directory.root.name}-$it", null, null) }
        val release = entries.associate { it.songKey to CompletableDeferred<Set<String>>() }
        val replacementStarted = CompletableDeferred<Unit>()
        // 延迟启动的快照只有在清理协程等待它时才会开始
        val snapshots = entries.associate { entry ->
            entry.songKey to async(start = CoroutineStart.LAZY) {
                if (release.values.any { it.isCompleted }) replacementStarted.complete(Unit)
                release.getValue(entry.songKey).await()
            }
        }
        val state = manager.downloadCancellation
        val job = launch { cancellation.cancelDownloadTasksDurably(harness.context, entries) }
        try {
            snapshots.forEach { (key, snapshot) -> check(state.putSnapshotJobIfAbsent(key, snapshot) == null) }
            testScheduler.runCurrent()
            val first = snapshots.filterValues { it.isActive }.keys
            assertEquals(4, first.size)
            release.getValue(first.first()).complete(emptySet())
            replacementStarted.await()
            testScheduler.runCurrent()
            assertEquals(4, snapshots.values.count { it.isActive })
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
