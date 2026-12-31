package moe.ouom.neriplayer.data.local.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LocalMediaStaleContentAddressTest {
    @get:Rule
    val tempFolder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio by lazy { tempFolder.newFile("rebuilt.mp3").apply { writeBytes(ByteArray(16)) } }
    private val song by lazy {
        SongItem(
            id = 1L, name = "real title", artist = "artist", album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            albumId = 0L, durationMs = 1_000L, coverUrl = null, mediaUri = "content://$AUTHORITY/audio/1",
            localFilePath = audio.absolutePath
        )
    }

    @Test
    fun `a rebuilt file is read through its path when its old address is gone`() {
        Robolectric.buildContentProvider(AudioProvider::class.java).create(AUTHORITY)

        assertEquals("rebuilt", LocalMediaSupport.inspect(context, song)?.title)
        assertEquals("rebuilt", LocalMediaSupport.inspectMetadataOnly(context, song)?.title)
    }

    @Test
    fun `an address that still opens is read first`() {
        val provider = Robolectric.buildContentProvider(AudioProvider::class.java).create(AUTHORITY).get()
        provider.served = audio

        assertEquals(song.mediaUri, LocalMediaSupport.inspect(context, song)?.sourceUri?.toString())
    }

    @Test
    fun `a reused MediaStore id cannot supply another file's tags during playback`() {
        val saved = withReusedId(replacement = audio)

        assertEquals("rebuilt", LocalMediaSupport.inspect(context, saved)?.title)
        assertEquals("rebuilt", LocalMediaSupport.inspectMetadataOnly(context, saved)?.title)
        val hydrated = LocalAudioImportManager.hydrateLocalSongMetadata(context, saved)
        assertEquals("rebuilt", hydrated.name)
        assertEquals(saved.durationMs, hydrated.durationMs)
        assertEquals(saved.localFilePath, hydrated.localFilePath)
        assertEquals(saved.mediaUri, hydrated.mediaUri)
        assertEquals(saved.explicitLocalSourceReference, hydrated.explicitLocalSourceReference)
    }

    @Test
    fun `conflicting MediaStore and file paths without a replacement leave saved metadata intact`() {
        val saved = withReusedId(replacement = null)

        assertNull(LocalMediaSupport.inspect(context, saved))
        assertNull(LocalMediaSupport.inspectMetadataOnly(context, saved))
        assertEquals(saved, LocalAudioImportManager.hydrateLocalSongMetadata(context, saved))
    }

    @Test
    fun `playback repairs a previously copied title and original title without losing user edits`() {
        val polluted = withReusedId(replacement = audio).copy(name = "decoy", originalName = "decoy")
        val hydrated = LocalAudioImportManager.hydrateLocalSongMetadata(context, polluted)

        assertEquals("rebuilt", hydrated.name)
        assertEquals("rebuilt", hydrated.originalName)

        val edited = polluted.copy(customName = "My title")
        assertEquals(edited.customName, LocalAudioImportManager.hydrateLocalSongMetadata(context, edited).customName)
    }

    @Test
    fun `denied MediaStore path queries cannot give an open stale item priority over the saved file`() {
        val saved = withReusedId(replacement = audio, denyOldPath = true)
        assertEquals(saved.mediaUri, saved.explicitLocalSourceReference)
        val original = Uri.fromFile(audio)
        for (path in listOf(audio.absolutePath, original.toString())) {
            val target = saved.copy(localFilePath = path)

            assertEquals(original, LocalMediaSupport.inspect(context, target)?.sourceUri)
            assertEquals("rebuilt", LocalMediaSupport.inspectMetadataOnly(context, target)?.title)
            assertEquals("rebuilt", LocalAudioImportManager.hydrateLocalSongMetadata(context, target).name)
        }
    }

    private fun withReusedId(replacement: File?, denyOldPath: Boolean = false): SongItem {
        val provider = Robolectric.buildContentProvider(AudioProvider::class.java).create("media").get()
        provider.served = tempFolder.newFile("decoy.mp3").apply { writeBytes(ByteArray(16)) }
        provider.replacement = replacement
        provider.denyOldPath = denyOldPath
        return song.copy(mediaUri = "$COLLECTION/1", explicitLocalSourceReference = "$COLLECTION/1")
    }

    class AudioProvider : ContentProvider() {
        var served: File? = null
        var replacement: File? = null
        var denyOldPath = false

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = if (uri.toString() == "$COLLECTION/2") replacement else served
            if (file == null) throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?
        ): Cursor? {
            if (uri.authority != "media" || projection == null) return null
            if (denyOldPath && uri.toString() == "$COLLECTION/1" && "_data" in projection) {
                throw SecurityException("Cannot query the path for this item")
            }
            val file = when (uri.toString()) {
                "$COLLECTION/1" -> served
                "$COLLECTION/2" -> replacement
                COLLECTION -> replacement?.takeIf { selectionArgs?.singleOrNull() == it.absolutePath }
                else -> null
            }
            val cursor = MatrixCursor(projection)
            if (file == null) return cursor
            val row = mapOf(
                "_id" to if (file == served) 1L else 2L,
                "_data" to file.absolutePath,
                "_display_name" to file.name,
                "title" to file.nameWithoutExtension,
                "duration" to if (file == served) 9_000L else 1_000L
            )
            cursor.addRow(projection.map(row::get))
            return cursor
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "moe.ouom.neriplayer.test.audio"
        const val COLLECTION = "content://media/external/audio/media"
    }
}
