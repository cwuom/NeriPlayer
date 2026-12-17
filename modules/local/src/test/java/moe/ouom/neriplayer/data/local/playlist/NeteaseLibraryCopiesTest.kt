package moe.ouom.neriplayer.data.local.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeteaseLibraryCopiesTest {
    @Test
    fun `an imported netease file marks both itself and the online song`() {
        val file = localFile("/music/a.flac", neteaseId = 5)
        val copies = NeteaseLibraryCopies.of(listOf(localFiles(file, localFile("/music/plain.mp3"))))

        assertTrue(file in copies)
        assertTrue(netease(5) in copies)
        assertFalse(netease(6) in copies)
        assertFalse(localFile("/music/plain.mp3") in copies)
        assertEquals(listOf(file), copies.imported)
    }

    @Test
    fun `a file kept only in a normal playlist counts as downloaded but was not imported`() {
        val file = localFile("/music/a.flac", neteaseId = 5)
        val copies = NeteaseLibraryCopies.of(
            listOf(LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(file)), localFiles())
        )

        assertTrue(netease(5) in copies)
        assertTrue(copies.imported.isEmpty())
    }

    @Test
    fun `several files of one song are listed once and nothing else allocates`() {
        val first = localFile("/music/a.flac", neteaseId = 5)
        val second = localFile("/music/a.mp3", neteaseId = 5)

        assertEquals(listOf(first), NeteaseLibraryCopies.of(listOf(localFiles(first, second))).imported)
        assertSame(NeteaseLibraryCopies.EMPTY, NeteaseLibraryCopies.of(listOf(localFiles(localFile("/music/plain.mp3")))))
    }

    @Test
    fun `downloaded songs come first and imported ones fill in what is missing`() {
        val downloaded = localFile("/downloads/five.flac", neteaseId = 5)
        val sameSong = localFile("/music/five.mp3", neteaseId = 5)
        val other = localFile("/music/six.mp3", neteaseId = 6)

        assertEquals(listOf(downloaded, other), mergeDownloadedSongs(listOf(downloaded), listOf(sameSong, other)))
        assertEquals(listOf(other), mergeDownloadedSongs(emptyList(), listOf(other)))
    }

    @Test
    fun `a scanned download directory does not list its files twice`() {
        // 旧的下载记录里可能没有网易云标识，只能靠文件认出是同一首
        val downloaded = localFile("/downloads/five.flac")
        val scanned = localFile("/downloads/five.flac", neteaseId = 5)

        assertEquals(listOf(downloaded), mergeDownloadedSongs(listOf(downloaded), listOf(scanned)))
    }

    private fun localFiles(vararg songs: SongItem) =
        LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local Files", songs = songs.toMutableList())

    private fun localFile(path: String, neteaseId: Long? = null) = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = "artist",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, albumId = 0L, durationMs = 200_000L, coverUrl = null,
        mediaUri = path, localFilePath = path, channelId = "local", audioId = path.hashCode().toString(),
        sourceStableKey = neteaseId?.let { "$it|netease|" }
    )

    private fun netease(id: Long) = SongItem(
        id = id, name = "n$id", artist = "a", album = "Netease", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, channelId = "netease"
    )
}
