package moe.ouom.neriplayer.core.player.download.runtime

import java.util.concurrent.CancellationException
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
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
            cancellation.pauseDownloadsForNetworkPolicy(listOf("song"))
            assertTrue(registry.isNetworkPolicyPaused("song"))
            assertFalse(registry.isNetworkPolicyPaused("other"))
            assertFalse(cancellation.isAllDownloadsCancelled())
            val written = cancellation.withNetworkPolicyMutationPermit(
                "other", "prepare_working_file", requireActiveAttempt = false
            ) { true }
            assertTrue(written)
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
