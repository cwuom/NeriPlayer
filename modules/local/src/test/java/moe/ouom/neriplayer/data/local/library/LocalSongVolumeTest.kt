package moe.ouom.neriplayer.data.local.library

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class LocalSongVolumeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `song path comes from the first reference that has one`() {
        assertEquals("$CARD/a.mp3", localSongFilePath(song(path = "$CARD/a.mp3", mediaUri = "content://media/external/audio/media/7")))
        assertEquals("$CARD/Neri/b.mp3", localSongFilePath(song(path = null, mediaUri = documentUri("Neri%2Fb.mp3"))))
        assertNull(localSongFilePath(song(path = null, mediaUri = "content://media/external/audio/media/7")))
    }

    @Test
    fun `only cards and usb drives have a removable root`() {
        assertEquals(CARD, removableVolumeRootOf("$CARD/Music/a.mp3"))
        assertNull(removableVolumeRootOf("/storage/emulated/0/Music/a.mp3"))
        assertNull(removableVolumeRootOf("/data/user/0/app/files/a.mp3"))
    }

    @Test
    fun `volume names compare without case and never match a longer name`() {
        assertTrue(isPathInside("/storage/1a2b-3c4d/Music/a.mp3", "/storage/1A2B-3C4D/"))
        assertTrue(isPathInside("/storage/1A2B-3C4D", "/storage/1A2B-3C4D"))
        assertFalse(isPathInside("/storage/1A2B-3C4DE/a.mp3", "/storage/1A2B-3C4D"))
    }

    @Test
    fun `a card counts as connected only while the system can read it`() {
        val states = mapOf(
            Environment.MEDIA_MOUNTED to true,
            Environment.MEDIA_MOUNTED_READ_ONLY to true,
            Environment.MEDIA_EJECTING to false,
            Environment.MEDIA_UNMOUNTED to false,
            Environment.MEDIA_REMOVED to false,
            Environment.MEDIA_BAD_REMOVAL to false,
            Environment.MEDIA_UNKNOWN to false
        )
        states.forEach { (state, mounted) ->
            ShadowEnvironment.setExternalStorageState(File(CARD), state)
            assertEquals(state, mounted, isStorageVolumeMounted(context, CARD))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, "$CARD/Music/a.mp3"))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, treeUri("Neri")))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, treeUri("")))
        }
    }

    @Test
    fun `internal storage and unknown places are never reported as disconnected`() {
        listOf(null, "", "/storage/emulated/0/Music/a.mp3", "content://media/external/audio/media/7", "https://example.com/a.mp3",
            "content://com.android.externalstorage.documents/tree/primary%3AMusic")
            .forEach { reference -> assertFalse("$reference", isOnMissingStorageVolume(context, reference)) }
    }

    @Test
    fun `an open file is found by its volume and name, however the volume is mounted`() {
        val open = listOf("/dev/binder", "socket:[12]", "/storage/emulated/0/Music/a.mp3", "/mnt/media_rw/1234-5678/Music/b.mp3")
        assertTrue(isFileOpenOnVolume(CARD, "b.mp3", open))
        assertTrue(isFileOpenOnVolume("$CARD/", null, open))
        assertFalse("another file on the card", isFileOpenOnVolume(CARD, "a.mp3", open))
        assertFalse("another volume", isFileOpenOnVolume("/storage/ABCD-1234", "b.mp3", open))
        assertTrue(isFileOpenOnVolume(CARD, "c.mp3", listOf("/mnt/user/0/1234-5678/c.mp3")))
        assertTrue("a drive outside /storage", isFileOpenOnVolume("/mnt/usb_storage/USB_DISK1", "c.mp3", listOf("/mnt/usb_storage/USB_DISK1/c.mp3")))
        assertFalse(
            "a folder named like the card",
            isFileOpenOnVolume(CARD, "b.mp3", listOf("/storage/emulated/0/Music/1234-5678/b.mp3", "/mnt/user/0/emulated/0/1234-5678/b.mp3"))
        )
    }

    @Test
    fun `the media library names the volume of its songs`() {
        val provider = Robolectric.setupContentProvider(MediaLibrary::class.java, MediaStore.AUTHORITY)
        val song = "content://media/external/audio/media/7"
        // Android 10 起才有这一列，更早的系统能直接看到文件路径
        val expected = "1234-5678".takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
        assertEquals(expected, mediaStoreVolumeName(context, song))
        assertNull(mediaStoreVolumeName(context, documentUri("Neri%2Fb.mp3")))
        assertNull(mediaStoreVolumeName(context, "$CARD/a.mp3"))
        provider.volume = null
        assertNull("the card is gone", mediaStoreVolumeName(context, song))

        assertTrue(isStorageVolumeNamed("/storage/1A2B-3C4D/", "1a2b-3c4d"))
        assertFalse(isStorageVolumeNamed(CARD, "external_primary"))
        assertFalse(isStorageVolumeNamed(CARD, null))
    }

    @Test
    fun `open files are read from the descriptor links`() {
        val folder = Files.createTempDirectory("descriptors")
        try {
            val link = runCatching { Files.createSymbolicLink(folder.resolve("7"), File("$CARD/Music/b.mp3").toPath()) }
            assumeTrue("symbolic links are not allowed here", link.isSuccess)
            Files.createFile(folder.resolve("8"))
            assertEquals(listOf(File("$CARD/Music/b.mp3").path), openFilePaths(folder.toFile()))
        } finally {
            folder.toFile().deleteRecursively()
        }
        assertEquals(emptyList<String>(), openFilePaths(folder.toFile()))
    }

    private fun song(path: String?, mediaUri: String?) = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, mediaUri = mediaUri, localFilePath = path
    )

    private fun documentUri(name: String) =
        "content://com.android.externalstorage.documents/tree/1234-5678%3ANeri/document/1234-5678%3A$name"

    private fun treeUri(folder: String) = "content://com.android.externalstorage.documents/tree/1234-5678%3A$folder"

    class MediaLibrary : ContentProvider() {
        var volume: String? = "1234-5678"

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
            val columns = projection.orEmpty()
            return MatrixCursor(columns).apply {
                val name = volume ?: return@apply
                addRow(columns.map { column -> name.takeIf { column == MediaStore.MediaColumns.VOLUME_NAME } })
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
    }

    private companion object {
        const val CARD = "/storage/1234-5678"
    }
}
