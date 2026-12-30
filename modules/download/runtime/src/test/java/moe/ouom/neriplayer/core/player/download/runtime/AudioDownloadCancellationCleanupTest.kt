package moe.ouom.neriplayer.core.player.download.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.DownloadCoreCommitTracker
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.execution.DownloadCoreCommitPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** 取消有两个入口：一次尝试失败时，和整首歌的下载结束时。两边清理的东西一样，只有是否重复清理不同 */
@RunWith(AndroidJUnit4::class)
class AudioDownloadCancellationCleanupTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val harness by lazy { DownloadClearTestHarness(directory) }
    private val song = SongItem(71L, "Cancelled", "Artist", "Album", 0L, 0L, null)
    private val songKey = song.stableKey()
    private val failure = AudioDownloadManager.failure

    @Before
    fun setUp() {
        harness.setUp()
        AudioDownloadManager.operationRegistry.beginSongDownloadOperation(songKey, OPERATION, null)
    }

    @After
    fun tearDown() {
        AudioDownloadManager.operationRegistry.removeNetworkPolicyPaused(songKey)
        AudioDownloadManager.operationRegistry.endSongDownloadOperation(songKey, OPERATION)
        GlobalDownloadManager.clearSongCancelled(songKey)
        harness.tearDown()
    }

    @Test
    fun `cancelling a song removes its half written audio on both paths`() = runBlocking<Unit> {
        listOf(::cancelAttempt, ::cancelSong).forEach { cancel ->
            harness.captureCancellation(songKey)
            val pending = pendingAudio()
            val working = harness.workingFile("part")
            val state = DownloadExecutionAttemptState(tempFile = working, storedAudio = pending)

            assertEquals("Download cancelled", cancel(state).message)

            assertFalse(File(pending.reference).exists())
            assertNull(state.storedAudio)
            assertTrue(state.cancellationCleanupAttempted)
            assertFalse(working.exists())
            assertFalse("the song can be downloaded again", GlobalDownloadManager.isSongCancelled(songKey))
        }
    }

    @Test
    fun `the song level clean-up does not repeat what the attempt already tried`() = runBlocking<Unit> {
        harness.captureCancellation(songKey)
        val pending = pendingAudio()

        cancelSong(DownloadExecutionAttemptState(cancellationCleanupAttempted = true))
        assertTrue("left for the recovery", File(pending.reference).exists())

        harness.captureCancellation(songKey)
        cancelAttempt(DownloadExecutionAttemptState(cancellationCleanupAttempted = true))
        assertFalse("a new attempt always cleans up", File(pending.reference).exists())
    }

    @Test
    fun `a race with a directory move keeps the file for the recovery`() = runBlocking<Unit> {
        listOf(::cancelAttempt, ::cancelSong).forEach { cancel ->
            harness.captureCancellation(songKey)
            val pending = pendingAudio()
            val state = DownloadExecutionAttemptState()

            ManagedDownloadDirectoryMutationFence.closeAndDrain().use { cancel(state) }

            assertTrue(File(pending.reference).exists())
            assertTrue(state.cancellationCleanupAttempted)
            ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(harness.context, songKey, OPERATION)
            assertFalse(File(pending.reference).exists())
        }
    }

    @Test
    fun `audio that is already committed survives a late cancellation`() = runBlocking<Unit> {
        listOf(::cancelAttempt, ::cancelSong).forEach { cancel ->
            harness.captureCancellation(songKey)
            val pending = pendingAudio()
            val state = DownloadExecutionAttemptState(
                storedAudio = pending, coreCommitTracker = DownloadCoreCommitTracker(DownloadCoreCommitPhase.CORE_COMMITTED)
            )

            cancel(state)

            assertTrue(File(pending.reference).exists())
            assertNotNull(state.storedAudio)
            assertFalse(state.cancellationCleanupAttempted)
            ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(harness.context, songKey, OPERATION)
        }
    }

    @Test
    fun `work that is only interrupted keeps every file`() = runBlocking<Unit> {
        listOf(::cancelAttempt, ::cancelSong).forEach { cancel ->
            val pending = pendingAudio()
            val working = harness.workingFile("interrupted")
            val state = DownloadExecutionAttemptState(tempFile = working, storedAudio = pending)

            assertEquals("Download cancellation deferred for recovery", cancel(state).message)

            assertTrue(File(pending.reference).exists())
            assertTrue(working.exists())
            assertEquals(pending, state.storedAudio)
            assertFalse(state.cancellationCleanupAttempted)
            ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(harness.context, songKey, OPERATION)
        }
    }

    private suspend fun cancelAttempt(state: DownloadExecutionAttemptState): CancellationException = cancelled {
        failure.handleDownloadAttemptFailure(
            harness.context, song, batchSessionId = null, attemptId = null, effectiveOperationId = OPERATION,
            isYouTubeMusic = false, state = state, error = CancellationException("stop")
        )
    }

    private suspend fun cancelSong(state: DownloadExecutionAttemptState): CancellationException = cancelled {
        failure.handleDownloadSongFailure(
            harness.context, song, songKey, OPERATION, attemptId = null, state = state,
            error = CancellationException("stop")
        )
    }

    private suspend fun cancelled(block: suspend () -> Unit): CancellationException = try {
        block()
        throw AssertionError("a cancelled download must not go on")
    } catch (error: CancellationException) {
        error
    }

    private suspend fun pendingAudio(): StoredEntry = ManagedDownloadStorage.saveAudioFromTemp(
        harness.context, directory.newFile().apply { writeText("audio") }, "Cancelled.mp3", "audio/mpeg",
        pendingMetadataJson = """{"stableKey":"$songKey","operationId":"$OPERATION","artifactState":"DOWNLOADING"}"""
    ).also { assertTrue(it.isPendingAudioWrite) }

    private companion object {
        const val OPERATION = "cancel-cleanup-operation"
    }
}
