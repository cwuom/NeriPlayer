package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.SingleTransferSlot
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.BATCH_HOST_CLASS
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.resource.watchdog.DownloadTransferWatchdog
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.CoreCommittedAudio
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.DownloadTransportKind
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.PreparedDownloadAttempt
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.data.identity.stableKey
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28], manifest = Config.NONE,
    shadows = [AudioDownloadTransferCommitTest.Host::class, AudioDownloadTransferCommitTest.Pump::class],
    instrumentedPackages = [BATCH_HOST_CLASS, "moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling"]
)
class AudioDownloadTransferCommitTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Implements(value = DefaultDownloadExecutionHost::class, isInAndroidSdk = false)
    class Host {
        val releases = mutableListOf<Triple<String, Long?, Long?>>()

        @Implementation
        fun onTransferStarted(context: Context, operationId: String, attemptId: Long?, transferPermitOwnerKey: String?): Long? {
            check(context === context.applicationContext && !transferPermitOwnerKey.isNullOrEmpty())
            return if (operationId == "transfer" && attemptId == 41L) 83L else null
        }

        @Implementation
        fun onCoreCommitted(context: Context, operationId: String, attemptId: Long?, transferOwnerToken: Long?): Boolean {
            releases += Triple(operationId, attemptId, transferOwnerToken)
            return context === context.applicationContext
        }
    }

    @Implements(value = DownloadScheduling::class, isInAndroidSdk = false)
    class Pump {
        var wakes = 0

        @Implementation
        fun wakeDownloadExecutionPump(context: Context, reason: String, requestSuccessorWhenBusy: Boolean): Boolean {
            check(context === context.applicationContext && reason.isNotBlank() && !requestSuccessorWhenBusy)
            wakes++
            return true
        }
    }

    private inline fun <reified T : Any> stub(): T = mock(T::class.java)

    @Test
    fun `a durable core commit releases its original transfer owner and wakes the pump once`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val host = Shadow.extract<Host>(DownloadExecutionHosts.default)
        val pump = Shadow.extract<Pump>(GlobalDownloadManager.scheduling)
        val slot = SingleTransferSlot(context)
        val song = testSong(93144L)
        val file = directory.newFile("song.mp3").apply { writeText("audio") }
        val source = ResolvedDownloadSource("https://example.invalid/song.mp3")
        val prepared = PreparedDownloadAttempt(
            source, song, Request.Builder().url(source.url).build(), DownloadTransportKind.DIRECT, file.name, null, file
        )
        val attempts = AudioDownloadAttempts(
            stub(), stub(), stub(), stub(), stub(), slot.cycle,
            mock(AudioDownloadPayloadTransfer::class.java) { DownloadedPayloadSummary(5L, 5L) },
            mock(AudioDownloadCoreCommit::class.java) {
                assertTrue(host.releases.isEmpty())
                assertEquals(0, pump.wakes)
                CoreCommittedAudio(file.toStoredEntry(), 5L, operationCoreCommitted = true)
            },
            stub(), AudioDownloadProgressStore(2), DownloadTransferWatchdog(slot.permits), Semaphore(1)
        )

        try {
            withDownloadTestContext(context) {
                attempts.transferAndCommitDownloadAttempt(
                    context, song.stableKey(), prepared, null, 41L, "transfer", DownloadExecutionAttemptState()
                )
            }

            assertEquals(listOf(Triple("transfer", 41L, 83L)), host.releases)
            assertEquals(1, pump.wakes)
        } finally {
            host.releases.clear()
            pump.wakes = 0
            DownloadOperationTrace.clearForTests()
        }
    }
}
