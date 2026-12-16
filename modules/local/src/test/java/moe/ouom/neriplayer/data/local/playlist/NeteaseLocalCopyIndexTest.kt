package moe.ouom.neriplayer.data.local.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeteaseLocalCopyIndexTest {
    @Test
    fun `online netease song finds the local file tagged with the same song id`() {
        val copy = localFile("/music/a.flac", sourceStableKey = "347230|netease|")
        val index = NeteaseLocalCopyIndex { listOf(localFiles(localFile("/music/other.mp3"), copy)) }

        assertSame(copy, index.find(netease(347230)))
        assertNull(index.find(netease(347231)))
    }

    @Test
    fun `only online netease songs are looked up`() {
        val copy = localFile("/music/a.flac", sourceStableKey = "347230|netease|")
        val index = NeteaseLocalCopyIndex { listOf(localFiles(copy)) }

        assertNull(index.find(copy))
        assertNull(index.find(netease(347230).copy(album = "Bilibili|1", channelId = "bilibili", audioId = "347230")))
        assertNull(index.find(netease(347230).copy(localFilePath = "/music/downloaded.mp3")))
    }

    @Test
    fun `files without a netease source tag never match by name`() {
        val sameName = localFile("/music/a.flac").copy(name = "n347230", artist = "a", durationMs = 240_000L)
        val otherPlatform = localFile("/music/b.flac", sourceStableKey = "347230|bilibili|")
        val index = NeteaseLocalCopyIndex { listOf(localFiles(sameName, otherPlatform)) }

        assertNull(index.find(netease(347230)))
    }

    @Test
    fun `the local files playlist wins when several playlists hold a copy`() {
        val inPlaylist = localFile("/music/playlist.mp3", sourceStableKey = "5|netease|")
        val inLibrary = localFile("/music/library.flac", sourceStableKey = "5|netease|")
        val onlyInPlaylist = localFile("/music/only.mp3", sourceStableKey = "6|netease|")
        val index = NeteaseLocalCopyIndex {
            listOf(LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(inPlaylist, onlyInPlaylist)), localFiles(inLibrary))
        }

        assertSame(inLibrary, index.find(netease(5)))
        assertSame(onlyInPlaylist, index.find(netease(6)))
    }

    @Test
    fun `index is rebuilt only when the playlists snapshot changes and stays empty before they load`() {
        var reads = 0
        var playlists: List<LocalPlaylist>? = null
        val index = NeteaseLocalCopyIndex { reads++; playlists }
        assertNull(index.find(netease(5)))

        val first = localFile("/music/first.mp3", sourceStableKey = "5|netease|")
        val snapshot = listOf(localFiles(first))
        playlists = snapshot
        assertSame(first, index.find(netease(5)))
        // 同一份快照里就地改动不会被看到，歌单仓库每次发布都会换新列表
        snapshot[0].songs.clear()
        assertSame(first, index.find(netease(5)))

        val second = localFile("/music/second.mp3", sourceStableKey = "5|netease|")
        playlists = listOf(localFiles(second))
        assertSame(second, index.find(netease(5)))
        assertEquals(4, reads)
    }

    private fun localFiles(vararg songs: SongItem) =
        LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local Files", songs = songs.toMutableList())

    private fun localFile(path: String, sourceStableKey: String? = null) = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = "artist",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, albumId = 0L, durationMs = 200_000L, coverUrl = null,
        mediaUri = path, localFilePath = path, channelId = "local", audioId = path.hashCode().toString(),
        sourceStableKey = sourceStableKey
    )

    private fun netease(id: Long) = SongItem(
        id = id, name = "n$id", artist = "a", album = "Netease", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, channelId = "netease"
    )
}
