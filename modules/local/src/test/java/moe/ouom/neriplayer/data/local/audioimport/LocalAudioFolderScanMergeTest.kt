package moe.ouom.neriplayer.data.local.audioimport

import android.provider.DocumentsContract
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.editing.filterNewSongs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalAudioFolderScanMergeTest {
    private val downloads: LocalMediaDownloadAccess = mock(LocalMediaDownloadAccess::class.java)

    @Before
    fun bindMediaHost() {
        doReturn(emptyList<String>()).`when`(downloads).candidateFileNameTemplates(null)
        LocalMediaHostAccess.bind(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
    }

    @Test
    fun `zero duration documents beyond the directory limit appear once in preview and import`() {
        val folder = DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, "primary:Music")
        val paths = HashMap<String, String>()
        val documents = (1L..10_000L).map { id ->
            val name = "song$id.flac"
            safSong(id + 10_000L, name, 0L, title = "song$id").copy(
                artist = "Unknown Artist", album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
                mediaUri = DocumentsContract.buildDocumentUriUsingTree(folder, "primary:Music/$name").toString()
            )
        }
        val indexed = documents.mapIndexed { index, document ->
            val song = mediaSong(index + 1L, requireNotNull(document.localFileName), 180_000L)
            if (index < 8_192) song.copy(mediaUri = document.mediaUri) else {
                paths[requireNotNull(song.mediaUri)] = "primary:Music/${song.localFileName}"
                song
            }
        }

        for (size in listOf(8_192, 8_193, 10_000)) {
            val saf = documents.take(size)
            val preview = mergeFolderScanResults(result(indexed.take(size)), result(saf), paths).songs
            assertEquals(saf.map { it.mediaUri }, preview.map { it.mediaUri })
            assertEquals(indexed.take(size).map { it.name }, preview.map { it.name })
            assertTrue(preview.all { it.durationMs == 180_000L && it.artist == "Artist" })
            assertEquals(preview, filterNewSongs(emptyList(), preview, includeLocalMetadataFallback = true))
        }
    }

    @Test
    fun `volume and full path distinguish same names and keep unindexed documents`() {
        val media = mediaSong(1, "Same.flac", 90_000L).copy(localFilePath = "/storage/ABCD-1234/Music/Same.flac")
        fun document(id: Long, path: String, duration: Long = 90_000L) =
            safSong(id, "Same.flac", duration).copy(
                mediaUri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, path).toString()
            )
        val matched = document(2, "abcd-1234:Music/Same.flac", 0L)
        val another = document(3, "ABCD-1234:Music/Live/Same.flac")
        val primary = document(4, "primary:Music/Same.flac")
        val unindexed = safSong(5, "Extra.flac", 0L)
        for (other in listOf(another, primary)) {
            val preview = mergeFolderScanResults(result(listOf(media)), result(listOf(other, matched, unindexed))).songs
            assertEquals(listOf(matched.mediaUri, other.mediaUri, unindexed.mediaUri), preview.map { it.mediaUri })
            assertEquals(media.id, preview.first().id)
            assertEquals(3, filterNewSongs(emptyList(), preview).size)
        }
        val conflicting = mapOf(requireNotNull(media.mediaUri) to "primary:Music/Same.flac")
        val unresolved = mergeFolderScanResults(result(listOf(media)), result(listOf(primary.copy(durationMs = 0L))), conflicting)
        assertEquals(listOf(media.mediaUri, primary.mediaUri), unresolved.songs.map { it.mediaUri })
    }

    @Test
    fun `missing media store results keep the document scan result`() {
        val saf = result(listOf(safSong(1, "Song.flac", 1_000L)))

        assertSame(saf, mergeFolderScanResults(null, saf))
    }

    @Test
    fun `document songs merge into the unique media store song with the same file name and duration`() {
        val media = mediaSong(1, "Song.FLAC", 180_000L)
        val saf = safSong(2, " song.flac ", 180_000L, title = "Detailed Title")

        val merged = mergeFolderScanResults(
            result(listOf(media), failed = 1, completed = false),
            result(listOf(saf), failed = 2)
        )

        assertEquals(1, merged.songs.size)
        assertEquals(media.mediaUri, merged.songs.single().mediaUri)
        assertEquals("Detailed Title", merged.songs.single().name)
        assertEquals(3, merged.failedCount)
        assertFalse(merged.completed)
        assertTrue(merged.metadataDeferred)
    }

    @Test
    fun `document songs without a usable or unique fallback key are kept separately`() {
        val media = listOf(
            mediaSong(1, "Twin.flac", 90_000L),
            mediaSong(2, "Twin.flac", 90_000L),
            mediaSong(3, "Zero.flac", 0L),
            mediaSong(4, "", 60_000L)
        )
        val saf = listOf(
            safSong(11, "Twin.flac", 90_000L),
            safSong(13, "Zero.flac", 0L),
            safSong(14, " ", 60_000L)
        )

        val merged = mergeFolderScanResults(result(media), result(saf))

        assertEquals((media + saf).map(SongItem::mediaUri), merged.songs.map(SongItem::mediaUri))
    }

    @Test
    fun `identities guessed from file names do not replace the tags media store has read`() {
        parseFileNamesAsArtistFirst("倒数 - G.E.M.邓紫棋")
        val tagged = mediaSong(1, SWAPPED_FILE, 229_000L).copy(name = "倒数", artist = "G.E.M.邓紫棋", album = "另一个童话")
        val guessed = safSong(2, SWAPPED_FILE, 229_000L).copy(
            name = "G.E.M.邓紫棋",
            artist = "倒数",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            originalName = "G.E.M.邓紫棋",
            originalArtist = "倒数"
        )

        val merged = mergeFolderScanResults(result(listOf(tagged)), result(listOf(guessed))).songs.single()

        assertEquals("倒数", merged.name)
        assertEquals("G.E.M.邓紫棋", merged.artist)
        assertEquals("另一个童话", merged.album)
        assertEquals("倒数", merged.originalName)
        assertEquals("G.E.M.邓紫棋", merged.originalArtist)
    }

    @Test
    fun `plain file names do not replace the title and album media store has read`() {
        val tagged = mediaSong(1, "track01.flac", 229_000L).copy(name = "倒数")
        val guessed = safSong(2, "track01.flac", 229_000L).copy(
            name = "track01",
            artist = "未知艺术家",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY
        )

        val merged = mergeFolderScanResults(result(listOf(tagged)), result(listOf(guessed))).songs.single()

        assertEquals("倒数", merged.name)
        assertEquals("Artist", merged.artist)
        assertEquals("Album", merged.album)
    }

    @Test
    fun `tags read by the document scan still win even when they match the file name`() {
        parseFileNamesAsArtistFirst("倒数 - G.E.M.邓紫棋")
        val media = mediaSong(1, SWAPPED_FILE, 229_000L)
        val read = safSong(2, SWAPPED_FILE, 229_000L).copy(
            name = "G.E.M.邓紫棋",
            artist = "倒数",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY
        )

        val merged = mergeFolderScanResults(result(listOf(media)), result(listOf(read), deferred = false)).songs.single()

        assertEquals("G.E.M.邓紫棋", merged.name)
        assertEquals("倒数", merged.artist)
    }

    private fun parseFileNamesAsArtistFirst(baseName: String) {
        val (artist, title) = baseName.split(" - ")
        doReturn(listOf(ARTIST_FIRST)).`when`(downloads).candidateFileNameTemplates(null)
        doReturn(ParsedManagedDownloadFileName(title = title, artist = artist))
            .`when`(downloads).parseBaseName(baseName, ARTIST_FIRST)
    }

    private fun result(
        songs: List<SongItem>,
        failed: Int = 0,
        completed: Boolean = true,
        deferred: Boolean = true
    ) = LocalAudioImportResult(
        songs = songs,
        failedCount = failed,
        completed = completed,
        metadataDeferred = deferred
    )

    private fun mediaSong(id: Long, fileName: String, durationMs: Long) = song(
        id = id,
        fileName = fileName,
        durationMs = durationMs,
        mediaUri = "content://media/external/audio/media/$id",
        title = "Track $id"
    )

    private fun safSong(id: Long, fileName: String, durationMs: Long, title: String = "Track $id") = song(
        id = id,
        fileName = fileName,
        durationMs = durationMs,
        mediaUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2F$id",
        title = title
    )

    private fun song(id: Long, fileName: String, durationMs: Long, mediaUri: String, title: String) = SongItem(
        id = id,
        name = title,
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = durationMs,
        coverUrl = null,
        mediaUri = mediaUri,
        localFileName = fileName,
        channelId = "local"
    )

    private companion object {
        const val ARTIST_FIRST = "%artist% - %title%"
        const val SWAPPED_FILE = "倒数 - G.E.M.邓紫棋.flac"
    }
}
