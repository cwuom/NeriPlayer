package moe.ouom.neriplayer.data.local.playlist.editing

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NextPlaylistSongAddedAtTest {
    @Test
    fun `a whole batch stays above songs added by a device with a faster clock`() {
        val playlist = LocalPlaylist(1L, "Mix", mutableListOf(song(addedAt = 9_000L), song(addedAt = 8_999L)))
        val top = nextPlaylistSongAddedAt(playlist, now = 5_000L, count = 3)
        assertTrue((0 until 3).all { top - it > 9_000L })
    }

    @Test
    fun `the clock decides when the playlist is older`() {
        assertEquals(5_000L, nextPlaylistSongAddedAt(LocalPlaylist(1L, "Mix", mutableListOf(song(addedAt = 10L))), now = 5_000L, count = 3))
    }

    private fun song(addedAt: Long) = SongItem(
        id = addedAt, name = "Song", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1_000L, coverUrl = null, addedAt = addedAt
    )
}
