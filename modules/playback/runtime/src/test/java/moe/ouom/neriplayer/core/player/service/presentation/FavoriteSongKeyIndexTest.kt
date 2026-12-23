package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FavoriteSongKeyIndexTest {
    private val computed = mutableListOf<Long>()
    private val index = FavoriteSongKeyIndex { song ->
        computed += song.id
        listOf("song:${song.id}", "remote:${song.id}")
    }

    @Test
    fun `liking one song computes only that song`() {
        val songs = List(100) { song(it.toLong()) }
        index.update(songs)
        computed.clear()

        val keys = index.update(listOf(song(500L)) + songs)
        assertEquals(listOf(500L), computed)
        assertEquals(202, keys.size)
    }

    @Test
    fun `removed songs lose their keys and unchanged favorites keep the same set`() {
        val songs = List(3) { song(it.toLong()) }
        val first = index.update(songs)
        assertSame(first, index.update(songs.toMutableList()))
        assertEquals(setOf("song:0", "remote:0", "song:2", "remote:2"), index.update(listOf(songs[0], songs[2])))
        assertEquals(emptySet<String>(), index.update(emptyList()))
    }

    @Test
    fun `the same song listed twice does not hide a removal`() {
        val first = song(1L)
        val second = song(2L)
        index.update(listOf(first, second))
        assertEquals(setOf("song:1", "remote:1"), index.update(listOf(first, first)))
    }

    private fun song(id: Long) = SongItem(
        id = id, name = "Song $id", artist = "Artist", album = "netease", albumId = 0L, durationMs = 1_000L, coverUrl = null
    )
}
