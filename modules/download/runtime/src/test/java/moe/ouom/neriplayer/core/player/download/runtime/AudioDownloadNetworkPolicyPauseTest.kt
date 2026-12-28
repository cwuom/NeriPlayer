package moe.ouom.neriplayer.core.player.download.runtime

import java.util.concurrent.CancellationException
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.player.download.AudioDownloadManagerTestSupport.FakeCall
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AudioDownloadNetworkPolicyPauseTest {
    private val registry = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
    private val cancellation = AudioDownloadCancellation(
        registry, AudioDownloadProgressStore(bufferCapacity = 2), AudioHlsResumeStore()
    )

    @Test
    fun `pausing one song for network policy leaves other downloads running`() {
        withDownloadTestContext(RuntimeEnvironment.getApplication()) {
            val songs = listOf(testSong(72_001L), testSong(72_002L))
            val (target, other) = songs.map { it.stableKey() }
            val targetCall = FakeCall("https://example.org/target")
            val otherCall = FakeCall("https://example.org/other")
            val tasks = GlobalDownloadManager.taskStore
            check(songs.all { tasks.findTask(it.stableKey()) == null })
            val attempts = tasks.ensureDownloadTasks(songs, DownloadStatus.DOWNLOADING)
            try {
                registry.beginSongDownloadOperation(target, "target", attempts.getValue(target))
                registry.beginSongDownloadOperation(other, "other", attempts.getValue(other))
                registry.registerActiveCall(target, targetCall, "target")
                registry.registerActiveCall(other, otherCall, "other")
                assertTrue(registry.allowsReference(target, "target"))

                cancellation.pauseDownloadsForNetworkPolicy(listOf(target))

                assertTrue(registry.isNetworkPolicyPaused(target))
                assertTrue(registry.isExecutionHostPaused("target"))
                assertFalse(registry.allowsReference(target, "target"))
                assertTrue(targetCall.isCanceled())
                assertFalse(otherCall.isCanceled())
                assertFalse(registry.isNetworkPolicyPaused(other))
                assertTrue(registry.isOperationDownloadActive("other"))
                assertTrue(registry.allowsReference(other, "other"))
                assertFalse(cancellation.isAllDownloadsCancelled())
                assertTrue(cancellation.withNetworkPolicyMutationPermit(
                    other, "prepare_working_file", attemptId = attempts.getValue(other), operationId = "other"
                ) { true })
            } finally {
                tasks.removeDownloadTasks(attempts)
            }
        }
    }

    @Test
    fun `a network policy pause prevents working file preparation`() {
        withDownloadTestContext(RuntimeEnvironment.getApplication()) {
            cancellation.pauseDownloadsForNetworkPolicy(listOf("song"))
            var prepared = false

            assertThrows(CancellationException::class.java) {
                cancellation.withNetworkPolicyMutationPermit(
                    songKey = "song",
                    stage = "prepare_working_file",
                    requireActiveAttempt = false
                ) { prepared = true }
            }
            assertFalse(prepared)
        }
    }
}
