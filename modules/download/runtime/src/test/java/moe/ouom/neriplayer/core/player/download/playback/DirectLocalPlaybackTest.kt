package moe.ouom.neriplayer.core.player.download.playback

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import java.io.FileNotFoundException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.manager.catalog.PlaybackCatalogTestSupport
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class DirectLocalPlaybackTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val resolver = mock(ContentResolver::class.java)
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getApplicationContext(): Context = this
        override fun getContentResolver(): ContentResolver = resolver
    }
    private val item = Uri.parse("content://media/external/audio/media/373")
    private val reference = item.toString()
    private val song = SongItem(
        id = 373L, name = "Song", artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 180_000L, coverUrl = null, channelId = "local",
        mediaUri = reference, explicitLocalSourceReference = reference
    )
    private val source = ResolvedLocalMediaSource.direct(song, reference)
    private val catalog = PlaybackCatalogTestSupport()
    private val previousDirectory = ManagedDownloadStorage.configuredDirectoryUri()
    private val previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
    private val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
    private val coordinator = AudioDownloadPlaybackCoordinator(
        AudioDownloadReferenceRegistry(30_000L, 16),
        isSongDownloadActive = { false },
        directoryMutationWaitMs = 1L,
        explicitLocalFileReference = { false }
    )
    private var relativePath = "Download/netease/cloudmusic/"
    private var sizeQueryFailure: Exception? = null
    private var hasSizeRow = true
    private var openFailure: Exception? = null

    @Before
    fun setUp() {
        catalog.holdRefresh()
        val root = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music")
        ManagedDownloadStorage.settingsForTest().updateDirectoryUri(root.toString())
        cache.putSnapshot(context, cache.currentKey(context), emptyDownloadLibrarySnapshot())
        val audio = directory.newFile("Song.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        fun open(): ParcelFileDescriptor {
            openFailure?.let { throw it }
            return ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        doAnswer { open() }.`when`(resolver).openFileDescriptor(item, "r")
        doAnswer { AssetFileDescriptor(open(), 0L, audio.length()) }.`when`(resolver).openAssetFileDescriptor(item, "r")
        doAnswer { invocation ->
            val columns = invocation.getArgument<Array<String>>(1)
            MatrixCursor(columns).apply {
                when (columns.singleOrNull()) {
                    MediaStore.MediaColumns.RELATIVE_PATH -> addRow(arrayOf(relativePath))
                    OpenableColumns.SIZE -> {
                        sizeQueryFailure?.let { throw it }
                        if (hasSizeRow) addRow(arrayOf(audio.length()))
                    }
                }
            }
        }.`when`(resolver).query(eq(item), any(), any(), any(), any())
    }

    @After
    fun tearDown() = runBlocking<Unit> {
        catalog.restore()
        cache.invalidate()
        (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
        ManagedDownloadStorage.settingsForTest().updateDirectoryUri(previousDirectory)
    }

    @Test
    fun `a manually scanned MediaStore item inside the download folder keeps its exact address`() = runBlocking {
        relativePath = "Music/Album/"
        assertFalse(ManagedDownloadStorage.isLikelyManagedDownloadSongFast(context, song))
        assertTrue(ManagedDownloadStorage.isLikelyManagedDownloadSong(context, song))

        assertEquals(LocalPlaybackReferenceResolution.Playable(reference), resolve())
    }

    @Test
    fun `a readable audio item survives an empty size query only for playback`() = runBlocking {
        hasSizeRow = false

        assertEquals(LocalPlaybackReferenceResolution.Playable(reference), resolve())
        assertNull(coordinator.resolveLocalWriteUri(context, song, reference, source))
        assertEquals(ManagedDownloadReferenceLookup.Result.Missing, ManagedDownloadReferenceLookup.inspect(context, reference))
    }

    @Test
    fun `a provider without size metadata can still serve the selected audio`() = runBlocking {
        sizeQueryFailure = IllegalArgumentException("unsupported column")

        assertEquals(LocalPlaybackReferenceResolution.Playable(reference), resolve())
        assertNull(coordinator.resolveLocalWriteUri(context, song, reference, source))
    }

    @Test
    fun `recovering a removed media row permits playback without authorizing a tag write`() = runBlocking {
        openFailure = FileNotFoundException("No such file or directory")
        val path = directory.root.resolve("Song.flac").absolutePath
        val original = song.copy(localFilePath = path)
        val recovered = requireNotNull(ResolvedLocalMediaSource.recoverReindexedMediaStoreItem(context, original, itemReadable = false))

        assertEquals(LocalPlaybackReferenceResolution.Playable(path),
            coordinator.resolvePermittedLocalPlayback(context, original, path, recovered))
        assertNull(coordinator.resolveLocalWriteUri(context, original, path, recovered))
    }

    @Test
    fun `a readable occupied row with no verified replacement cannot be played or edited`() = runBlocking {
        val original = song.copy(localFilePath = directory.root.resolve("Song.flac").absolutePath)
        doAnswer {
            MatrixCursor(arrayOf("_data")).apply { addRow(arrayOf("/other/song.flac")) }
        }.`when`(resolver).query(item, arrayOf("_data"), null, null, null)
        val conflict = requireNotNull(ResolvedLocalMediaSource.resolveMediaStorePlayback(context, original, true))
        assertTrue(conflict.hasSourceConflict)
        val result = coordinator.resolvePermittedLocalPlayback(context, original, reference, conflict)
        assertTrue(result is LocalPlaybackReferenceResolution.TemporarilyUnavailable)
        assertNull(coordinator.resolveLocalWriteUri(context, original, reference, conflict))
    }

    @Test
    fun `a zero length descriptor cannot confirm deletion or authorize playback`() = runBlocking {
        hasSizeRow = false
        directory.root.resolve("Song.flac").writeBytes(byteArrayOf())
        assertTrue(resolve() is LocalPlaybackReferenceResolution.TemporarilyUnavailable)
    }

    @Test
    fun `permission loss on opening is stronger evidence than an empty query`() = runBlocking {
        hasSizeRow = false
        openFailure = SecurityException("permission denied")
        val unavailable = resolve() as LocalPlaybackReferenceResolution.TemporarilyUnavailable
        assertTrue(unavailable.evidence is ManagedDownloadReferenceLookup.Result.PermissionLost)
    }

    @Test
    fun `an empty size query and a missing descriptor stay missing`() = runBlocking {
        hasSizeRow = false
        openFailure = FileNotFoundException("No such file or directory")

        assertEquals(LocalPlaybackReferenceResolution.Missing, resolve())
    }

    @Test
    fun `a second probe that cannot reach the provider does not confirm an empty size query`() = runBlocking {
        hasSizeRow = false
        openFailure = IllegalStateException("provider unavailable")
        val unavailable = resolve() as LocalPlaybackReferenceResolution.TemporarilyUnavailable
        assertTrue(unavailable.evidence is ManagedDownloadReferenceLookup.Result.ProviderFailure)
        openFailure = null
        assertEquals(LocalPlaybackReferenceResolution.Playable(reference), resolve())
    }

    @Test
    fun `a null asset descriptor does not prove the selected file is gone`() = runBlocking {
        hasSizeRow = false
        doAnswer { null }.`when`(resolver).openAssetFileDescriptor(item, "r")
        val unavailable = resolve() as LocalPlaybackReferenceResolution.TemporarilyUnavailable
        assertTrue(unavailable.evidence is ManagedDownloadReferenceLookup.Result.ProviderFailure)
    }

    @Test
    fun `permission loss cannot be bypassed by a readable descriptor`() = runBlocking {
        sizeQueryFailure = SecurityException("permission denied")

        val result = resolve() as LocalPlaybackReferenceResolution.TemporarilyUnavailable
        assertTrue(result.evidence is ManagedDownloadReferenceLookup.Result.PermissionLost)
    }

    @Test
    fun `manual media inside the download folder waits during migration`() = runBlocking {
        relativePath = "Music/Album/"
        val lease = ManagedDownloadDirectoryMutationFence.closeAndDrain()
        try {
            assertTrue(resolve() is LocalPlaybackReferenceResolution.TemporarilyUnavailable)
        } finally {
            lease.close()
        }
    }

    private suspend fun resolve() = coordinator.resolvePermittedLocalPlayback(context, song, reference, source)
}
