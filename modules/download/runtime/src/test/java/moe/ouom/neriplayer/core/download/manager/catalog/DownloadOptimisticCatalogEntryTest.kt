package moe.ouom.neriplayer.core.download.manager.catalog

import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadOptimisticCatalogEntryTest {
    private val catalog = DownloadedSongCatalogState()
    private val entry = DownloadOptimisticCatalogEntry(catalog)

    @Test
    fun `keeps the time and cover of the entry stored under the same file`() {
        publish(
            downloaded(id = 42L, filePath = "/music/first.mp3", downloadTime = 1L),
            downloaded(id = 42L, filePath = "/music/second.mp3", downloadTime = 2L)
        )

        val rebuilt = entry.buildOptimisticDownloadedSongImpl(song(42L), stored("/music/second.mp3"))

        assertEquals(2L, rebuilt.downloadTime)
        assertEquals("/covers/second.mp3.jpg", rebuilt.coverPath)
    }

    @Test
    fun `finds the entry by song identity after the file moved`() {
        publish(
            downloaded(id = 41L, filePath = "/music/other.mp3", downloadTime = 1L),
            downloaded(id = 42L, filePath = "/old-root/song.mp3", downloadTime = 2L)
        )

        val rebuilt = entry.buildOptimisticDownloadedSongImpl(song(42L), stored("/new-root/song.mp3"))

        assertEquals(2L, rebuilt.downloadTime)
        assertEquals("/new-root/song.mp3", rebuilt.filePath)
    }

    @Test
    fun `a song that is not in the catalog takes the file time and no cover`() {
        publish(downloaded(id = 41L, filePath = "/music/other.mp3", downloadTime = 1L))

        val rebuilt = entry.buildOptimisticDownloadedSongImpl(song(42L), stored("/music/song.mp3"))

        assertEquals(FILE_TIME_MS, rebuilt.downloadTime)
        assertNull(rebuilt.coverPath)
    }

    @Test
    fun `never walks the whole catalog`() {
        val songs = listOf(downloaded(id = 42L, filePath = "/music/song.mp3", downloadTime = 2L))
        catalog.updateIndex(buildDownloadedSongCatalogIndex(songs))
        catalog.publishSongs(SizeOnlyList(songs.size))

        assertEquals(2L, entry.buildOptimisticDownloadedSongImpl(song(42L), stored("/music/song.mp3")).downloadTime)
        assertEquals(2L, entry.buildOptimisticDownloadedSongImpl(song(42L), stored("/new/song.mp3")).downloadTime)
        assertEquals(
            FILE_TIME_MS,
            entry.buildOptimisticDownloadedSongImpl(song(43L), stored("/new/other.mp3")).downloadTime
        )
    }

    private fun publish(vararg songs: DownloadedSong) {
        catalog.updateIndex(buildDownloadedSongCatalogIndex(songs.toList()))
        catalog.publishSongs(songs.toList())
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = "netease",
        audioId = id.toString()
    )

    private fun downloaded(id: Long, filePath: String, downloadTime: Long) = DownloadedSong(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        filePath = filePath,
        fileSize = 4L,
        downloadTime = downloadTime,
        coverPath = "/covers/${filePath.substringAfterLast('/')}.jpg",
        durationMs = 180_000L,
        stableKey = "$id|netease|",
        sourceIdentityAlbum = "netease",
        sourceChannelId = "netease",
        sourceAudioId = id.toString()
    )

    private fun stored(path: String) =
        StoredEntry(path.substringAfterLast('/'), path, "", path, 120L, FILE_TIME_MS)

    private class SizeOnlyList(override val size: Int) : AbstractList<DownloadedSong>() {
        override fun get(index: Int): DownloadedSong = error("the catalog must not be walked for a single song")
    }

    private companion object {
        const val FILE_TIME_MS = 15L
    }
}
