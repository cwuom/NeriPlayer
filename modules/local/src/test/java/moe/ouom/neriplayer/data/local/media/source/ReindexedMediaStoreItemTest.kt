package moe.ouom.neriplayer.data.local.media.source

import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ReindexedMediaStoreItemTest {
    @get:Rule val directory = TemporaryFolder()
    private val resolver = mock(ContentResolver::class.java)
    private val context = mock(Context::class.java)
    private val collection = Uri.parse("content://media/external_primary/audio/media")
    private val item = Uri.withAppendedPath(collection, "17")
    private lateinit var path: String
    private lateinit var song: SongItem

    @Before
    fun setUp() {
        doReturn(resolver).`when`(context).contentResolver
        path = directory.newFile("song #1.flac").apply { writeText("audio") }.absolutePath
        song = SongItem(7L, "Song", "Artist", "Album", 0L, 180_000L, null,
            mediaUri = item.toString(), localFilePath = path)
    }

    @Test
    fun `an empty old row restores the readable original only for playback`() {
        oldRows()
        assertNull(recover(readable = true))
        assertNull(recover(song.copy(localFilePath = "$path.missing")))
        for (reference in listOf(path, Uri.fromFile(File(path)).toString())) {
            val original = song.copy(localFilePath = reference)
            val source = requireNotNull(recover(original))
            assertEquals(reference, source.reference)
            assertTrue(source.isPlaybackOnly)
            assertEquals(item.toString(), source.anchorFor(original, reference))
            assertNull(source.anchorFor(original.copy(id = 99L), reference))
        }
    }

    @Test
    fun `only a unique new id for the exact original path proves reuse`() {
        oldRows("/other/song #1.flac")
        assertTrue(requireNotNull(recover(readable = true)).hasSourceConflict)
        replacementRows(19L)
        assertEquals(path, recover()?.reference)
        val source = requireNotNull(recover(readable = true))
        assertEquals(path, source.reference)
        assertTrue(source.isPlaybackOnly)
        for (ids in listOf(emptyList(), listOf(null), listOf(-1L), listOf(17L), listOf(19L, 20L))) {
            replacementRows(*ids.toTypedArray())
            assertTrue(requireNotNull(recover(readable = true)).hasSourceConflict)
        }
        replacementRows(19L, returnedPath = "$path.other")
        assertTrue(requireNotNull(recover(readable = true)).hasSourceConflict)
    }

    @Test
    fun `ambiguous replacement blocks the occupied row but a rename or path alias does not`() {
        oldRows("/other/song #1.flac")
        replacementRows(19L, 20L)
        val conflict = requireNotNull(ResolvedLocalMediaSource.resolveMediaStorePlayback(context, song, true))
        assertTrue(conflict.hasSourceConflict)
        assertTrue(conflict.isPlaybackOnly)
        val renamed = song.copy(localFilePath = "$path.missing")
        assertNull(ResolvedLocalMediaSource.resolveMediaStorePlayback(context, renamed, true))
        oldRows("${directory.root}/./song #1.flac")
        assertNull(ResolvedLocalMediaSource.resolveMediaStorePlayback(context, song, true))
    }

    @Test
    fun `a restricted file uses its new MediaStore item after removal or id reuse`() {
        path = directory.root.resolve("restricted.flac").absolutePath
        val restricted = song.copy(localFilePath = path)
        replacementRows(19L)
        oldRows()
        assertNull(recover(restricted, readable = true))
        assertEquals("$collection/19", recover(restricted)?.reference)
        oldRows("/other.flac")
        for (readable in listOf(false, true)) {
            val source = requireNotNull(recover(restricted, readable))
            assertEquals("$collection/19", source.reference)
            assertEquals(item.toString(), source.anchorFor(restricted, source.reference))
            assertTrue(source.isPlaybackOnly)
        }
    }

    @Test
    fun `missing invalid or conflicting evidence does not authorize recovery`() {
        assertNull(recover())
        oldRows(path)
        assertNull(recover(readable = true))
        oldRows(path, "/other.flac")
        assertNull(recover())
        oldRows()
        val remoteFile = Uri.fromFile(File(path)).buildUpon().authority("other").build().toString()
        for (file in listOf(null, "relative.flac", "file:relative", remoteFile)) {
            assertNull(recover(song.copy(localFilePath = file)))
        }
        for (uri in listOf(null, collection.toString(), "content://other/document/17")) {
            assertNull(recover(song.copy(mediaUri = uri)))
        }
    }

    @Test
    fun `a provider hiding the occupied item path can still verify the original in the collection`() {
        doAnswer { throw SecurityException() }.`when`(resolver).query(item, arrayOf("_data"), null, null, null)
        assertNull(recover(readable = true))
        replacementRows(19L)
        val recovered = requireNotNull(recover(readable = true))
        assertEquals(path, recovered.reference)
        assertTrue(recovered.isPlaybackOnly)
    }

    @Test
    fun `provider denial keeps the source unresolved and cancellation propagates`() {
        doAnswer { throw SecurityException() }.`when`(resolver).query(item, arrayOf("_data"), null, null, null)
        assertNull(recover())
        doAnswer { throw CancellationException() }.`when`(resolver).query(item, arrayOf("_data"), null, null, null)
        assertThrows(CancellationException::class.java) { recover() }
    }

    private fun recover(candidate: SongItem = song, readable: Boolean = false) =
        ResolvedLocalMediaSource.resolveMediaStorePlayback(context, candidate, readable)

    private fun oldRows(vararg paths: String) {
        doAnswer {
            MatrixCursor(arrayOf("_data")).apply { paths.forEach { addRow(arrayOf(it)) } }
        }.`when`(resolver).query(item, arrayOf("_data"), null, null, null)
    }

    private fun replacementRows(vararg ids: Long?, returnedPath: String = path) {
        doAnswer {
            MatrixCursor(arrayOf("_id", "_data")).apply { ids.forEach { addRow(arrayOf<Any?>(it, returnedPath)) } }
        }.`when`(resolver).query(collection, arrayOf("_id", "_data"), "_data = ?", arrayOf(path), null)
    }
}
