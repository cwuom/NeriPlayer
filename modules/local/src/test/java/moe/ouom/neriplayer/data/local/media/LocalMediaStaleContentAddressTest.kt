package moe.ouom.neriplayer.data.local.media

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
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

    class AudioProvider : ContentProvider() {
        var served: File? = null

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = served ?: throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?
        ): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "moe.ouom.neriplayer.test.audio"
    }
}
