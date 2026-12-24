package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock

class LocalAudioFolderScanMergeTest {
    private val downloads: LocalMediaDownloadAccess = mock(LocalMediaDownloadAccess::class.java)

    @Before
    fun bindMediaHost() {
        doReturn(emptyList<String>()).`when`(downloads).candidateFileNameTemplates(null)
        LocalMediaHostAccess.bind(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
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
