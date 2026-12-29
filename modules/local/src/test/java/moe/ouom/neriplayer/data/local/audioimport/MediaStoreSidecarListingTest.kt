package moe.ouom.neriplayer.data.local.audioimport

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 列一个文件夹：哪些文件算数，读不出来的时候会不会再问，用户取消扫描时停不停 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaStoreSidecarListingTest {
    private val folder = DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, "primary:Music")
    private var queries = 0

    @Test
    fun `a listing keeps folders, songs, lyrics and covers and leaves out everything else`() {
        val kept = listOf(
            listOf("disc", "Disc 1", DocumentsContract.Document.MIME_TYPE_DIR),
            listOf("song", "SONG.FLAC", "application/octet-stream"),
            listOf("untyped", "untyped.mp3", null),
            listOf("unknown", "voice.xyz", "Audio/x-unknown"),
            listOf("lyrics", "song.LRC", "text/plain"),
            listOf("cover", "cover.jpg", "image/jpeg")
        )
        val leftOut = listOf(
            listOf("video", "movie.mkv", "video/x-matroska"),
            listOf("readme", "README", "text/plain"),
            listOf(" ", "blank id.flac", "audio/flac"),
            listOf(null, "no id.flac", "audio/flac"),
            listOf("blank name", " ", "audio/flac"),
            listOf("no name", null, "audio/flac")
        )
        val mixed = kept.zip(leftOut).flatMap { (wanted, other) -> listOf(wanted, other) }
        val listing = requireNotNull(resolver { cursor(it, mixed) }.children(folder))

        assertEquals(kept.map { it[1] }, listing.children.map { it.displayName })
        assertEquals(kept.map { it[2].orEmpty() }, listing.children.map { it.mimeType })
        assertEquals(listOf(true) + List(5) { false }, listing.children.map { it.isDirectory })
        assertEquals(kept.map { DocumentsContract.buildDocumentUriUsingTree(folder, it[0].orEmpty()) }, listing.children.map { it.documentUri })
        assertEquals(false, listing.truncated)
    }

    @Test
    fun `files that are left out do not use up the room for songs`() {
        val songs = List(MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY) { listOf("$it", "$it.flac", "audio/flac") }
        val video = listOf("video", "movie.mkv", "video/x-matroska")

        val full = requireNotNull(resolver { cursor(it, listOf(video) + songs) }.children(folder))
        assertEquals(songs.size to false, full.children.size to full.truncated)

        val cut = requireNotNull(resolver { cursor(it, songs + listOf(video)) }.children(folder))
        assertEquals(songs.size to true, cut.children.size to cut.truncated)
    }

    @Test
    fun `an answer without a usable listing is asked for again and a good one is kept`() {
        val resolver = resolver { columns ->
            when (queries) {
                1 -> null
                2 -> MatrixCursor(columns.copyOf(2).requireNoNulls())
                else -> cursor(columns, listOf(listOf("song", "song.flac", "audio/flac")))
            }
        }

        assertNull("no answer", resolver.children(folder))
        assertNull("no file types", resolver.children(folder))
        repeat(3) { assertEquals(1, resolver.children(folder)?.children?.size) }
        assertEquals(3, queries)
        assertEquals(1, resolver.cachedChildrenCount)
    }

    @Test
    fun `cancelling a scan stops it and does not count as a folder that cannot be read`() {
        val resolver = resolver { throw CancellationException("the user left") }
        repeat(20) { assertThrows(CancellationException::class.java) { resolver.children(folder) } }
        assertEquals("asked every time", 20, queries)
    }

    @Test
    fun `an address that is not a folder is neither asked nor counted as a failure`() {
        val resolver = resolver { columns ->
            if (queries < 8) throw SecurityException("temporary failure")
            cursor(columns, listOf(listOf("song", "song.flac", "audio/flac")))
        }
        repeat(20) {
            assertNull(resolver.children(Uri.parse("content://media/external")))
            assertNull(resolver.children(Uri.parse("content://$EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY/document/primary%3AMusic")))
        }
        assertEquals(0, queries)

        repeat(7) { assertNull(resolver.children(folder)) }
        assertEquals("the eighth try still happens", 1, resolver.children(folder)?.children?.size)
    }

    private fun cursor(columns: Array<String>, rows: List<List<String?>>) =
        MatrixCursor(columns).also { cursor -> rows.forEach { cursor.addRow(it) } }

    private fun resolver(answer: (Array<String>) -> Cursor?): MediaStoreSidecarResolver {
        val content = mock(ContentResolver::class.java)
        val context = mock(Context::class.java)
        doReturn(content).`when`(context).contentResolver
        doAnswer { call ->
            queries++
            answer(call.getArgument(1))
        }.`when`(content).query(any(), any(), any(), any(), any())
        return MediaStoreSidecarResolver(context, folder, "Music")
    }
}
