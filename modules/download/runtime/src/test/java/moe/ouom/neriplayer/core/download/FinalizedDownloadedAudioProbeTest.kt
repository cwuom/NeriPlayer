package moe.ouom.neriplayer.core.download

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.kyant.taglib.AudioProperties
import com.kyant.taglib.AudioPropertiesReadStyle
import com.kyant.taglib.TagLib
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactMutationResult
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalizedPublication
import moe.ouom.neriplayer.core.download.manager.commit.DownloadPublicationTestSupport
import moe.ouom.neriplayer.core.download.manager.commit.inspectFinalizedDownloadedAudio
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.Mockito.`when`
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
        FinalizedDownloadedAudioProbeTest.ProbeExtractor::class,
        FinalizedDownloadedAudioProbeTest.ProbeRetriever::class,
        FinalizedDownloadedAudioProbeTest.ProbeTagLib::class,
        FinalizedDownloadedAudioProbeTest.ProbeDescriptor::class
    ]
)
class FinalizedDownloadedAudioProbeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun resetProbes() {
        extractorFailure = null
        extractorMime = null
        extractorDurationUs = null
        extractorReleased = false
        containerProperties = null
        containerFailure = null
        retrieverHasAudio = null
        retrieverDurationMs = null
        retrieverReleased = false
        transferredDescriptors.clear()
    }

    @After
    fun closeTransferredDescriptors() {
        transferredDescriptors.values.forEach(ParcelFileDescriptor::close)
        resetProbes()
    }

    @Test
    fun `unfinalized audio with the right identity but a short duration is not reused`() = runTest {
        val song = testSong(8_417L)
        val file = temporaryFolder.newFile("short.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val metadata = DownloadedAudioMetadata(stableKey = song.stableKey(), downloadFinalized = false)
        extractorMime = "audio/mp4a-latm"
        extractorDurationUs = 10_000_000L
        val audio = entry(file)

        val reusable = GlobalDownloadManager.validateExistingDownloadedAudio(context, song, audio, metadata)

        assertNull(reusable)
        assertTrue(file.exists())
        val verified = metadata.copy(verifiedAudioDurationMs = 10_000L)
        assertEquals(audio, GlobalDownloadManager.validateExistingDownloadedAudio(context, song, audio, verified))
    }

    @Test
    fun `an expired final publication lease keeps the operation open and requests recovery`() = runTest {
        val env = DownloadPublicationTestSupport(temporaryFolder)
        env.setUp()
        try {
            val target = env.audioFile("ready.m4a").apply { writeText("audio") }
            writeFinalMetadata(env, target)
            DownloadExecutionRoomStore.upsert(env.context, env.operation, "ASSETS_ENRICHING")
            val root = ManagedDownloadStorage.currentSnapshotRootKey(env.context)
            val current = ManagedDownloadArtifactEntity(root, env.key, "current", "ASSETS_ENRICHING", leaseId = "new")
            env.artifacts.upsert(current)
            val recovery = mutableListOf<Context>()
            val publication = DownloadFinalizedPublication(
                admission = mock(DownloadAdmission::class.java) { call ->
                    recovery.add(call.getArgument<Context>(0))
                    null
                },
                audioOperations = env.operations,
                audioReferences = env.references,
                batchRequests = mock(DownloadBatchRequests::class.java),
                commitArtifacts = mock(DownloadCommitArtifacts::class.java),
                completedAudioReferences = env.registry,
                corePublicationCoordinator = env.manager.corePublicationCoordinator,
                downloadRuntime = mock(DownloadRuntime::class.java),
                downloadedAudioMetadataStore = env.manager.downloadedAudioMetadataStore,
                managedDownloadArtifactCoordinator = env.manager.managedDownloadArtifactCoordinator,
                taskStore = env.manager.taskStore,
                taskPresentationUpdates = mock(DownloadTaskPresentationUpdates::class.java)
            )

            val result = publication.publishFinalizedDownload(
                env.context, env.song, entry(target), DownloadedSidecarReferences(), expectedAttemptId = null,
                operationId = env.operation.operationId, expectedArtifactLeaseId = "expired", allowMissingTask = true
            )

            assertEquals(FinalizedDownloadPublicationResult.RECOVERY_REQUIRED, result)
            assertEquals(listOf(env.context), recovery)
            assertEquals("ASSETS_ENRICHING", env.fixture.state(env.operation.operationId))
            assertEquals(current, env.artifacts.find(root, env.key))
        } finally {
            env.tearDown()
        }
    }

    private fun writeFinalMetadata(env: DownloadPublicationTestSupport, target: File) {
        val song = env.song
        val id = env.operation.operationId
        val json = JSONObject()
            .put("stableKey", env.key).put("identityAlbum", song.identity().album)
            .put("songId", song.id).put("name", song.name).put("artist", song.artist)
            .put("album", song.album).put("durationMs", song.durationMs)
            .put("audioFileName", target.name).put("operationId", id)
            .put("downloadFinalized", true).put("metadataEmbeddingState", "EMBEDDED_VERIFIED")
        env.audioFile(target.name + METADATA_SUFFIX).writeText(json.toString())
        extractorMime = "audio/mp4a-latm"
        extractorDurationUs = song.durationMs * 1_000L
    }

    @Test
    fun `only verified promoted audio bridges playback through catalog publication`() = runTest {
        val publication = publishPromotedAudio()
        with(publication) {
            assertEquals(FinalizedDownloadPublicationResult.PUBLISHED, result)
            assertEquals(listOf(pending), reads)
            val expected = listOf(PublishedAudio(stored = promoted, playback = promoted))
            assertEquals(expected, commits)
            assertEquals(expected, publications)
        }
    }

    @Test
    fun `promoted audio with the wrong duration needs recovery without changing playback or publishing`() = runTest {
        val publication = publishPromotedAudio(durationUs = 180_000_000L)
        with(publication) {
            assertEquals(FinalizedDownloadPublicationResult.RECOVERY_REQUIRED, result)
            assertTrue(reads.isNotEmpty())
            assertTrue(reads.all { it == pending })
            assertEquals(pending, playback)
            assertTrue(commits.isEmpty())
            assertTrue(publications.isEmpty())
        }
    }

    private data class PublishedAudio(val stored: StoredEntry, val playback: StoredEntry?)

    private data class Publication(
        val result: FinalizedDownloadPublicationResult,
        val pending: StoredEntry,
        val promoted: StoredEntry,
        val reads: List<StoredEntry?>,
        val commits: List<PublishedAudio>,
        val publications: List<PublishedAudio>,
        val playback: StoredEntry?
    )

    private suspend fun publishPromotedAudio(durationUs: Long? = null): Publication {
        val env = DownloadPublicationTestSupport(temporaryFolder)
        env.setUp()
        try {
            val song = env.song
            val id = env.operation.operationId
            val pendingFile = env.audioFile(pendingAudioWriteNames.buildPendingAudioWriteName("track.m4a"))
                .apply { writeText("audio") }
            val pending = entry(pendingFile)
            assertTrue(pending.isPendingAudioWrite)
            env.registry.rememberCompletedAudioReference(song, pending)
            val target = env.audioFile(pending.logicalName)
            assertTrue(pendingFile.renameTo(target))
            val promoted = entry(target)
            writeFinalMetadata(env, target)
            if (durationUs != null) extractorDurationUs = durationUs

            val promotion = mock(DownloadCorePublicationCoordinator::class.java)
            `when`(promotion.promoteBeforePublication(env.context, song, pending)).thenReturn(promoted)
            val metadata = checkNotNull(env.manager.downloadedAudioMetadataStore.read(env.context, promoted))
            val reads = mutableListOf<StoredEntry?>()
            val commits = mutableListOf<PublishedAudio>()
            val publications = mutableListOf<PublishedAudio>()
            val metadataStore = spy(env.manager.downloadedAudioMetadataStore)
            doAnswer { call ->
                assertEquals(promoted, call.getArgument<StoredEntry>(1))
                reads.add(env.playbackAudio)
                metadata
            }.`when`(metadataStore).read(eq(env.context) ?: env.context, any() ?: promoted, eq(null))
            val publication = DownloadFinalizedPublication(
                admission = env.manager.admission,
                audioOperations = env.operations,
                audioReferences = env.references,
                batchRequests = mock(DownloadBatchRequests::class.java),
                commitArtifacts = mock(DownloadCommitArtifacts::class.java),
                completedAudioReferences = env.registry,
                corePublicationCoordinator = promotion,
                downloadRuntime = mock(DownloadRuntime::class.java) {
                    publications.add(PublishedAudio(it.getArgument<StoredEntry>(2), env.playbackAudio))
                    null
                },
                downloadedAudioMetadataStore = metadataStore,
                managedDownloadArtifactCoordinator = mock(ManagedDownloadArtifactCoordinator::class.java) {
                    commits.add(PublishedAudio(it.getArgument<StoredEntry>(2), env.playbackAudio))
                    ManagedDownloadArtifactMutationResult.APPLIED
                },
                taskStore = env.manager.taskStore,
                taskPresentationUpdates = mock(DownloadTaskPresentationUpdates::class.java)
            )

            val result = publication.publishFinalizedDownload(
                env.context, song, pending, DownloadedSidecarReferences(), expectedAttemptId = null,
                operationId = id, expectedArtifactLeaseId = null, allowMissingTask = true
            )

            return Publication(result, pending, promoted, reads, commits, publications, env.playbackAudio)
        } finally {
            env.tearDown()
        }
    }

    @Test
    fun `FLAC in MP4 remains readable when platform rejects it and TagLib only finds duration`() = runTest {
        extractorFailure = IllegalArgumentException()
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        val probe = inspect("flac-in-mp4.m4a")

        assertTrue(probe.readable)
        assertEquals(2_000L, probe.durationMs)
    }

    @Test
    fun `fragmented FLAC remains readable when no platform parser supports it`() = runTest {
        extractorFailure = IllegalArgumentException()
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        val probe = inspect("flac-fragmented.m4a")

        assertTrue(probe.readable)
        assertEquals(2_000L, probe.durationMs)
    }

    @Test
    fun `video only MP4 cannot use movie header duration as audio evidence`() = runTest {
        extractorFailure = IllegalArgumentException()
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        val probe = inspect("video-only.mp4")

        assertFalse(probe.readable)
        assertEquals(null, probe.durationMs)
    }

    @Test
    fun `MP4 fallback resolves duration when platform only confirms an audio track`() = runTest {
        extractorMime = "audio/flac"

        val probe = inspect("flac-in-mp4.m4a")

        assertTrue(probe.readable)
        assertEquals(2_000L, probe.durationMs)
    }

    @Test
    fun `movie duration without audio properties cannot override the audio track duration`() = runTest {
        extractorMime = "audio/flac"
        extractorDurationUs = 1_000_000L
        containerProperties = AudioProperties(2_000, 0, 0, 0)

        val probe = inspect("flac-in-mp4.m4a")

        assertTrue(probe.readable)
        assertEquals(1_000L, probe.durationMs)
    }

    @Test
    fun `container audio properties remain valid when the platform extractor throws`() = runTest {
        extractorFailure = IllegalArgumentException()
        containerProperties = AudioProperties(164_955, 1_411, 44_100, 2)

        val probe = inspect()

        assertTrue(probe.readable)
        assertEquals(164_955L, probe.durationMs)
        assertTrue(extractorReleased)
    }

    @Test
    fun `container audio properties remain valid when extractor reports no tracks`() = runTest {
        containerProperties = AudioProperties(164_955, 1_411, 44_100, 2)

        val probe = inspect()

        assertTrue(probe.readable)
        assertEquals(164_955L, probe.durationMs)
    }

    @Test
    fun `retriever confirms audio when neither other parser supports the container`() = runTest {
        extractorFailure = IllegalArgumentException()
        retrieverHasAudio = "yes"
        retrieverDurationMs = "164955"

        val probe = inspect()

        assertTrue(probe.readable)
        assertEquals(164_955L, probe.durationMs)
        assertTrue(retrieverReleased)
    }

    @Test
    fun `retriever duration without audio evidence does not make video readable`() = runTest {
        extractorMime = "video/avc"
        retrieverHasAudio = "no"
        retrieverDurationMs = "164955"

        val probe = inspect()

        assertFalse(probe.readable)
        assertEquals(null, probe.durationMs)
    }

    @Test
    fun `invalid container audio properties cannot validate a non audio payload`() = runTest {
        listOf(
            AudioProperties(164_955, 0, 0, 0),
            AudioProperties(164_955, 1_411, 44_100, 0),
            AudioProperties(0, 1_411, 44_100, 2)
        ).forEach { invalidProperties ->
            containerProperties = invalidProperties

            val probe = inspect()

            assertFalse(probe.readable)
            assertEquals(null, probe.durationMs)
        }
    }

    @Test
    fun `container milliseconds take priority over estimated MP3 extractor duration`() = runTest {
        extractorMime = "audio/mpeg"
        extractorDurationUs = 165_900_000L
        containerProperties = AudioProperties(164_955, 320, 44_100, 2)

        val probe = inspect()

        assertTrue(probe.readable)
        assertEquals(164_955L, probe.durationMs)
    }

    @Test
    fun `valid extractor audio remains available when container parsing fails`() = runTest {
        extractorMime = "audio/opus"
        extractorDurationUs = 164_955_000L
        containerFailure = IllegalArgumentException("unsupported container")

        val probe = inspect()

        assertTrue(probe.readable)
        assertEquals(164_955L, probe.durationMs)
    }

    @Test
    fun `non audio content stays unreadable when all parsers lack audio evidence`() = runTest {
        val probe = inspect()

        assertFalse(probe.readable)
        assertEquals(null, probe.durationMs)
    }

    @Test(expected = CancellationException::class)
    fun `extractor cancellation is never converted into fallback success`() = runTest {
        extractorFailure = CancellationException("cancelled")
        containerProperties = AudioProperties(164_955, 1_411, 44_100, 2)

        inspect()
    }

    @Test(expected = CancellationException::class)
    fun `container parser cancellation is never swallowed by duration fallback`() = runTest {
        extractorMime = "audio/mpeg"
        extractorDurationUs = 164_955_000L
        containerFailure = CancellationException("cancelled")

        inspect()
    }

    private suspend fun inspect(fixture: String? = null): FinalizedDownloadedAudioProbe {
        val file = temporaryFolder.newFile("probe-${temporaryFolder.root.list().orEmpty().size}.m4a")
        if (fixture == null) {
            file.writeBytes(byteArrayOf(1, 2, 3))
        } else {
            checkNotNull(javaClass.getResourceAsStream("/download/finalized-audio/$fixture")).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return inspectFinalizedDownloadedAudio(context, entry(file))
    }

    private fun entry(file: File) = StoredEntry(
        name = file.name,
        reference = file.absolutePath,
        mediaUri = Uri.fromFile(file).toString(),
        localFilePath = file.absolutePath,
        sizeBytes = file.length(),
        lastModifiedMs = file.lastModified()
    )

    @Implements(MediaExtractor::class)
    class ProbeExtractor {
        @Implementation
        fun setDataSource(context: Context, uri: Uri, headers: Map<String, String>?) {
            require(context.packageName.isNotBlank() && uri.scheme == "file" && headers == null)
            extractorFailure?.let { throw it }
        }

        @Implementation
        fun getTrackCount(): Int = if (extractorMime == null) 0 else 1

        @Implementation
        fun getTrackFormat(index: Int): MediaFormat {
            require(index == 0)
            return MediaFormat().apply {
                setString(MediaFormat.KEY_MIME, extractorMime)
                extractorDurationUs?.let { setLong(MediaFormat.KEY_DURATION, it) }
            }
        }

        @Implementation
        fun release() {
            extractorReleased = true
        }
    }

    @Implements(MediaMetadataRetriever::class)
    class ProbeRetriever {
        @Implementation
        fun setDataSource(context: Context, uri: Uri) {
            require(context.packageName.isNotBlank() && uri.scheme == "file")
        }

        @Implementation
        fun extractMetadata(key: Int): String? = when (key) {
            MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO -> retrieverHasAudio
            MediaMetadataRetriever.METADATA_KEY_DURATION -> retrieverDurationMs
            else -> null
        }

        @Implementation
        fun release() {
            retrieverReleased = true
        }
    }

    @Implements(value = TagLib::class, isInAndroidSdk = false)
    class ProbeTagLib {
        companion object {
            @JvmStatic
            @Implementation
            fun __staticInitializer__() = Unit

            @JvmStatic
            @Implementation
            fun getAudioProperties(fd: Int, readStyle: AudioPropertiesReadStyle): AudioProperties? {
                require(readStyle == AudioPropertiesReadStyle.Average)
                checkNotNull(transferredDescriptors.remove(fd)).use {
                    containerFailure?.let { throw it }
                    return containerProperties
                }
            }
        }
    }

    @Implements(ParcelFileDescriptor::class)
    class ProbeDescriptor : ShadowParcelFileDescriptor() {
        @RealObject
        private lateinit var descriptor: ParcelFileDescriptor

        @Implementation
        fun detachFd(): Int = descriptor.fd.also { fd ->
            transferredDescriptors[fd] = descriptor
        }
    }

    companion object {
        private var extractorFailure: Throwable? = null
        private var extractorMime: String? = null
        private var extractorDurationUs: Long? = null
        private var extractorReleased = false
        private var containerProperties: AudioProperties? = null
        private var containerFailure: Throwable? = null
        private var retrieverHasAudio: String? = null
        private var retrieverDurationMs: String? = null
        private var retrieverReleased = false
        private val transferredDescriptors = mutableMapOf<Int, ParcelFileDescriptor>()
    }
}
