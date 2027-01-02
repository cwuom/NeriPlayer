package moe.ouom.neriplayer.util.media

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverImageSaverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver: ShadowContentResolver = shadowOf(context.contentResolver)
    private val saved = ByteArrayOutputStream()
    private lateinit var gallery: Gallery

    @Before
    fun setUp() {
        gallery = Robolectric.setupContentProvider(Gallery::class.java, MediaStore.AUTHORITY)
        resolver.registerOutputStream(SAVED_PICTURE, saved)
    }

    @Test
    fun `a content cover is copied as it is`() {
        val cover = image(Bitmap.CompressFormat.PNG, Color.RED)
        resolver.registerInputStreamSupplier(CONTENT_COVER.toUri()) { cover.inputStream() }

        assertEquals("Artist - Song.png", save(CONTENT_COVER).getOrThrow())

        assertArrayEquals(cover, saved.toByteArray())
        assertSavedAs("Artist - Song.png", "image/png")
    }

    @Test
    fun `a cover given as a file address or a plain path is copied as it is`() {
        val cover = image(Bitmap.CompressFormat.JPEG, Color.RED)
        val file = temporaryFolder.newFile("cover 1.jpg").apply { writeBytes(cover) }

        for (reference in listOf("file://${file.toURI().rawPath}", file.toURI().toString(), file.toURI().path)) {
            saved.reset()
            assertEquals(reference, "Artist - Song.jpg", save(reference).getOrThrow())
            assertArrayEquals(reference, cover, saved.toByteArray())
        }
    }

    @Test
    fun `an embedded cover is saved from the audio and not from its thumbnail`() {
        val original = image(Bitmap.CompressFormat.PNG, Color.BLUE)

        assertEquals("Artist - Song.png", save(thumbnail(), localSong()) { original }.getOrThrow())

        assertArrayEquals(original, saved.toByteArray())
        assertSavedAs("Artist - Song.png", "image/png")
    }

    @Test
    fun `the thumbnail is saved when the audio gives no picture`() {
        for (unusable in listOf(null, byteArrayOf(1, 2, 3))) {
            saved.reset()
            assertEquals("Artist - Song.jpg", save(thumbnail(), localSong()) { unusable }.getOrThrow())
            assertArrayEquals(image(Bitmap.CompressFormat.JPEG, Color.RED), saved.toByteArray())
        }
    }

    @Test
    fun `a cover that is gone is a failure and leaves no picture behind`() {
        val missing = File(temporaryFolder.root, "missing.jpg").toURI().toString()

        assertTrue(save(missing).isFailure)
        assertTrue(save(" ").isFailure)

        assertTrue(gallery.inserted.isEmpty())
    }

    private fun save(
        coverUrl: String,
        song: SongItem? = null,
        original: () -> ByteArray? = { error("the audio must not be read") }
    ): Result<String> = runBlocking {
        saveCoverToPictures(context, coverUrl, "Artist - Song", song) { _: Context, _: EmbeddedCoverOriginal -> original() }
    }

    private fun assertSavedAs(displayName: String, mimeType: String) {
        val values = gallery.inserted.single()
        assertEquals(displayName, values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals(mimeType, values.getAsString(MediaStore.MediaColumns.MIME_TYPE))
    }

    private fun thumbnail(): String {
        val directory = File(temporaryFolder.root, "local_audio_covers").apply { mkdirs() }
        return File(directory, "${"a".repeat(64)}.jpg")
            .apply { writeBytes(image(Bitmap.CompressFormat.JPEG, Color.RED)) }
            .toURI().toString()
    }

    private fun localSong() = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1L, coverUrl = null,
        mediaUri = "file:///music/song.flac", localFilePath = "/music/song.flac"
    )

    private fun image(format: Bitmap.CompressFormat, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(format, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
    }

    /** 只记下新建的图片，内容写进 [saved] */
    class Gallery : ContentProvider() {
        val inserted = mutableListOf<ContentValues>()

        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            inserted += ContentValues(values)
            return SAVED_PICTURE
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 1
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 1
        override fun getType(uri: Uri): String? = null
        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?
        ): Cursor? = null
    }

    private companion object {
        val SAVED_PICTURE: Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 41L)
        const val CONTENT_COVER = "content://com.android.externalstorage.documents/tree/music/document/cover"
    }
}
