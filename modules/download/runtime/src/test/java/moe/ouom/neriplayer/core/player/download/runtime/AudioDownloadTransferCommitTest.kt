package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.SingleTransferSlot
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.BATCH_HOST_CLASS
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.resource.watchdog.DownloadTransferWatchdog
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.CoreCommittedAudio
import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.DownloadTransportKind
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.PreparedDownloadAttempt
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Request
import org.junit.After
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

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val host get() = Shadow.extract<Host>(DownloadExecutionHosts.default)
    private val pump get() = Shadow.extract<Pump>(GlobalDownloadManager.scheduling)

    @After
    fun resetHosts() {
        host.releases.clear()
        pump.wakes = 0
        DownloadOperationTrace.clearForTests()
    }

    private inline fun <reified T : Any> stub(): T = mock(T::class.java)

    private suspend fun transfer(
        song: SongItem,
        file: File,
        references: AudioDownloadReferences = stub(),
        onDownload: () -> Unit = {},
        onCommit: () -> Unit = {}
    ) {
        val slot = SingleTransferSlot(context)
        val source = ResolvedDownloadSource("https://example.invalid/song.mp3")
        val prepared = PreparedDownloadAttempt(
            source, song, Request.Builder().url(source.url).build(), DownloadTransportKind.DIRECT, file.name, null, file
        )
        val attempts = AudioDownloadAttempts(
            stub(), stub(), references, stub(), stub(), slot.cycle,
            mock(AudioDownloadPayloadTransfer::class.java) {
                onDownload()
                DownloadedPayloadSummary(5L, 5L)
            },
            mock(AudioDownloadCoreCommit::class.java) {
                onCommit()
                CoreCommittedAudio(file.toStoredEntry(), 5L, operationCoreCommitted = true)
            },
            stub(), AudioDownloadProgressStore(2), DownloadTransferWatchdog(slot.permits), Semaphore(1)
        )
        withDownloadTestContext(context) {
            attempts.transferAndCommitDownloadAttempt(
                context, song.stableKey(), prepared, null, 41L, "transfer", DownloadExecutionAttemptState()
            )
        }
    }

    @Test
    fun `a durable core commit releases its original transfer owner and wakes the pump once`() = runBlocking {
        val file = directory.newFile("song.mp3").apply { writeText("audio") }

        transfer(testSong(93144L), file, onCommit = {
            assertTrue(host.releases.isEmpty())
            assertEquals(0, pump.wakes)
        })

        assertEquals(listOf(Triple("transfer", 41L, 83L)), host.releases)
        assertEquals(1, pump.wakes)
    }

    /** 去掉 transferAndCommitDownloadAttempt 里的 clearCompletedAudioReference 就会红：重新下载时点播放，拿到的还是正要被替换的旧文件 */
    @Test
    fun `a song being downloaded again is not played from the file it replaces`() = runBlocking {
        val song = testSong(93145L)
        val registry = AudioDownloadReferenceRegistry(retentionMs = 60_000L, maxEntries = 8)
        val operations = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
        operations.beginSongDownloadOperation(song.stableKey(), "transfer", 41L)
        val old = directory.newFile("old.mp3").toStoredEntry()
        registry.rememberCompletedAudioReference(song, old)
        val file = directory.newFile("new.mp3").apply { writeText("audio") }
        assertEquals("the old file stays playable until the transfer starts", old, registry.peekCompletedAudioReference(song))
        val playable = mutableListOf<StoredEntry?>()

        transfer(song, file, AudioDownloadReferences(operations, registry), onDownload = {
            playable += registry.peekCompletedAudioReference(song)
        })

        assertEquals(listOf<StoredEntry?>(null), playable)
        assertEquals(file.toStoredEntry(), registry.peekCompletedAudioReference(song))
    }
}
