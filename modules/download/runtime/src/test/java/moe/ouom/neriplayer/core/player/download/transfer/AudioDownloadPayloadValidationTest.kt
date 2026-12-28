package moe.ouom.neriplayer.core.player.download.transfer

import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import com.kyant.taglib.AudioProperties
import com.kyant.taglib.AudioPropertiesReadStyle
import com.kyant.taglib.TagLib
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.player.download.DownloadCoreCommitTracker
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCoreCommit
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowParcelFileDescriptor

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    instrumentedPackages = ["com.kyant.taglib"],
    shadows = [
        AudioDownloadPayloadValidationTest.PayloadRetriever::class,
        AudioDownloadPayloadValidationTest.PayloadTagLib::class,
        AudioDownloadPayloadValidationTest.PayloadDescriptor::class
    ]
)
class AudioDownloadPayloadValidationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun resetParsers() {
        platformFailure = null
        platformHasAudio = null
        platformDurationMs = null
        platformReleased = false
        containerProperties = null
        transferredDescriptors.clear()
    }

    @After
    fun closeTransferredDescriptors() {
        transferredDescriptors.values.forEach(ParcelFileDescriptor::close)
        transferredDescriptors.clear()
    }

    @Test
    fun `a verified download holds off migration until a failed directory write unwinds`() = runBlocking {
        val harness = FolderScanTestHarness(temporaryFolder)
        harness.setUp()
        var drain: Deferred<AutoCloseable>? = null
        var blockedDuringWrite = false
        try {
            harness.useCard()
            val file = payload("flac-fragmented.m4a")
            val song = testSong(979L).copy(durationMs = 2_000L)
            harness.fixture.upsert(request(song, "verified-download"), "RUNNING")
            platformHasAudio = "yes"
            platformDurationMs = "2000"
            val commit = AudioDownloadCoreCommit(
                mock(AudioDownloadCancellation::class.java), mock(AudioDownloadProgressPublisher::class.java),
                AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership()), AudioHlsResumeStore()
            )
            harness.card.beforeCreate = {
                if (drain == null) {
                    val change = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        ManagedDownloadDirectoryMutationFence.closeAndDrain()
                    }
                    drain = change
                    blockedDuringWrite = !change.isCompleted
                }
                throw FileNotFoundException("card is read only")
            }

            val failure = runCatching {
                commit.finalizeDownloadedAudio(
                    harness.context, song.stableKey(), song, "song.m4a", "audio/mp4", file,
                    DownloadedPayloadSummary(file.length(), file.length()), "verified-download",
                    batchSessionId = null, attemptId = null, coreCommitTracker = DownloadCoreCommitTracker()
                )
            }.exceptionOrNull()

            assertTrue(failure is java.io.IOException)
            assertTrue(blockedDuringWrite)
            assertTrue(requireNotNull(drain).isCompleted)
            assertTrue(file.isFile)
        } finally {
            drain?.let { if (it.isCompleted) it.await().close() else it.cancelAndJoin() }
            closeTransferredDescriptors()
            resetParsers()
            harness.tearDown()
        }
        assertFalse(ManagedDownloadDirectoryMutationFence.isChangeRequested())
    }

    @Test
    fun `fragmented FLAC passes when the platform cannot open the container`() = runTest {
        platformFailure = IllegalArgumentException("couldn't open song.m4a.download")
        // TagLib 只识别出影片时长，读不到 FLAC 音轨属性
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        assertEquals(2_000L, verify("flac-fragmented.m4a"))
        assertTrue(platformReleased)
    }

    @Test
    fun `fallback duration still has to match the source`() = runTest {
        platformFailure = IllegalArgumentException("unsupported")

        assertEquals(
            "DOWNLOAD_INTEGRITY_DURATION_MISMATCH",
            rejected("flac-fragmented.m4a", expectedDurationMs = 249_000L).errorCode
        )
    }

    @Test
    fun `complete container audio properties are enough when the platform fails`() = runTest {
        platformFailure = RuntimeException("setDataSource failed: status = 0x80000000")
        containerProperties = AudioProperties(2_000, 1_411, 48_000, 2)

        assertEquals(2_000L, verify(fixture = null))
    }

    @Test
    fun `video only payload keeps the platform failure as its cause`() = runTest {
        val failure = IllegalArgumentException("unsupported")
        platformFailure = failure
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        val error = rejected("video-only.mp4")

        assertEquals("DOWNLOAD_INTEGRITY_AUDIO_UNREADABLE", error.errorCode)
        assertSame(failure, error.cause)
        assertTrue(failure.suppressed.isNotEmpty())
    }

    @Test
    fun `payload that is not media stays unreadable`() = runTest {
        platformFailure = IllegalArgumentException("unsupported")

        assertEquals("DOWNLOAD_INTEGRITY_AUDIO_UNREADABLE", rejected(fixture = null).errorCode)
    }

    @Test
    fun `platform duration is used when the container exposes none`() = runTest {
        platformHasAudio = "yes"
        platformDurationMs = "2000"

        assertEquals(2_000L, verify(fixture = null))
    }

    @Test
    fun `platform confirmation of a missing audio track is final`() = runTest {
        platformHasAudio = "no"
        containerProperties = AudioProperties(2_000, 1_411, 48_000, 2)

        assertEquals("DOWNLOAD_INTEGRITY_AUDIO_UNREADABLE", rejected(fixture = null).errorCode)
    }

    @Test(expected = CancellationException::class)
    fun `cancellation is not converted into fallback parsing`() = runTest {
        platformFailure = CancellationException("cancelled")

        verify("flac-fragmented.m4a")
    }

    private suspend fun rejected(
        fixture: String?,
        expectedDurationMs: Long = 2_000L
    ): DownloadIntegrityException = runCatching { verify(fixture, expectedDurationMs) }
        .exceptionOrNull() as DownloadIntegrityException

    private suspend fun verify(fixture: String?, expectedDurationMs: Long = 2_000L): Long? {
        val file = payload(fixture)
        return verifyDownloadedAudioPayload(
            song = SongItem(
                id = 979L, name = "song", artist = "artist", album = "bilibili", albumId = 0L,
                durationMs = expectedDurationMs, coverUrl = null
            ),
            tempFile = file,
            displayFileName = file.name,
            payloadSummary = DownloadedPayloadSummary(actualBytes = file.length(), expectedBytes = file.length())
        )
    }

    private fun payload(fixture: String?): File {
        val file = temporaryFolder.newFile("song.m4a.download")
        if (fixture == null) {
            file.writeBytes(byteArrayOf(1, 2, 3))
        } else {
            checkNotNull(javaClass.getResourceAsStream("/download/finalized-audio/$fixture")).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return file
    }

    @Implements(MediaMetadataRetriever::class)
    class PayloadRetriever {
        @Implementation
        fun setDataSource(path: String) {
            require(path.endsWith(".m4a.download"))
            platformFailure?.let { throw it }
        }

        @Implementation
        fun extractMetadata(key: Int): String? = when (key) {
            MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO -> platformHasAudio
            MediaMetadataRetriever.METADATA_KEY_DURATION -> platformDurationMs
            else -> null
        }

        @Implementation
        fun release() {
            platformReleased = true
        }
    }

    @Implements(value = TagLib::class, isInAndroidSdk = false)
    class PayloadTagLib {
        companion object {
            @JvmStatic
            @Implementation
            fun __staticInitializer__() = Unit

            @JvmStatic
            @Implementation
            fun getAudioProperties(fd: Int, readStyle: AudioPropertiesReadStyle): AudioProperties? {
                require(readStyle == AudioPropertiesReadStyle.Average)
                return checkNotNull(transferredDescriptors.remove(fd)).use { containerProperties }
            }
        }
    }

    @Implements(ParcelFileDescriptor::class)
    class PayloadDescriptor : ShadowParcelFileDescriptor() {
        @RealObject
        private lateinit var descriptor: ParcelFileDescriptor

        @Implementation
        fun detachFd(): Int = descriptor.fd.also { fd -> transferredDescriptors[fd] = descriptor }
    }

    companion object {
        private var platformFailure: Exception? = null
        private var platformHasAudio: String? = null
        private var platformDurationMs: String? = null
        private var platformReleased = false
        private var containerProperties: AudioProperties? = null
        private val transferredDescriptors = mutableMapOf<Int, ParcelFileDescriptor>()
    }
}
