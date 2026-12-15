package moe.ouom.neriplayer.ui.screen.server.album

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAlbumSongIndexTest {
    @Test
    fun `duration and queue indices share one pass and unfiltered keys reuse it`() {
        val tracks = List(2_000) { song(it.toLong()) }
        var reads = 0
        val album = object : AbstractList<SongItem>() {
            override val size = tracks.size
            override fun get(index: Int): SongItem {
                reads++
                return tracks[index]
            }
        }
        val index = ServerAlbumSongIndex(album)
        assertEquals(2_000_000L, index.durationMs)
        assertEquals(1_999, index.queueIndices[tracks.last().stableKey()])
        assertEquals(2_000, index.visibleKeys(album).size)
        assertEquals(emptyList<SongItem>(), index.selectedSongs(emptySet()))
        assertEquals(2_000, reads)
    }

    @Test
    fun `selection preserves album order and duplicates across filtered views`() {
        val first = song(1)
        val second = song(2)
        val duplicate = first.copy(name = "Another title")
        val index = ServerAlbumSongIndex(listOf(first, second, duplicate, song(3)))
        val selected = index.visibleKeys(listOf(second, first))
        assertEquals(setOf(first.stableKey(), second.stableKey()), selected)
        assertEquals(listOf(first, second, duplicate), index.selectedSongs(selected))
        assertEquals(2, index.queueIndices[first.stableKey()])
    }

    @Test
    fun `any missing duration keeps the loading state without truncating the queue`() {
        val tail = song(2)
        for (missing in listOf(-1L, 0L)) {
            val index = ServerAlbumSongIndex(listOf(song(1).copy(durationMs = missing), tail))
            assertNull(index.durationMs)
            assertEquals(1, index.queueIndices[tail.stableKey()])
        }
        assertEquals(0L, ServerAlbumSongIndex(emptyList()).durationMs)
    }

    private fun song(id: Long) = SongItem(
        id, "Song $id", "Artist", "Album", 0L, 1_000L, null
    )
}
