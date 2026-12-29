package moe.ouom.neriplayer.ui.screen.download

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlayableDownloadsTest {
    @Test
    fun `ticking one more song does not convert the songs that were already chosen again`() {
        val converted = mutableListOf<Long>()
        val playable = PlayableDownloads { song ->
            converted += song.id
            SongItem(song.id, song.name, song.artist, song.album, 0L, 0L, null)
        }
        val library = List(3) { download(it.toLong()) }

        val first = library.take(2).map(playable::of)
        val second = library.map(playable::of)

        assertEquals(listOf(0L, 1L, 2L), converted)
        assertSame(first[0], second[0])
        assertSame(first[1], second[1])
    }

    private fun download(id: Long) = DownloadedSong(
        id = id, name = "Song $id", artist = "Artist", album = "Album",
        filePath = "/music/$id.flac", fileSize = 1_000L, downloadTime = 1_700_000_000_000L
    )
}
