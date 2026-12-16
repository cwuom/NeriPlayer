package moe.ouom.neriplayer.data.local.refresh

import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LocalLibraryFileKeyTest {
    private val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
    private val documents = "content://com.android.externalstorage.documents/tree"

    @Test
    fun `one file has one key however it was scanned`() {
        val expected = "$primaryRoot/Music/晴天.mp3"
        val scans = listOf(
            fileSong(path = expected, mediaUri = mediaStoreUri(7)),
            fileSong(path = null, mediaUri = expected),
            fileSong(path = null, mediaUri = "file://$primaryRoot/Music/%E6%99%B4%E5%A4%A9.mp3"),
            fileSong(
                path = null,
                mediaUri = "$documents/primary%3AMusic/document/primary%3AMusic%2F%E6%99%B4%E5%A4%A9.mp3"
            ),
            fileSong(path = "$primaryRoot/Music/./old/../晴天.mp3"),
            fileSong(path = "/sdcard/Music/晴天.mp3")
        )

        assertEquals(List(scans.size) { expected }, scans.map(::localLibraryFileKey))
    }

    @Test
    fun `memory card documents resolve to the card path`() {
        val song = fileSong(path = null, mediaUri = "$documents/1A2B-3C4D%3A/document/1A2B-3C4D%3AMusic%2Fa.mp3")

        assertEquals("/storage/1A2B-3C4D/Music/a.mp3", localLibraryFileKey(song))
    }

    @Test
    fun `files with the same name in different folders stay separate`() {
        assertNotEquals(
            localLibraryFileKey(fileSong("$MUSIC/A/track.mp3")),
            localLibraryFileKey(fileSong("$MUSIC/B/track.mp3"))
        )
    }

    @Test
    fun `songs without a path fall back to their content address`() {
        val mediaStoreOnly = fileSong(path = null, mediaUri = mediaStoreUri(7))
        val cloudDocument = fileSong(path = null, mediaUri = "content://cloud.example/document/9")

        assertNull(localLibraryFilePath(mediaStoreOnly))
        assertEquals(mediaStoreUri(7), localLibraryFileKey(mediaStoreOnly))
        assertEquals("content://cloud.example/document/9", localLibraryFileKey(cloudDocument))
        assertNull(localLibraryFileKey(fileSong(path = null, mediaUri = "https://example.com/a.mp3")))
        assertNull(localLibraryFileKey(fileSong(path = null, mediaUri = null)))
    }

    @Test
    fun `documents without a volume are kept as content addresses`() {
        val uri = "$documents/home/document/plain"

        assertEquals(uri, localLibraryFileKey(fileSong(path = null, mediaUri = uri)))
        val treeOnly = "content://com.android.externalstorage.documents/root"
        assertEquals(treeOnly, localLibraryFileKey(fileSong(path = null, mediaUri = treeOnly)))
    }

    @Test
    fun `records keep the media store id but not document addresses`() {
        val document = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fa.mp3"
        val indexed = fileSong("$MUSIC/a.mp3", mediaUri = mediaStoreUri(4))

        assertEquals(mapOf("$MUSIC/a.mp3" to 1_000L, mediaStoreUri(4) to 1_000L), libraryFilesOf(listOf(indexed)))
        assertEquals(setOf("$MUSIC/a.mp3"), libraryFilesOf(listOf(indexed.copy(mediaUri = document))).keys)
    }
}
